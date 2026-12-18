use super::RenderCommand;
use crate::{
    backend::{RenderBackend, RenderOutcome},
    playback_clock::PlaybackClock,
    AndroidEngineHandle,
};
use hermes_core::{EngineConfig, RenderPacket, TextRasterizer};
use std::ffi::c_void;
use std::os::raw::{c_int, c_long};
use std::ptr;
use std::sync::{mpsc, Arc};
use std::time::{Duration, Instant};

const FRAME_INTERVAL: Duration = Duration::from_nanos(16_666_667);
const MAX_FRAME_INTERVAL: Duration = Duration::from_millis(100);
// 高刷屏节流阈值：60Hz(16.67ms)->60fps，90Hz(11.11ms)->90fps，120Hz(8.33ms)隔1拍->60fps，144Hz(6.94ms)隔1拍->72fps。
const MIN_PRESENT_INTERVAL_NS: i64 = 10_500_000;
const MAX_VSYNC_STEP_NS: i64 = 100_000_000;
const MAX_VSYNC_DRIFT: Duration = Duration::from_millis(50);
const MAX_FRAME_RETRIES: u8 = 3;

struct VsyncDriver {
    choreographer: *mut ndk_sys::AChoreographer,
    callback_pending: bool,
    vsync_fired: bool,
    frame_time_nanos: i64,
}

impl VsyncDriver {
    fn new(looper_ready: bool) -> Box<Self> {
        let choreographer = if looper_ready {
            unsafe { ndk_sys::AChoreographer_getInstance() }
        } else {
            ptr::null_mut()
        };
        Box::new(Self {
            choreographer,
            callback_pending: false,
            vsync_fired: false,
            frame_time_nanos: 0,
        })
    }

    fn has_choreographer(&self) -> bool {
        !self.choreographer.is_null()
    }

    fn request_vsync(&mut self) {
        if self.choreographer.is_null() || self.callback_pending {
            return;
        }
        self.callback_pending = true;
        unsafe {
            ndk_sys::AChoreographer_postFrameCallback(
                self.choreographer,
                Some(on_choreographer_frame),
                (self as *mut Self).cast::<c_void>(),
            );
        }
    }

    fn take_fired(&mut self) -> Option<i64> {
        std::mem::take(&mut self.vsync_fired).then_some(self.frame_time_nanos)
    }

    fn clear_fired(&mut self) {
        self.vsync_fired = false;
    }
}

unsafe extern "C" fn on_choreographer_frame(frame_time_nanos: c_long, data: *mut c_void) {
    if !data.is_null() {
        let driver = &mut *data.cast::<VsyncDriver>();
        driver.callback_pending = false;
        driver.vsync_fired = true;
        driver.frame_time_nanos = expand_choreographer_frame_time_ns(frame_time_nanos);
    }
}

#[cfg(target_pointer_width = "32")]
fn expand_choreographer_frame_time_ns(frame_time_nanos: c_long) -> i64 {
    let mut ts = ndk_sys::timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    if unsafe { ndk_sys::clock_gettime(ndk_sys::CLOCK_MONOTONIC as ndk_sys::clockid_t, &mut ts) }
        != 0
    {
        return frame_time_nanos as i64;
    }
    let now_ns = (ts.tv_sec as i64)
        .saturating_mul(1_000_000_000)
        .saturating_add(ts.tv_nsec as i64);
    // 32 位 Android 上 AChoreographer_postFrameCallback 回传 32 位截断纳秒，每 ~2.14s 回绕；
    // 借助当前 CLOCK_MONOTONIC 用有符号 32 位差值跨回绕边界还原完整 64 位单调时间戳。
    let delta = (frame_time_nanos as i32).wrapping_sub(now_ns as i32) as i64;
    now_ns.saturating_add(delta)
}

#[cfg(not(target_pointer_width = "32"))]
fn expand_choreographer_frame_time_ns(frame_time_nanos: c_long) -> i64 {
    frame_time_nanos as i64
}

#[derive(Default)]
struct FramePacer {
    last_present_vsync_ns: Option<i64>,
    last_vsync_anchor: Option<(i64, Instant)>,
    skipped_vsyncs: u32,
}

impl FramePacer {
    fn reset(&mut self) {
        self.last_present_vsync_ns = None;
        self.last_vsync_anchor = None;
        self.skipped_vsyncs = 0;
    }

    fn is_throttled(&self, vsync_ns: Option<i64>) -> bool {
        vsync_ns.is_some_and(|ts| {
            self.last_present_vsync_ns.is_some_and(|prev| {
                let dt = ts.saturating_sub(prev);
                dt > 0 && dt < MIN_PRESENT_INTERVAL_NS
            })
        })
    }

    fn note_skipped(&mut self) {
        self.skipped_vsyncs = self.skipped_vsyncs.saturating_add(1);
    }

    fn begin_frame(&mut self, now: Instant, vsync_ns: Option<i64>) -> (Instant, u64) {
        let desired_present_time_ns = self.desired_present_time_ns(vsync_ns);
        self.skipped_vsyncs = 0;
        let frame_now = self.resolve_frame_instant(now, vsync_ns);
        if let Some(ts) = vsync_ns {
            self.last_present_vsync_ns = Some(ts);
        }
        (frame_now, desired_present_time_ns)
    }

    fn resolve_frame_instant(&mut self, now: Instant, vsync_ns: Option<i64>) -> Instant {
        let Some(ts_ns) = vsync_ns else {
            return now;
        };
        let frame_now = match self.last_vsync_anchor {
            Some((prev_ns, prev_instant)) => {
                let delta_ns = ts_ns.saturating_sub(prev_ns);
                if (1..=MAX_VSYNC_STEP_NS).contains(&delta_ns) {
                    let stepped = prev_instant + Duration::from_nanos(delta_ns as u64);
                    let drift = if now >= stepped {
                        now.duration_since(stepped)
                    } else {
                        stepped.duration_since(now)
                    };
                    if drift <= MAX_VSYNC_DRIFT {
                        stepped
                    } else {
                        now
                    }
                } else {
                    now
                }
            }
            None => now,
        };
        self.last_vsync_anchor = Some((ts_ns, frame_now));
        frame_now
    }

    fn desired_present_time_ns(&self, vsync_ns: Option<i64>) -> u64 {
        // 仅在隔帧呈现（如 120Hz->60fps、144Hz->72fps）时锚定目标上屏时刻，
        // 避免快帧提前 1 个 VSync 上屏、慢帧晚 1 个 VSync 上屏造成的 1:3 节拍抖动。
        if self.skipped_vsyncs == 0 {
            return 0;
        }
        let (Some(ts), Some(prev)) = (vsync_ns, self.last_present_vsync_ns) else {
            return 0;
        };
        let cadence_ns = ts.saturating_sub(prev);
        if !(MIN_PRESENT_INTERVAL_NS..=MAX_VSYNC_STEP_NS).contains(&cadence_ns) {
            return 0;
        }
        let refresh_ns = cadence_ns / i64::from(self.skipped_vsyncs.saturating_add(1));
        let target_ns = ts.saturating_add(cadence_ns.saturating_sub(refresh_ns / 2));
        u64::try_from(target_ns).unwrap_or(0)
    }
}

#[derive(Default)]
struct LoopSignals {
    shutdown: bool,
    request_redraw: bool,
    present_immediately: bool,
}

struct RenderLoop {
    vsync: Box<VsyncDriver>,
    handle: AndroidEngineHandle,
    packet: RenderPacket,
    clock: PlaybackClock,
    pacer: FramePacer,
    wake_at: Option<Instant>,
    retry_count: u8,
    bottom_padding_ratio: f32,
}

impl RenderLoop {
    fn new(
        looper_ready: bool,
        rasterizer: Arc<dyn TextRasterizer>,
        prefer_vulkan: bool,
    ) -> Self {
        Self {
            vsync: VsyncDriver::new(looper_ready),
            handle: AndroidEngineHandle::new_with_rasterizer(rasterizer, prefer_vulkan),
            packet: RenderPacket::default(),
            clock: PlaybackClock::new(Instant::now()),
            pacer: FramePacer::default(),
            wake_at: None,
            retry_count: 0,
            bottom_padding_ratio: 0.0,
        }
    }

    fn reset_surface_schedule(&mut self) {
        self.wake_at = None;
        self.vsync.clear_fired();
        self.retry_count = 0;
        self.pacer.reset();
    }

    fn drain_commands(
        &mut self,
        receiver: &mpsc::Receiver<RenderCommand>,
        pending_command: &mut Option<RenderCommand>,
    ) -> LoopSignals {
        let mut signals = LoopSignals::default();
        // 批量排空当前已到达的命令，避免高频播放进度/配置更新堆积延迟。
        loop {
            let next = match pending_command.take() {
                Some(command) => Ok(command),
                None => receiver.try_recv(),
            };
            match next {
                Ok(command) => {
                    self.apply_command(command, &mut signals);
                    if signals.shutdown {
                        break;
                    }
                }
                Err(mpsc::TryRecvError::Empty) => break,
                Err(mpsc::TryRecvError::Disconnected) => {
                    signals.shutdown = true;
                    break;
                }
            }
        }
        signals
    }

    fn apply_command(&mut self, command: RenderCommand, signals: &mut LoopSignals) {
        match command {
            RenderCommand::BindSurface(native_window) => {
                self.reset_surface_schedule();
                let native_window = native_window as *mut c_void;
                self.handle.backend.bind_android_surface(native_window);
                if let Some(old_window) = self.handle.native_window.replace(native_window) {
                    unsafe { ndk_sys::ANativeWindow_release(old_window.cast()) };
                }
                if self.handle.backend.ensure_runtime().is_err()
                    && self.handle.backend.is_vulkan()
                {
                    self.fallback_to_gles(None);
                }
            }
            RenderCommand::UnbindSurface(done) => {
                self.reset_surface_schedule();
                self.unbind_surface();
                let _ = done.send(());
            }
            RenderCommand::Resize(width_px, height_px) => {
                self.retry_count = 0;
                self.update_viewport(width_px, height_px);
                if self.handle.backend.surface_extent() == Some((width_px, height_px)) {
                    signals.request_redraw = true;
                } else if self.handle.backend.ensure_surface(width_px, height_px).is_ok() {
                    self.sync_viewport_to_surface();
                    self.pacer.reset();
                    signals.present_immediately = true;
                } else if self.handle.backend.is_vulkan()
                    && self.handle.backend.has_bound_surface()
                {
                    self.fallback_to_gles(Some((width_px, height_px)));
                    if self.handle.backend.has_surface() {
                        self.sync_viewport_to_surface();
                        self.pacer.reset();
                        signals.present_immediately = true;
                    } else {
                        self.retry_count = 1;
                        signals.request_redraw = true;
                    }
                } else if self.handle.backend.has_bound_surface() {
                    self.retry_count = 1;
                    signals.request_redraw = true;
                }
            }
            RenderCommand::Playback(position_us, playing, speed, at) => {
                let changed = self.clock.playing != playing;
                self.clock.update(at, position_us, playing, speed);
                if !playing {
                    self.pacer.reset();
                }
                if self.handle.backend.has_surface()
                    && (changed || self.handle.engine.needs_redraw())
                {
                    signals.request_redraw = true;
                } else if self.handle.backend.has_surface() && playing {
                    let now = Instant::now();
                    self.handle.engine.prewarm_at(self.clock.position(now) / 1_000);
                    self.wake_at = self.next_event_wake(now);
                }
            }
            RenderCommand::ReplaceWindow {
                items,
                preserve_active,
            } => {
                if preserve_active {
                    self.handle
                        .engine
                        .replace_window_preserving_active(items, self.clock.position(Instant::now()));
                } else {
                    self.handle.engine.replace_window(items);
                }
                signals.request_redraw = true;
            }
            RenderCommand::AppendLiveBatch(mut items) => {
                let now_ms = self.clock.position(Instant::now()) / 1_000;
                for item in &mut items {
                    item.timeline.start_time_ms = now_ms;
                }
                self.handle.engine.append_live_batch(items);
                signals.request_redraw = true;
            }
            RenderCommand::SeekUs(timestamp_us) => {
                self.clock.seek(Instant::now(), timestamp_us);
                self.handle.engine.seek_forward_us(timestamp_us);
                self.pacer.reset();
                signals.request_redraw = true;
            }
            RenderCommand::UpdateSettings(settings) => {
                self.bottom_padding_ratio = settings.bottom_padding_ratio;
                let mut config = self.handle.engine.config().clone();
                settings.apply_to(&mut config);
                self.apply_engine_config(config);
                signals.request_redraw = true;
            }
            RenderCommand::SetFilters(filters) => {
                self.handle.engine.set_filters(filters);
                signals.request_redraw = true;
            }
            RenderCommand::Clear => {
                self.handle.engine.clear();
                signals.request_redraw = true;
            }
            RenderCommand::Shutdown => signals.shutdown = true,
        }
    }

    fn step(&mut self, signals: LoopSignals) {
        let now = Instant::now();
        let timer_due = self.wake_at.is_some_and(|at| now >= at);
        let vsync_ns = self.vsync.take_fired();
        let can_render = self.handle.backend.has_surface()
            || (self.retry_count > 0 && self.handle.backend.has_bound_surface());
        let throttled = !signals.present_immediately && self.pacer.is_throttled(vsync_ns);

        if can_render && throttled {
            self.pacer.note_skipped();
            self.vsync.request_vsync();
        } else if can_render && (signals.present_immediately || vsync_ns.is_some() || timer_due) {
            self.render_tick(now, vsync_ns);
        } else if signals.request_redraw && can_render {
            self.schedule_next_frame(now);
        }
    }

    fn render_tick(&mut self, now: Instant, vsync_ns: Option<i64>) {
        self.wake_at = None;
        let (frame_now, desired_present_time_ns) = self.pacer.begin_frame(now, vsync_ns);
        if vsync_ns.is_some()
            && self.clock.playing
            && (self.handle.engine.has_moving_danmaku()
                || self.handle.engine.has_due_activations())
        {
            // 渲染开始前先预约下一拍 VSync，避免单帧偶发耗时偏高时错失整拍回调。
            self.vsync.request_vsync();
        }
        if self.handle.backend.take_atlas_reset_required() {
            self.handle.engine.reset_atlas_cache();
        }
        self.sync_viewport_to_surface();
        self.handle.engine.advance_us(self.clock.frame(frame_now));
        match self.render_frame(desired_present_time_ns) {
            None if self.retry_count < MAX_FRAME_RETRIES
                && self.handle.backend.has_bound_surface() =>
            {
                self.retry_count += 1;
                self.schedule_next_frame(now + self.frame_interval());
            }
            None if self.handle.backend.is_vulkan()
                && self.handle.backend.has_bound_surface() =>
            {
                let config = self.handle.engine.config();
                let extent = (
                    config.viewport_width_px.max(1.0) as u32,
                    config.viewport_height_px.max(1.0) as u32,
                );
                self.fallback_to_gles(Some(extent));
                self.retry_count = u8::from(!self.handle.backend.has_surface());
                self.pacer.reset();
                self.schedule_next_frame(now + self.frame_interval());
            }
            None => {
                self.retry_count = 0;
                self.wake_at = None;
                self.pacer.reset();
            }
            Some(outcome) => {
                self.retry_count = 0;
                let continuous = matches!(
                    outcome,
                    RenderOutcome::SurfaceRebuilt | RenderOutcome::FrameDeferred
                ) || self.handle.engine.has_due_activations()
                    || (self.clock.playing && self.handle.engine.has_moving_danmaku());
                if continuous {
                    self.schedule_next_frame(now + self.frame_interval());
                } else {
                    self.pacer.reset();
                    if self.clock.playing {
                        self.wake_at = self.next_event_wake(now);
                    }
                }
            }
        }
    }

    fn render_frame(&mut self, desired_present_time_ns: u64) -> Option<RenderOutcome> {
        let config = self.handle.engine.config();
        if config.viewport_width_px <= 2.0 || config.viewport_height_px <= 2.0 {
            return None;
        }
        let surface_needs_clear =
            self.handle.backend.has_surface_content() && self.handle.engine.active_count() == 0;
        let content_changed = self.handle.engine.needs_redraw() || surface_needs_clear;
        if !content_changed && self.handle.backend.has_presented_since_rebuild() {
            return Some(RenderOutcome::SkippedIdle);
        }

        self.handle.engine.render_packet_into(&mut self.packet);
        let outcome = self
            .handle
            .backend
            .render_frame_with_present_time(&self.packet, content_changed, desired_present_time_ns)
            .ok()?;
        match outcome {
            RenderOutcome::PresentQueued => {
                self.handle
                    .engine
                    .commit_presented(&self.packet.atlas_pages);
                self.sync_viewport_to_surface();
            }
            RenderOutcome::SkippedIdle => self.handle.engine.acknowledge_empty_frame(),
            RenderOutcome::FrameDeferred | RenderOutcome::SurfaceRebuilt => {}
        }
        Some(outcome)
    }

    fn poll_wait(
        &self,
        looper: *mut ndk_sys::ALooper,
        receiver: &mpsc::Receiver<RenderCommand>,
        pending_command: &mut Option<RenderCommand>,
    ) -> bool {
        let timeout_ms = match self.wake_at {
            Some(at) => {
                let remaining = at.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    return true;
                }
                remaining.as_millis().clamp(1, i32::MAX as u128) as c_int
            }
            None => -1,
        };

        if !looper.is_null() {
            unsafe {
                ndk_sys::ALooper_pollOnce(
                    timeout_ms,
                    ptr::null_mut(),
                    ptr::null_mut(),
                    ptr::null_mut(),
                );
            }
            true
        } else if timeout_ms < 0 {
            match receiver.recv() {
                Ok(command) => {
                    *pending_command = Some(command);
                    true
                }
                Err(_) => false,
            }
        } else {
            match receiver.recv_timeout(Duration::from_millis(timeout_ms as u64)) {
                Ok(command) => {
                    *pending_command = Some(command);
                    true
                }
                Err(mpsc::RecvTimeoutError::Timeout) => true,
                Err(mpsc::RecvTimeoutError::Disconnected) => false,
            }
        }
    }

    fn schedule_next_frame(&mut self, fallback_at: Instant) {
        if self.vsync.has_choreographer() {
            self.wake_at = None;
            self.vsync.request_vsync();
        } else {
            self.wake_at = Some(fallback_at);
        }
    }

    fn next_event_wake(&self, now: Instant) -> Option<Instant> {
        self.handle
            .engine
            .next_event_timestamp_ms()
            .map(|event_ms| now + self.clock.wait_for(now, event_ms))
    }

    fn frame_interval(&self) -> Duration {
        self.handle
            .backend
            .display_refresh_duration_ns()
            .filter(|duration| *duration > 0)
            .map(Duration::from_nanos)
            .unwrap_or(FRAME_INTERVAL)
            .clamp(FRAME_INTERVAL, MAX_FRAME_INTERVAL)
    }

    fn apply_engine_config(&mut self, mut config: EngineConfig) {
        config.bottom_padding_px = config.viewport_height_px * self.bottom_padding_ratio;
        self.handle.engine.update_config(config);
    }

    fn update_viewport(&mut self, width_px: u32, height_px: u32) {
        if width_px <= 1 || height_px <= 1 {
            return;
        }
        let config = self.handle.engine.config();
        if (config.viewport_width_px - width_px as f32).abs() > 0.5
            || (config.viewport_height_px - height_px as f32).abs() > 0.5
        {
            let mut next = config.clone();
            next.viewport_width_px = width_px as f32;
            next.viewport_height_px = height_px as f32;
            self.apply_engine_config(next);
        }
    }

    fn sync_viewport_to_surface(&mut self) {
        if let Some((sw, sh)) = self.handle.backend.surface_extent() {
            self.update_viewport(sw, sh);
        }
    }

    fn fallback_to_gles(&mut self, extent: Option<(u32, u32)>) {
        if !self.handle.backend.is_vulkan() {
            return;
        }
        // 先销毁整个 VulkanBackend，释放 Swapchain 与 VkSurfaceKHR 并断开 ANativeWindow 的 Vulkan 连接。
        self.handle.backend = RenderBackend::new(false);
        self.handle.engine.reset_atlas_cache();
        if let Some(native_window) = self.handle.native_window {
            self.handle.backend.bind_android_surface(native_window);
            let _ = self.handle.backend.ensure_runtime();
            if let Some((w, h)) = extent.filter(|&(w, h)| w > 1 && h > 1) {
                let _ = self.handle.backend.ensure_surface(w, h);
            }
        }
    }

    fn unbind_surface(&mut self) {
        self.handle.backend.unbind_android_surface();
        if let Some(native_window) = self.handle.native_window.take() {
            unsafe { ndk_sys::ANativeWindow_release(native_window.cast()) };
        }
    }
}

pub(super) fn render_loop(
    receiver: mpsc::Receiver<RenderCommand>,
    looper_tx: mpsc::Sender<usize>,
    rasterizer: Arc<dyn TextRasterizer>,
    prefer_vulkan: bool,
) {
    let looper =
        unsafe { ndk_sys::ALooper_prepare(ndk_sys::ALOOPER_PREPARE_ALLOW_NON_CALLBACKS as c_int) };
    if !looper.is_null() {
        unsafe { ndk_sys::ALooper_acquire(looper) };
    }
    let _ = looper_tx.send(looper as usize);

    let mut state = RenderLoop::new(!looper.is_null(), rasterizer, prefer_vulkan);
    let mut pending_command = None::<RenderCommand>;
    loop {
        let signals = state.drain_commands(&receiver, &mut pending_command);
        if signals.shutdown {
            break;
        }
        state.step(signals);
        if !state.poll_wait(looper, &receiver, &mut pending_command) {
            break;
        }
    }
    state.unbind_surface();
}

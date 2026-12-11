use super::RenderCommand;
use crate::{playback_clock::PlaybackClock, AndroidEngineHandle};
use hermes_core::{RenderPacket, TextRasterizer};
use hermes_vulkan::{AndroidSurfaceHandle, VulkanRenderOutcome};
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

pub(super) fn render_loop(
    receiver: mpsc::Receiver<RenderCommand>,
    looper_tx: mpsc::Sender<usize>,
    viewport_width_px: f32,
    viewport_height_px: f32,
    rasterizer: Arc<dyn TextRasterizer>,
) {
    let looper =
        unsafe { ndk_sys::ALooper_prepare(ndk_sys::ALOOPER_PREPARE_ALLOW_NON_CALLBACKS as c_int) };
    if !looper.is_null() {
        unsafe { ndk_sys::ALooper_acquire(looper) };
    }
    let _ = looper_tx.send(looper as usize);

    let mut vsync = VsyncDriver::new(!looper.is_null());
    let mut handle =
        AndroidEngineHandle::new_with_rasterizer(viewport_width_px, viewport_height_px, rasterizer);
    let mut packet = RenderPacket::default();
    let mut clock = PlaybackClock::new(Instant::now());
    let mut wake_at = None::<Instant>;
    let mut retry_count = 0u8;
    let mut pending_command = None::<RenderCommand>;
    let mut last_present_vsync_ns = None::<i64>;
    let mut last_vsync_anchor = None::<(i64, Instant)>;
    let mut skipped_vsyncs = 0u32;

    loop {
        let mut shutdown = false;
        let mut request_redraw = false;
        let mut present_immediately = false;

        // 批量排空当前已到达的命令，避免高频播放进度/配置更新堆积延迟。
        loop {
            let next = match pending_command.take() {
                Some(command) => Ok(command),
                None => receiver.try_recv(),
            };
            match next {
                Ok(command) => match command {
                    RenderCommand::BindSurface(native_window) => {
                        wake_at = None;
                        vsync.clear_fired();
                        retry_count = 0;
                        last_present_vsync_ns = None;
                        last_vsync_anchor = None;
                        skipped_vsyncs = 0;
                        let native_window = native_window as *mut c_void;
                        handle.vulkan.bind_android_surface(AndroidSurfaceHandle {
                            native_window_ptr: native_window,
                        });
                        if let Some(old_window) = handle.native_window.replace(native_window) {
                            unsafe { ndk_sys::ANativeWindow_release(old_window.cast()) };
                        }
                        let _ = handle.vulkan.ensure_runtime();
                    }
                    RenderCommand::UnbindSurface(done) => {
                        wake_at = None;
                        vsync.clear_fired();
                        retry_count = 0;
                        last_present_vsync_ns = None;
                        last_vsync_anchor = None;
                        skipped_vsyncs = 0;
                        unbind_surface(&mut handle);
                        let _ = done.send(());
                    }
                    RenderCommand::Resize(width_px, height_px) => {
                        retry_count = 0;
                        update_engine_viewport(&mut handle, width_px, height_px);
                        if handle.vulkan.swapchain_extent() == Some((width_px, height_px)) {
                            request_redraw = true;
                        } else if handle.vulkan.ensure_swapchain(width_px, height_px).is_ok() {
                            sync_engine_viewport_to_swapchain(&mut handle);
                            last_present_vsync_ns = None;
                            skipped_vsyncs = 0;
                            present_immediately = true;
                        } else if handle.vulkan.has_bound_surface() {
                            retry_count = 1;
                            request_redraw = true;
                        }
                    }
                    RenderCommand::Playback(position_us, playing, speed, at) => {
                        let changed = clock.playing != playing;
                        clock.update(at, position_us, playing, speed);
                        if !playing {
                            last_present_vsync_ns = None;
                            last_vsync_anchor = None;
                            skipped_vsyncs = 0;
                        }
                        if handle.vulkan.has_swapchain()
                            && (changed
                                || handle.engine.needs_redraw()
                                || (playing && handle.engine.has_moving_danmaku()))
                        {
                            request_redraw = true;
                        } else if handle.vulkan.has_swapchain() && playing {
                            let now = Instant::now();
                            handle.engine.prewarm_at(clock.position(now) / 1_000);
                            wake_at = next_event_wake(&handle, &clock, now);
                        }
                    }
                    RenderCommand::ReplaceWindow {
                        items,
                        preserve_active,
                    } => {
                        if preserve_active {
                            handle.engine.replace_window_preserving_active(
                                items,
                                clock.position(Instant::now()),
                            );
                        } else {
                            handle.engine.replace_window(items, false);
                        }
                        request_redraw = true;
                    }
                    RenderCommand::AppendLive(mut item, from_live_clock) => {
                        if from_live_clock {
                            item.timeline.start_time_ms = clock.position(Instant::now()) / 1_000;
                        }
                        handle.engine.append_live(item);
                        request_redraw = true;
                    }
                    RenderCommand::SeekUs(timestamp_us) => {
                        clock.seek(Instant::now(), timestamp_us);
                        handle.engine.seek_forward_us(timestamp_us);
                        last_present_vsync_ns = None;
                        last_vsync_anchor = None;
                        skipped_vsyncs = 0;
                        request_redraw = true;
                    }
                    RenderCommand::UpdateConfig {
                        track_height_px,
                        top_padding_px,
                        bottom_padding_px,
                        horizontal_gap_px,
                        max_active_danmaku,
                        prevent_overlap,
                        opacity,
                        text_scale,
                        scroll_speed,
                    } => {
                        let mut config = handle.engine.config().clone();
                        config.track_height_px = track_height_px;
                        config.top_padding_px = top_padding_px;
                        config.bottom_padding_px = bottom_padding_px;
                        config.horizontal_gap_px = horizontal_gap_px;
                        config.max_active_danmaku = max_active_danmaku;
                        config.prevent_overlap = prevent_overlap;
                        config.opacity = opacity;
                        config.text_scale = text_scale;
                        config.scroll_speed = scroll_speed;
                        handle.engine.update_config(config);
                        request_redraw = true;
                    }
                    RenderCommand::SetFilters(filters) => {
                        handle.engine.set_filters(filters);
                        request_redraw = true;
                    }
                    RenderCommand::Clear => {
                        handle.engine.clear();
                        request_redraw = true;
                    }
                    RenderCommand::Shutdown => {
                        shutdown = true;
                        break;
                    }
                },
                Err(mpsc::TryRecvError::Empty) => break,
                Err(mpsc::TryRecvError::Disconnected) => {
                    shutdown = true;
                    break;
                }
            }
        }
        if shutdown {
            break;
        }

        let now = Instant::now();
        let timer_due = wake_at.is_some_and(|at| now >= at);
        let vsync_ns = vsync.take_fired();
        let can_render = handle.vulkan.has_swapchain()
            || (retry_count > 0 && handle.vulkan.has_bound_surface());
        let throttled = !present_immediately
            && vsync_ns.is_some_and(|ts| {
                last_present_vsync_ns.is_some_and(|prev| {
                    let dt = ts.saturating_sub(prev);
                    dt > 0 && dt < MIN_PRESENT_INTERVAL_NS
                })
            });

        if can_render && throttled {
            skipped_vsyncs = skipped_vsyncs.saturating_add(1);
            vsync.request_vsync();
        } else if can_render && (present_immediately || vsync_ns.is_some() || timer_due) {
            wake_at = None;
            let desired_present_time_ns =
                resolve_desired_present_time_ns(vsync_ns, last_present_vsync_ns, skipped_vsyncs);
            skipped_vsyncs = 0;
            let frame_now = resolve_frame_instant(now, vsync_ns, &mut last_vsync_anchor);
            if let Some(ts) = vsync_ns {
                last_present_vsync_ns = Some(ts);
            }
            if vsync_ns.is_some()
                && clock.playing
                && (handle.engine.has_moving_danmaku() || handle.engine.has_due_activations())
            {
                // 渲染开始前先预约下一拍 VSync，避免单帧偶发耗时偏高时错失整拍回调。
                vsync.request_vsync();
            }
            if handle.vulkan.take_atlas_reset_required() {
                handle.engine.reset_atlas_cache();
            }
            sync_engine_viewport_to_swapchain(&mut handle);
            handle.engine.advance_us(clock.frame(frame_now));
            match render_frame(&mut handle, &mut packet, desired_present_time_ns) {
                None if retry_count < MAX_FRAME_RETRIES && handle.vulkan.has_bound_surface() => {
                    retry_count += 1;
                    schedule_next_frame(&mut vsync, &mut wake_at, now + frame_interval(&handle));
                }
                None => {
                    retry_count = 0;
                    wake_at = None;
                    last_present_vsync_ns = None;
                    last_vsync_anchor = None;
                    skipped_vsyncs = 0;
                }
                Some(outcome) => {
                    retry_count = 0;
                    let continuous = matches!(
                        outcome,
                        VulkanRenderOutcome::SwapchainRebuilt | VulkanRenderOutcome::FrameDeferred
                    ) || handle.engine.has_due_activations()
                        || (clock.playing && handle.engine.has_moving_danmaku());
                    if continuous {
                        schedule_next_frame(
                            &mut vsync,
                            &mut wake_at,
                            now + frame_interval(&handle),
                        );
                    } else {
                        last_present_vsync_ns = None;
                        last_vsync_anchor = None;
                        skipped_vsyncs = 0;
                        if clock.playing {
                            wake_at = next_event_wake(&handle, &clock, now);
                        }
                    }
                }
            }
        } else if request_redraw && can_render {
            schedule_next_frame(&mut vsync, &mut wake_at, now);
        }

        let timeout_ms = match wake_at {
            Some(at) => {
                let remaining = at.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    continue;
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
        } else if timeout_ms < 0 {
            match receiver.recv() {
                Ok(command) => pending_command = Some(command),
                Err(_) => break,
            }
        } else {
            match receiver.recv_timeout(Duration::from_millis(timeout_ms as u64)) {
                Ok(command) => pending_command = Some(command),
                Err(mpsc::RecvTimeoutError::Timeout) => {}
                Err(mpsc::RecvTimeoutError::Disconnected) => break,
            }
        }
    }

    unbind_surface(&mut handle);
}

fn schedule_next_frame(
    vsync: &mut VsyncDriver,
    wake_at: &mut Option<Instant>,
    fallback_at: Instant,
) {
    if vsync.has_choreographer() {
        *wake_at = None;
        vsync.request_vsync();
    } else {
        *wake_at = Some(fallback_at);
    }
}

fn next_event_wake(
    handle: &AndroidEngineHandle,
    clock: &PlaybackClock,
    now: Instant,
) -> Option<Instant> {
    handle
        .engine
        .next_event_timestamp_ms()
        .map(|event_ms| now + clock.wait_for(now, event_ms))
}

fn resolve_frame_instant(
    now: Instant,
    vsync_ns: Option<i64>,
    anchor: &mut Option<(i64, Instant)>,
) -> Instant {
    let Some(ts_ns) = vsync_ns else {
        return now;
    };
    let frame_now = match *anchor {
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
    *anchor = Some((ts_ns, frame_now));
    frame_now
}

fn frame_interval(handle: &AndroidEngineHandle) -> Duration {
    handle
        .vulkan
        .display_refresh_duration_ns()
        .filter(|duration| *duration > 0)
        .map(Duration::from_nanos)
        .unwrap_or(FRAME_INTERVAL)
        .clamp(FRAME_INTERVAL, MAX_FRAME_INTERVAL)
}

fn update_engine_viewport(handle: &mut AndroidEngineHandle, width_px: u32, height_px: u32) {
    if width_px <= 1 || height_px <= 1 {
        return;
    }
    let config = handle.engine.config();
    if (config.viewport_width_px - width_px as f32).abs() > 0.5
        || (config.viewport_height_px - height_px as f32).abs() > 0.5
    {
        let mut next = config.clone();
        next.viewport_width_px = width_px as f32;
        next.viewport_height_px = height_px as f32;
        handle.engine.update_config(next);
    }
}

fn sync_engine_viewport_to_swapchain(handle: &mut AndroidEngineHandle) {
    if let Some((sw, sh)) = handle.vulkan.swapchain_extent() {
        update_engine_viewport(handle, sw, sh);
    }
}

fn resolve_desired_present_time_ns(
    vsync_ns: Option<i64>,
    last_present_vsync_ns: Option<i64>,
    skipped_vsyncs: u32,
) -> u64 {
    // 仅在隔帧呈现（如 120Hz->60fps、144Hz->72fps）时锚定目标上屏时刻，
    // 避免快帧提前 1 个 VSync 上屏、慢帧晚 1 个 VSync 上屏造成的 1:3 节拍抖动。
    if skipped_vsyncs == 0 {
        return 0;
    }
    let (Some(ts), Some(prev)) = (vsync_ns, last_present_vsync_ns) else {
        return 0;
    };
    let cadence_ns = ts.saturating_sub(prev);
    if !(MIN_PRESENT_INTERVAL_NS..=MAX_VSYNC_STEP_NS).contains(&cadence_ns) {
        return 0;
    }
    let refresh_ns = cadence_ns / i64::from(skipped_vsyncs.saturating_add(1));
    let target_ns = ts.saturating_add(cadence_ns.saturating_sub(refresh_ns / 2));
    u64::try_from(target_ns).unwrap_or(0)
}

fn render_frame(
    handle: &mut AndroidEngineHandle,
    packet: &mut RenderPacket,
    desired_present_time_ns: u64,
) -> Option<VulkanRenderOutcome> {
    let config = handle.engine.config();
    if config.viewport_width_px <= 2.0 || config.viewport_height_px <= 2.0 {
        return None;
    }
    let surface_needs_clear =
        handle.vulkan.has_surface_content() && handle.engine.active_count() == 0;
    let content_changed = handle.engine.needs_redraw() || surface_needs_clear;
    if !content_changed && handle.vulkan.has_presented_since_rebuild() {
        return Some(VulkanRenderOutcome::SkippedIdle);
    }

    handle.engine.render_packet_into(packet);
    match handle
        .vulkan
        .render_frame_with_present_time(packet, content_changed, desired_present_time_ns)
    {
        Ok(outcome) => {
            if outcome == VulkanRenderOutcome::PresentQueued {
                // 两阶段提交第 2 步：仅在 GPU 实际提交成功后清除拓扑脏标记与图集脏队列。
                handle.engine.commit_presented(&packet.atlas_pages);
                sync_engine_viewport_to_swapchain(handle);
            }
            Some(outcome)
        }
        Err(_) => None,
    }
}

fn unbind_surface(handle: &mut AndroidEngineHandle) {
    handle.vulkan.unbind_android_surface();
    if let Some(native_window) = handle.native_window.take() {
        unsafe { ndk_sys::ANativeWindow_release(native_window.cast()) };
    }
}

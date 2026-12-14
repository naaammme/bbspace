use hermes_core::{Danmaku, DanmakuFilters, EngineConfig, TextRasterizer};
use std::ffi::c_void;
use std::ptr;
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::Instant;

mod render_loop;

pub(crate) struct AndroidRenderThread {
    commands: mpsc::Sender<RenderCommand>,
    looper: *mut ndk_sys::ALooper,
    worker: Option<JoinHandle<()>>,
}

// SAFETY: `ALooper_wake` and `ALooper_release` are thread-safe per Android NDK documentation.
unsafe impl Send for AndroidRenderThread {}
unsafe impl Sync for AndroidRenderThread {}

#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct RenderSettings {
    pub track_height_px: f32,
    pub bottom_padding_ratio: f32,
    pub horizontal_gap_px: f32,
    pub max_active_danmaku: usize,
    pub prevent_overlap: bool,
    pub opacity: f32,
    pub text_scale: f32,
    pub stroke_scale: f32,
    pub scroll_speed: f32,
}

impl RenderSettings {
    pub(crate) fn apply_to(&self, config: &mut EngineConfig) {
        config.track_height_px = self.track_height_px;
        config.horizontal_gap_px = self.horizontal_gap_px;
        config.max_active_danmaku = self.max_active_danmaku;
        config.prevent_overlap = self.prevent_overlap;
        config.opacity = self.opacity;
        config.text_scale = self.text_scale;
        config.stroke_scale = self.stroke_scale;
        config.scroll_speed = self.scroll_speed;
    }
}

pub(crate) enum RenderCommand {
    BindSurface(usize),
    UnbindSurface(mpsc::Sender<()>),
    Resize(u32, u32),
    Playback(Option<u64>, bool, f64, Instant),
    ReplaceWindow {
        items: Vec<Danmaku>,
        preserve_active: bool,
    },
    AppendLiveBatch(Vec<Danmaku>),
    SeekUs(u64),
    UpdateSettings(RenderSettings),
    SetFilters(DanmakuFilters),
    Clear,
    Shutdown,
}

impl AndroidRenderThread {
    pub(crate) fn new(rasterizer: Arc<dyn TextRasterizer>) -> Result<Self, String> {
        let (commands, receiver) = mpsc::channel();
        let (looper_tx, looper_rx) = mpsc::channel::<usize>();
        let worker = thread::Builder::new()
            .name("HermesRender".to_string())
            .spawn(move || {
                render_loop::render_loop(receiver, looper_tx, rasterizer);
            })
            .map_err(|error| error.to_string())?;
        let looper = looper_rx
            .recv()
            .map(|addr| addr as *mut ndk_sys::ALooper)
            .unwrap_or(ptr::null_mut());
        Ok(Self {
            commands,
            looper,
            worker: Some(worker),
        })
    }

    pub(crate) fn send(&self, command: RenderCommand) -> bool {
        if self.commands.send(command).is_ok() {
            self.wake_looper();
            true
        } else {
            false
        }
    }

    fn wake_looper(&self) {
        if !self.looper.is_null() {
            unsafe { ndk_sys::ALooper_wake(self.looper) };
        }
    }

    pub(crate) fn bind_surface(&self, native_window: *mut c_void) {
        if !self.send(RenderCommand::BindSurface(native_window as usize)) {
            unsafe { ndk_sys::ANativeWindow_release(native_window.cast()) };
        }
    }

    pub(crate) fn unbind_surface(&self) {
        let (done, completion) = mpsc::channel();
        if self.send(RenderCommand::UnbindSurface(done)) {
            let _ = completion.recv();
        }
    }
}

impl Drop for AndroidRenderThread {
    fn drop(&mut self) {
        let _ = self.commands.send(RenderCommand::Shutdown);
        self.wake_looper();
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
        if !self.looper.is_null() {
            unsafe { ndk_sys::ALooper_release(self.looper) };
            self.looper = ptr::null_mut();
        }
    }
}

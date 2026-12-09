use hermes_core::{Danmaku, DanmakuFilters, TextRasterizer};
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

pub(crate) enum RenderCommand {
    BindSurface(usize),
    UnbindSurface(mpsc::Sender<()>),
    Resize(u32, u32),
    Playback(Option<u64>, bool, f64, Instant),
    ReplaceWindow {
        items: Vec<Danmaku>,
        preserve_active: bool,
    },
    AppendLive(Danmaku, bool),
    SeekUs(u64),
    UpdateConfig {
        track_height_px: f32,
        top_padding_px: f32,
        bottom_padding_px: f32,
        horizontal_gap_px: f32,
        max_active_danmaku: usize,
        prevent_overlap: bool,
        opacity: f32,
        text_scale: f32,
        scroll_speed: f32,
    },
    SetFilters(DanmakuFilters),
    Clear,
    Shutdown,
}

impl AndroidRenderThread {
    pub(crate) fn new(
        viewport_width_px: f32,
        viewport_height_px: f32,
        rasterizer: Arc<dyn TextRasterizer>,
    ) -> Result<Self, String> {
        let (commands, receiver) = mpsc::channel();
        let (looper_tx, looper_rx) = mpsc::channel::<usize>();
        let worker = thread::Builder::new()
            .name("HermesRender".to_string())
            .spawn(move || {
                render_loop::render_loop(
                    receiver,
                    looper_tx,
                    viewport_width_px,
                    viewport_height_px,
                    rasterizer,
                );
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

    pub(crate) fn bind_surface(&self, native_window: *mut c_void) -> bool {
        if self.send(RenderCommand::BindSurface(native_window as usize)) {
            true
        } else {
            unsafe { ndk_sys::ANativeWindow_release(native_window.cast()) };
            false
        }
    }

    pub(crate) fn unbind_surface(&self) -> bool {
        let (done, completion) = mpsc::channel();
        self.send(RenderCommand::UnbindSurface(done)) && completion.recv().is_ok()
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

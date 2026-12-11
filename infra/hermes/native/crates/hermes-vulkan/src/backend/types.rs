use bytemuck::{Pod, Zeroable};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AndroidSurfaceHandle {
    pub native_window_ptr: *mut core::ffi::c_void,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum VulkanPresentMode {
    #[default]
    Fifo,
    Mailbox,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VulkanRenderOutcome {
    PresentQueued,
    SwapchainRebuilt,
    FrameDeferred,
    SkippedIdle,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VulkanBackendConfig {
    pub max_frames_in_flight: usize,
    pub enable_validation: bool,
    pub present_mode: VulkanPresentMode,
    pub enable_display_timing: bool,
}

impl Default for VulkanBackendConfig {
    fn default() -> Self {
        Self {
            max_frames_in_flight: 2,
            enable_validation: cfg!(debug_assertions),
            present_mode: VulkanPresentMode::Fifo,
            enable_display_timing: true,
        }
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct DrawPushConstants {
    pub viewport: [f32; 2],
    pub atlas_format: u32,
    pub pre_rotation: u32,
}

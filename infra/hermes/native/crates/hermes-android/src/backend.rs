#![cfg(target_os = "android")]

use hermes_core::RenderPacket;
use hermes_gles::{GlesBackend, GlesRenderOutcome};
use hermes_vulkan::{
    AndroidSurfaceHandle, VulkanBackend, VulkanBackendConfig, VulkanRenderOutcome,
};
use std::ffi::c_void;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum RenderOutcome {
    PresentQueued,
    SurfaceRebuilt,
    FrameDeferred,
    SkippedIdle,
}

pub(crate) enum RenderBackend {
    Vulkan(VulkanBackend),
    Gles(GlesBackend),
}

impl RenderBackend {
    pub(crate) fn new(prefer_vulkan: bool) -> Self {
        if prefer_vulkan {
            Self::Vulkan(VulkanBackend::new(VulkanBackendConfig::default()))
        } else {
            Self::Gles(GlesBackend::new())
        }
    }

    pub(crate) fn is_vulkan(&self) -> bool {
        matches!(self, Self::Vulkan(_))
    }

    pub(crate) fn bind_android_surface(&mut self, native_window_ptr: *mut c_void) {
        match self {
            Self::Vulkan(b) => b.bind_android_surface(AndroidSurfaceHandle { native_window_ptr }),
            // SAFETY: RenderLoop 持有 ANativeWindow 引用并在 unbind_android_surface 后才释放。
            Self::Gles(b) => unsafe { b.bind_android_surface(native_window_ptr) },
        }
    }

    pub(crate) fn unbind_android_surface(&mut self) {
        match self {
            Self::Vulkan(b) => b.unbind_android_surface(),
            Self::Gles(b) => b.unbind_android_surface(),
        }
    }

    pub(crate) fn has_bound_surface(&self) -> bool {
        match self {
            Self::Vulkan(b) => b.has_bound_surface(),
            Self::Gles(b) => b.has_bound_surface(),
        }
    }

    pub(crate) fn has_surface(&self) -> bool {
        match self {
            Self::Vulkan(b) => b.has_swapchain(),
            Self::Gles(b) => b.has_surface(),
        }
    }

    pub(crate) fn surface_extent(&self) -> Option<(u32, u32)> {
        match self {
            Self::Vulkan(b) => b.swapchain_extent(),
            Self::Gles(b) => b.surface_extent(),
        }
    }

    pub(crate) fn has_surface_content(&self) -> bool {
        match self {
            Self::Vulkan(b) => b.has_surface_content(),
            Self::Gles(b) => b.has_surface_content(),
        }
    }

    pub(crate) fn has_presented_since_rebuild(&self) -> bool {
        match self {
            Self::Vulkan(b) => b.has_presented_since_rebuild(),
            Self::Gles(b) => b.has_presented_since_rebuild(),
        }
    }

    pub(crate) fn display_refresh_duration_ns(&self) -> Option<u64> {
        match self {
            Self::Vulkan(b) => b.display_refresh_duration_ns(),
            Self::Gles(_) => None,
        }
    }

    pub(crate) fn ensure_runtime(&mut self) -> Result<(), ()> {
        match self {
            Self::Vulkan(b) => b.ensure_runtime().map_err(|_| ()),
            Self::Gles(b) => b.ensure_runtime(),
        }
    }

    pub(crate) fn ensure_surface(&mut self, width_px: u32, height_px: u32) -> Result<(), ()> {
        match self {
            Self::Vulkan(b) => b.ensure_swapchain(width_px, height_px).map_err(|_| ()),
            Self::Gles(b) => b.ensure_surface(width_px, height_px),
        }
    }

    pub(crate) fn take_atlas_reset_required(&mut self) -> bool {
        match self {
            Self::Vulkan(b) => b.take_atlas_reset_required(),
            Self::Gles(b) => b.take_atlas_reset_required(),
        }
    }

    pub(crate) fn render_frame_with_present_time(
        &mut self,
        packet: &RenderPacket,
        content_changed: bool,
        desired_present_time_ns: u64,
    ) -> Result<RenderOutcome, ()> {
        match self {
            Self::Vulkan(b) => b
                .render_frame_with_present_time(packet, content_changed, desired_present_time_ns)
                .map(|o| match o {
                    VulkanRenderOutcome::PresentQueued => RenderOutcome::PresentQueued,
                    VulkanRenderOutcome::SwapchainRebuilt => RenderOutcome::SurfaceRebuilt,
                    VulkanRenderOutcome::FrameDeferred => RenderOutcome::FrameDeferred,
                    VulkanRenderOutcome::SkippedIdle => RenderOutcome::SkippedIdle,
                })
                .map_err(|_| ()),
            Self::Gles(b) => b
                .render_frame_with_present_time(packet, content_changed, desired_present_time_ns)
                .map(|o| match o {
                    GlesRenderOutcome::PresentQueued => RenderOutcome::PresentQueued,
                    GlesRenderOutcome::SkippedIdle => RenderOutcome::SkippedIdle,
                }),
        }
    }
}

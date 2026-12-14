mod draw;
mod error;
mod render;
mod resources;
mod runtime;
mod state;
mod swapchain;
mod types;
mod upload;

use ash::{khr, vk};
use std::ffi::CString;

pub use error::VulkanInitError;
pub use types::{
    AndroidSurfaceHandle, VulkanBackendConfig, VulkanPresentMode, VulkanRenderOutcome,
};

pub struct VulkanBackend {
    config: VulkanBackendConfig,
    bound_surface: Option<AndroidSurfaceHandle>,
    device_ctx: Option<state::VulkanDeviceContext>,
    surface: vk::SurfaceKHR,
    swapchain: Option<state::VulkanSwapchainState>,
    pipeline_state: Option<state::VulkanPipelineState>,
    desired_extent: Option<vk::Extent2D>,
    last_swapchain_extent: Option<vk::Extent2D>,
    atlas_reset_required: bool,
    surface_has_content: bool,
    has_presented_since_rebuild: bool,
}

impl VulkanBackend {
    pub fn new(config: VulkanBackendConfig) -> Self {
        Self {
            config,
            bound_surface: None,
            device_ctx: None,
            surface: vk::SurfaceKHR::null(),
            swapchain: None,
            pipeline_state: None,
            desired_extent: None,
            last_swapchain_extent: None,
            atlas_reset_required: false,
            surface_has_content: false,
            has_presented_since_rebuild: false,
        }
    }

    pub fn bind_android_surface(&mut self, surface: AndroidSurfaceHandle) {
        if self.bound_surface == Some(surface) {
            return;
        }
        self.unbind_android_surface();
        self.bound_surface = Some(surface);
    }

    pub fn unbind_android_surface(&mut self) {
        if let Some(device_ctx) = self
            .device_ctx
            .as_ref()
            .filter(|_| self.surface != vk::SurfaceKHR::null())
        {
            unsafe {
                if let Some(sw) = self.swapchain.take() {
                    let _ = device_ctx.device.device_wait_idle();
                    swapchain::destroy_swapchain_state(&device_ctx.device, sw);
                }
                runtime::destroy_surface(
                    &device_ctx.instance,
                    &device_ctx.surface_loader,
                    self.surface,
                );
                self.surface = vk::SurfaceKHR::null();
            }
        }
        self.bound_surface = None;
        self.desired_extent = None;
        self.last_swapchain_extent = None;
        self.surface_has_content = false;
        self.has_presented_since_rebuild = false;
    }

    pub fn has_bound_surface(&self) -> bool {
        self.bound_surface.is_some()
    }

    pub fn has_swapchain(&self) -> bool {
        self.swapchain.is_some()
    }

    pub fn swapchain_extent(&self) -> Option<(u32, u32)> {
        self.swapchain.as_ref().map(|swapchain| {
            (
                swapchain.logical_extent.width,
                swapchain.logical_extent.height,
            )
        })
    }

    pub fn has_surface_content(&self) -> bool {
        self.surface_has_content
    }

    pub fn has_presented_since_rebuild(&self) -> bool {
        self.has_presented_since_rebuild
    }

    pub fn display_refresh_duration_ns(&self) -> Option<u64> {
        self.swapchain
            .as_ref()
            .and_then(|swapchain| swapchain.refresh_duration_ns)
    }

    pub fn ensure_runtime(&mut self) -> Result<(), VulkanInitError> {
        if self.device_ctx.is_some() && self.surface != vk::SurfaceKHR::null() {
            return Ok(());
        }
        let Some(surface_handle) = self.bound_surface else {
            return Ok(());
        };

        if self.device_ctx.is_none() {
            let entry = unsafe { ash::Entry::load() }
                .map_err(|err| VulkanInitError::Loader(err.to_string()))?;
            let app_name = CString::new("Hermes").expect("static app name");
            let engine_name = CString::new("Hermes").expect("static engine name");
            let app_info = vk::ApplicationInfo::default()
                .application_name(&app_name)
                .engine_name(&engine_name)
                .api_version(vk::API_VERSION_1_0);

            let extension_names = [
                khr::surface::NAME.as_ptr(),
                khr::android_surface::NAME.as_ptr(),
            ];
            #[cfg(debug_assertions)]
            let validation_layer =
                CString::new("VK_LAYER_KHRONOS_validation").expect("static layer");
            #[cfg(debug_assertions)]
            let layer_names = if self.config.enable_validation
                && runtime::has_instance_layer(&entry, &validation_layer)
            {
                vec![validation_layer.as_ptr()]
            } else {
                Vec::new()
            };
            #[cfg(not(debug_assertions))]
            let layer_names: Vec<*const std::ffi::c_char> = Vec::new();

            let create_info = vk::InstanceCreateInfo::default()
                .application_info(&app_info)
                .enabled_extension_names(&extension_names)
                .enabled_layer_names(&layer_names);
            let instance = unsafe { entry.create_instance(&create_info, None) }
                .map_err(VulkanInitError::Instance)?;
            let surface_loader = khr::surface::Instance::new(&entry, &instance);
            let android_surface_loader = khr::android_surface::Instance::new(&entry, &instance);

            let surface =
                match runtime::create_surface(&instance, &android_surface_loader, surface_handle) {
                    Ok(surface) => surface,
                    Err(error) => {
                        unsafe { instance.destroy_instance(None) };
                        return Err(error);
                    }
                };

            let destroy_surface_and_instance = || {
                runtime::destroy_surface(&instance, &surface_loader, surface);
                unsafe { instance.destroy_instance(None) };
            };
            let physical_devices = unsafe { instance.enumerate_physical_devices() }
                .map_err(VulkanInitError::Instance)
                .inspect_err(|_| destroy_surface_and_instance())?;
            let (physical_device, queue_family_index) = runtime::select_physical_device(
                &instance,
                &surface_loader,
                surface,
                &physical_devices,
            )
            .ok_or(VulkanInitError::NoGraphicsQueue)
            .inspect_err(|_| destroy_surface_and_instance())?;

            let properties = unsafe { instance.get_physical_device_properties(physical_device) };
            let optimal_buffer_copy_offset_alignment = properties
                .limits
                .optimal_buffer_copy_offset_alignment
                .max(1);

            let queue_priorities = [1.0f32];
            let queue_info = [vk::DeviceQueueCreateInfo::default()
                .queue_family_index(queue_family_index)
                .queue_priorities(&queue_priorities)];
            let mut device_extensions = vec![khr::swapchain::NAME.as_ptr()];
            let enable_display_timing = self.config.enable_display_timing
                && runtime::supports_display_timing(&instance, physical_device);
            if enable_display_timing {
                device_extensions.push(vk::GOOGLE_DISPLAY_TIMING_NAME.as_ptr());
            }
            let device_info = vk::DeviceCreateInfo::default()
                .queue_create_infos(&queue_info)
                .enabled_extension_names(&device_extensions);
            let device = unsafe { instance.create_device(physical_device, &device_info, None) }
                .map_err(VulkanInitError::Device)
                .inspect_err(|_| destroy_surface_and_instance())?;
            let graphics_queue = unsafe { device.get_device_queue(queue_family_index, 0) };
            let display_timing_loader = if enable_display_timing {
                Some(ash::google::display_timing::Device::new(&instance, &device))
            } else {
                None
            };
            let (descriptor_set_layout, descriptor_pool, sampler, pipeline_layout) =
                resources::create_device_atlas_resources(&device).inspect_err(|_| {
                    unsafe { device.destroy_device(None) };
                    destroy_surface_and_instance();
                })?;
            let (command_pool, frames) = resources::create_frame_resources(
                &device,
                &instance,
                physical_device,
                descriptor_pool,
                queue_family_index,
                self.config.max_frames_in_flight,
            )
            .inspect_err(|_| {
                resources::destroy_device_atlas_resources(
                    &device,
                    descriptor_set_layout,
                    descriptor_pool,
                    sampler,
                    pipeline_layout,
                    [None, None],
                );
                unsafe { device.destroy_device(None) };
                destroy_surface_and_instance();
            })?;

            self.device_ctx = Some(state::VulkanDeviceContext {
                _entry: entry,
                instance,
                surface_loader,
                android_surface_loader,
                physical_device,
                device,
                graphics_queue_family_index: queue_family_index,
                graphics_queue,
                optimal_buffer_copy_offset_alignment,
                display_timing_loader,
                descriptor_set_layout,
                descriptor_pool,
                sampler,
                pipeline_layout,
                command_pool,
                frames,
                current_frame: 0,
                atlas_arrays: [None, None],
                upload_copy_regions: Vec::new(),
            });
            self.surface = surface;
        } else if let Some(device_ctx) = self
            .device_ctx
            .as_ref()
            .filter(|_| self.surface == vk::SurfaceKHR::null())
        {
            let surface = runtime::create_surface(
                &device_ctx.instance,
                &device_ctx.android_surface_loader,
                surface_handle,
            )?;
            // 遵守 VUID-VkSwapchainCreateInfoKHR-surface-01270：对新创建的 surface 重新验证支持性。
            if !runtime::check_surface_support(
                &device_ctx.surface_loader,
                device_ctx.physical_device,
                device_ctx.graphics_queue_family_index,
                surface,
            ) {
                runtime::destroy_surface(&device_ctx.instance, &device_ctx.surface_loader, surface);
                return Err(VulkanInitError::NoGraphicsQueue);
            }
            self.surface = surface;
        }

        Ok(())
    }

    pub fn ensure_swapchain(
        &mut self,
        preferred_width_px: u32,
        preferred_height_px: u32,
    ) -> Result<(), VulkanInitError> {
        self.desired_extent = Some(vk::Extent2D {
            width: preferred_width_px.max(1),
            height: preferred_height_px.max(1),
        });
        self.ensure_runtime()?;
        let device_ctx = self
            .device_ctx
            .as_ref()
            .filter(|_| self.surface != vk::SurfaceKHR::null())
            .ok_or(VulkanInitError::InvalidState("no Android surface bound"))?;
        let extent = swapchain::ensure_swapchain(
            device_ctx,
            self.surface,
            &mut self.swapchain,
            &mut self.pipeline_state,
            preferred_width_px,
            preferred_height_px,
            self.config.present_mode,
        )?;
        self.last_swapchain_extent = Some(extent);
        self.surface_has_content = false;
        self.has_presented_since_rebuild = false;
        Ok(())
    }

    pub fn take_atlas_reset_required(&mut self) -> bool {
        std::mem::take(&mut self.atlas_reset_required)
    }
    pub(super) fn destroy_device_and_pipeline(&mut self) {
        if let Some(device_ctx) = self.device_ctx.take() {
            unsafe {
                let _ = device_ctx.device.device_wait_idle();
            }
            if let Some(pipeline_state) = self.pipeline_state.take() {
                resources::destroy_pipeline_state(&device_ctx.device, pipeline_state);
            }
            runtime::drop_device_context(device_ctx);
        }
    }
}

impl Drop for VulkanBackend {
    fn drop(&mut self) {
        self.unbind_android_surface();
        self.destroy_device_and_pipeline();
    }
}

#[cfg(test)]
mod tests;

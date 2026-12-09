use super::{
    error::VulkanInitError, resources, state::VulkanDeviceContext, types::AndroidSurfaceHandle,
};
#[cfg(debug_assertions)]
use ash::Entry;
use ash::{khr, vk, Instance};
use std::ffi::CStr;

pub(super) fn supports_display_timing(instance: &Instance, physical_device: vk::PhysicalDevice) -> bool {
    let Ok(properties) =
        (unsafe { instance.enumerate_device_extension_properties(physical_device) })
    else {
        return false;
    };
    properties.into_iter().any(|ext| {
        let name = unsafe { CStr::from_ptr(ext.extension_name.as_ptr()) };
        name == vk::GOOGLE_DISPLAY_TIMING_NAME
    })
}

#[cfg(debug_assertions)]
pub(super) fn has_instance_layer(entry: &Entry, target: &CStr) -> bool {
    let Ok(layers) = (unsafe { entry.enumerate_instance_layer_properties() }) else {
        return false;
    };
    layers.into_iter().any(|layer| {
        let name = unsafe { CStr::from_ptr(layer.layer_name.as_ptr()) };
        name == target
    })
}

pub(super) fn check_surface_support(
    surface_loader: &khr::surface::Instance,
    physical_device: vk::PhysicalDevice,
    queue_family_index: u32,
    surface: vk::SurfaceKHR,
) -> bool {
    let mut supported = vk::FALSE;
    let result = unsafe {
        (surface_loader.fp().get_physical_device_surface_support_khr)(
            physical_device,
            queue_family_index,
            surface,
            &mut supported,
        )
    };
    result == vk::Result::SUCCESS && supported == vk::TRUE
}

pub(super) fn create_surface(
    instance: &Instance,
    android_surface_loader: &khr::android_surface::Instance,
    surface_handle: AndroidSurfaceHandle,
) -> Result<vk::SurfaceKHR, VulkanInitError> {
    let surface_info =
        vk::AndroidSurfaceCreateInfoKHR::default().window(surface_handle.native_window_ptr.cast());
    let mut surface = vk::SurfaceKHR::null();
    let create_surface_fn = android_surface_loader.fp().create_android_surface_khr;
    let surface_result = unsafe {
        create_surface_fn(
            instance.handle(),
            &surface_info,
            core::ptr::null(),
            &mut surface,
        )
    };
    if surface_result != vk::Result::SUCCESS {
        return Err(VulkanInitError::Surface(surface_result));
    }
    Ok(surface)
}

pub(super) fn destroy_surface(
    instance: &Instance,
    surface_loader: &khr::surface::Instance,
    surface: vk::SurfaceKHR,
) {
    if surface != vk::SurfaceKHR::null() {
        unsafe {
            (surface_loader.fp().destroy_surface_khr)(
                instance.handle(),
                surface,
                core::ptr::null(),
            );
        }
    }
}

pub(super) fn drop_device_context(device_ctx: VulkanDeviceContext) {
    resources::destroy_frame_resources(
        &device_ctx.device,
        device_ctx.descriptor_pool,
        device_ctx.command_pool,
        device_ctx.frames,
    );
    resources::destroy_device_atlas_resources(
        &device_ctx.device,
        device_ctx.descriptor_set_layout,
        device_ctx.descriptor_pool,
        device_ctx.sampler,
        device_ctx.pipeline_layout,
        device_ctx.atlas_arrays,
    );
    unsafe {
        device_ctx.device.destroy_device(None);
        device_ctx.instance.destroy_instance(None);
    }
}

pub(super) fn select_physical_device(
    instance: &Instance,
    surface_loader: &khr::surface::Instance,
    surface: vk::SurfaceKHR,
    devices: &[vk::PhysicalDevice],
) -> Option<(vk::PhysicalDevice, u32)> {
    for &physical_device in devices {
        let queue_families =
            unsafe { instance.get_physical_device_queue_family_properties(physical_device) };
        for (queue_family_index, queue_family) in queue_families.iter().enumerate() {
            if !queue_family.queue_flags.contains(vk::QueueFlags::GRAPHICS) {
                continue;
            }
            if check_surface_support(
                surface_loader,
                physical_device,
                queue_family_index as u32,
                surface,
            ) {
                return Some((physical_device, queue_family_index as u32));
            }
        }
    }

    None
}

use super::{
    error::VulkanInitError,
    resources::{create_pipeline_state, destroy_pipeline_state},
    state::{VulkanDeviceContext, VulkanPipelineState, VulkanSwapchainState},
    types::VulkanPresentMode,
};
use ash::{khr, vk, Device};

pub(super) fn ensure_swapchain(
    device_ctx: &VulkanDeviceContext,
    surface: vk::SurfaceKHR,
    swapchain_state: &mut Option<VulkanSwapchainState>,
    pipeline_state: &mut Option<VulkanPipelineState>,
    preferred_width_px: u32,
    preferred_height_px: u32,
    preferred_present_mode: VulkanPresentMode,
) -> Result<vk::Extent2D, VulkanInitError> {
    let capabilities = unsafe {
        device_ctx
            .surface_loader
            .get_physical_device_surface_capabilities(device_ctx.physical_device, surface)
    }
    .map_err(VulkanInitError::Surface)?;
    let formats = unsafe {
        device_ctx
            .surface_loader
            .get_physical_device_surface_formats(device_ctx.physical_device, surface)
    }
    .map_err(VulkanInitError::Surface)?;
    if formats.is_empty() {
        return Err(VulkanInitError::InvalidState(
            "surface reported no supported formats",
        ));
    }
    let present_modes = unsafe {
        device_ctx
            .surface_loader
            .get_physical_device_surface_present_modes(device_ctx.physical_device, surface)
    }
    .map_err(VulkanInitError::Surface)?;

    let surface_format = choose_surface_format(&formats);
    let present_mode = choose_present_mode(&present_modes, preferred_present_mode);
    let extent = resolve_surface_extent(&capabilities, preferred_width_px, preferred_height_px);
    let image_count = choose_image_count(&capabilities);
    let pre_transform = select_pre_transform(&capabilities);
    let composite_alpha = select_composite_alpha(capabilities.supported_composite_alpha).ok_or(
        VulkanInitError::InvalidState("surface does not support premultiplied or inherited alpha"),
    )?;

    unsafe {
        device_ctx
            .device
            .device_wait_idle()
            .map_err(VulkanInitError::Device)?;
    }

    // 仅在 surface format 变化时重建 render_pass 与 pipeline，resize 期间完全复用。
    if pipeline_state
        .as_ref()
        .is_none_or(|state| state.format != surface_format.format)
    {
        if let Some(old_pipeline) = pipeline_state.take() {
            destroy_pipeline_state(&device_ctx.device, old_pipeline);
        }
        *pipeline_state = Some(create_pipeline_state(
            &device_ctx.device,
            device_ctx.pipeline_layout,
            surface_format.format,
        )?);
    }
    let render_pass = pipeline_state
        .as_ref()
        .expect("pipeline state initialized")
        .render_pass;

    // 保留旧 swapchain handle 传入 old_swapchain 以支持平滑重建，先销毁依赖它的 views/framebuffers/semaphores。
    let old_swapchain = swapchain_state.take();
    let old_handle = old_swapchain
        .as_ref()
        .map_or(vk::SwapchainKHR::null(), |sw| sw.handle);

    let loader = khr::swapchain::Device::new(&device_ctx.instance, &device_ctx.device);
    let create_info = vk::SwapchainCreateInfoKHR::default()
        .surface(surface)
        .min_image_count(image_count)
        .image_format(surface_format.format)
        .image_color_space(surface_format.color_space)
        .image_extent(extent)
        .image_array_layers(1)
        .image_usage(vk::ImageUsageFlags::COLOR_ATTACHMENT)
        .image_sharing_mode(vk::SharingMode::EXCLUSIVE)
        .pre_transform(pre_transform)
        .composite_alpha(composite_alpha)
        .present_mode(present_mode)
        .clipped(true)
        .old_swapchain(old_handle);

    let created = unsafe { loader.create_swapchain(&create_info, None) }
        .map_err(VulkanInitError::Swapchain);
    if let Some(old) = old_swapchain {
        destroy_swapchain_state(&device_ctx.device, old);
    }
    let handle = created?;

    let refresh_duration_ns = device_ctx
        .display_timing_loader
        .as_ref()
        .and_then(|timing| unsafe { timing.get_refresh_cycle_duration(handle) }.ok())
        .map(|properties| properties.refresh_duration)
        .filter(|&ns| ns > 0);
    let mut swapchain = VulkanSwapchainState {
        loader,
        handle,
        extent,
        images: Vec::new(),
        image_views: Vec::new(),
        framebuffers: Vec::new(),
        image_in_flight_fences: Vec::new(),
        present_semaphores: Vec::new(),
        refresh_duration_ns,
        next_present_id: 1,
    };
    let result = (|| {
        let device = &device_ctx.device;
        swapchain.images = unsafe { swapchain.loader.get_swapchain_images(swapchain.handle) }
            .map_err(VulkanInitError::Swapchain)?;
        let num_images = swapchain.images.len();
        create_swapchain_image_views(
            device,
            surface_format.format,
            &swapchain.images,
            &mut swapchain.image_views,
        )?;
        create_swapchain_framebuffers(
            device,
            render_pass,
            &swapchain.image_views,
            extent,
            &mut swapchain.framebuffers,
        )?;
        let semaphore_info = vk::SemaphoreCreateInfo::default();
        swapchain.present_semaphores.reserve(num_images);
        for _ in 0..num_images {
            swapchain.present_semaphores.push(
                unsafe { device.create_semaphore(&semaphore_info, None) }
                    .map_err(VulkanInitError::Semaphore)?,
            );
        }
        swapchain
            .image_in_flight_fences
            .resize(num_images, vk::Fence::null());
        Ok(())
    })();
    if let Err(error) = result {
        destroy_swapchain_state(&device_ctx.device, swapchain);
        return Err(error);
    }
    *swapchain_state = Some(swapchain);
    Ok(extent)
}

pub(super) fn destroy_swapchain_state(device: &Device, swapchain: VulkanSwapchainState) {
    unsafe {
        for semaphore in swapchain.present_semaphores {
            device.destroy_semaphore(semaphore, None);
        }
        for framebuffer in swapchain.framebuffers {
            device.destroy_framebuffer(framebuffer, None);
        }
        for image_view in swapchain.image_views {
            device.destroy_image_view(image_view, None);
        }
        swapchain.loader.destroy_swapchain(swapchain.handle, None);
    }
}

fn choose_surface_format(formats: &[vk::SurfaceFormatKHR]) -> vk::SurfaceFormatKHR {
    formats
        .iter()
        .copied()
        .find(|format| {
            matches!(
                format.format,
                vk::Format::R8G8B8A8_UNORM | vk::Format::B8G8R8A8_UNORM
            ) && format.color_space == vk::ColorSpaceKHR::SRGB_NONLINEAR
        })
        .or_else(|| {
            formats.iter().copied().find(|format| {
                matches!(
                    format.format,
                    vk::Format::R8G8B8A8_UNORM | vk::Format::B8G8R8A8_UNORM
                )
            })
        })
        .unwrap_or_else(|| formats[0])
}

fn choose_present_mode(
    present_modes: &[vk::PresentModeKHR],
    preferred: VulkanPresentMode,
) -> vk::PresentModeKHR {
    match preferred {
        VulkanPresentMode::Fifo => {
            if present_modes.contains(&vk::PresentModeKHR::FIFO) {
                vk::PresentModeKHR::FIFO
            } else if present_modes.contains(&vk::PresentModeKHR::MAILBOX) {
                vk::PresentModeKHR::MAILBOX
            } else {
                present_modes
                    .first()
                    .copied()
                    .unwrap_or(vk::PresentModeKHR::FIFO)
            }
        }
        VulkanPresentMode::Mailbox => {
            if present_modes.contains(&vk::PresentModeKHR::MAILBOX) {
                vk::PresentModeKHR::MAILBOX
            } else if present_modes.contains(&vk::PresentModeKHR::FIFO) {
                vk::PresentModeKHR::FIFO
            } else {
                present_modes
                    .first()
                    .copied()
                    .unwrap_or(vk::PresentModeKHR::FIFO)
            }
        }
    }
}

pub(super) fn resolve_surface_extent(
    capabilities: &vk::SurfaceCapabilitiesKHR,
    preferred_width_px: u32,
    preferred_height_px: u32,
) -> vk::Extent2D {
    // Android can report the previous buffer extent immediately after SurfaceView resizes.
    // Clamping the host's surfaceChanged dimensions into [min, max] respects fixed-extent drivers too.
    vk::Extent2D {
        width: preferred_width_px.clamp(
            capabilities.min_image_extent.width,
            capabilities.max_image_extent.width,
        ),
        height: preferred_height_px.clamp(
            capabilities.min_image_extent.height,
            capabilities.max_image_extent.height,
        ),
    }
}

fn select_pre_transform(capabilities: &vk::SurfaceCapabilitiesKHR) -> vk::SurfaceTransformFlagsKHR {
    // Shader renders in upright logical surface coordinates; prefer IDENTITY so the compositor
    // handles any display rotation instead of skewing unrotated danmaku quads.
    if capabilities
        .supported_transforms
        .contains(vk::SurfaceTransformFlagsKHR::IDENTITY)
    {
        vk::SurfaceTransformFlagsKHR::IDENTITY
    } else {
        capabilities.current_transform
    }
}

fn choose_image_count(capabilities: &vk::SurfaceCapabilitiesKHR) -> u32 {
    let mut desired = capabilities.min_image_count.saturating_add(1);
    if capabilities.max_image_count != 0 {
        desired = desired.min(capabilities.max_image_count);
    }
    desired.max(capabilities.min_image_count)
}

fn select_composite_alpha(flags: vk::CompositeAlphaFlagsKHR) -> Option<vk::CompositeAlphaFlagsKHR> {
    [
        vk::CompositeAlphaFlagsKHR::PRE_MULTIPLIED,
        vk::CompositeAlphaFlagsKHR::INHERIT,
    ]
    .into_iter()
    .find(|&candidate| flags.contains(candidate))
}

fn create_swapchain_image_views(
    device: &Device,
    format: vk::Format,
    images: &[vk::Image],
    image_views: &mut Vec<vk::ImageView>,
) -> Result<(), VulkanInitError> {
    image_views.reserve(images.len());
    for &image in images {
        let create_info = vk::ImageViewCreateInfo::default()
            .image(image)
            .view_type(vk::ImageViewType::TYPE_2D)
            .format(format)
            .components(vk::ComponentMapping::default())
            .subresource_range(
                vk::ImageSubresourceRange::default()
                    .aspect_mask(vk::ImageAspectFlags::COLOR)
                    .base_mip_level(0)
                    .level_count(1)
                    .base_array_layer(0)
                    .layer_count(1),
            );
        let image_view = unsafe { device.create_image_view(&create_info, None) }
            .map_err(VulkanInitError::ImageView)?;
        image_views.push(image_view);
    }
    Ok(())
}

fn create_swapchain_framebuffers(
    device: &Device,
    render_pass: vk::RenderPass,
    image_views: &[vk::ImageView],
    extent: vk::Extent2D,
    framebuffers: &mut Vec<vk::Framebuffer>,
) -> Result<(), VulkanInitError> {
    framebuffers.reserve(image_views.len());
    for &image_view in image_views {
        let attachments = [image_view];
        let create_info = vk::FramebufferCreateInfo::default()
            .render_pass(render_pass)
            .attachments(&attachments)
            .width(extent.width)
            .height(extent.height)
            .layers(1);
        framebuffers.push(
            unsafe { device.create_framebuffer(&create_info, None) }
                .map_err(VulkanInitError::Framebuffer)?,
        );
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{
        choose_present_mode, choose_surface_format, resolve_surface_extent, select_composite_alpha,
        select_pre_transform,
    };
    use crate::backend::types::VulkanPresentMode;
    use ash::vk;

    #[test]
    fn requested_surface_size_wins_over_the_previous_buffer_extent() {
        let capabilities = vk::SurfaceCapabilitiesKHR {
            current_extent: vk::Extent2D {
                width: 1080,
                height: 608,
            },
            min_image_extent: vk::Extent2D {
                width: 1,
                height: 1,
            },
            max_image_extent: vk::Extent2D {
                width: 4096,
                height: 4096,
            },
            ..Default::default()
        };
        let fullscreen = resolve_surface_extent(&capabilities, 1080, 1920);
        let inline = resolve_surface_extent(
            &vk::SurfaceCapabilitiesKHR {
                current_extent: fullscreen,
                ..capabilities
            },
            1080,
            608,
        );

        assert_eq!((fullscreen.width, fullscreen.height), (1080, 1920));
        assert_eq!((inline.width, inline.height), (1080, 608));
    }

    #[test]
    fn prefers_identity_pre_transform_when_supported() {
        let capabilities = vk::SurfaceCapabilitiesKHR {
            supported_transforms: vk::SurfaceTransformFlagsKHR::IDENTITY
                | vk::SurfaceTransformFlagsKHR::ROTATE_90,
            current_transform: vk::SurfaceTransformFlagsKHR::ROTATE_90,
            ..Default::default()
        };
        assert!(
            select_pre_transform(&capabilities) == vk::SurfaceTransformFlagsKHR::IDENTITY
        );
    }

    #[test]
    fn prefers_premultiplied_alpha_for_overlay_surfaces() {
        let supported =
            vk::CompositeAlphaFlagsKHR::OPAQUE | vk::CompositeAlphaFlagsKHR::PRE_MULTIPLIED;

        assert!(
            select_composite_alpha(supported) == Some(vk::CompositeAlphaFlagsKHR::PRE_MULTIPLIED)
        );
    }

    #[test]
    fn fifo_mode_avoids_mailbox_even_when_available() {
        let modes = [vk::PresentModeKHR::MAILBOX, vk::PresentModeKHR::FIFO];
        assert!(choose_present_mode(&modes, VulkanPresentMode::Fifo) == vk::PresentModeKHR::FIFO);
        assert!(
            choose_present_mode(&modes, VulkanPresentMode::Mailbox) == vk::PresentModeKHR::MAILBOX
        );
    }

    #[test]
    fn prefers_srgb_nonlinear_color_space_for_rgba8_surface_format() {
        let wide_color = vk::SurfaceFormatKHR {
            format: vk::Format::R8G8B8A8_UNORM,
            color_space: vk::ColorSpaceKHR::DISPLAY_P3_NONLINEAR_EXT,
        };
        let srgb = vk::SurfaceFormatKHR {
            format: vk::Format::R8G8B8A8_UNORM,
            color_space: vk::ColorSpaceKHR::SRGB_NONLINEAR,
        };
        let chosen = choose_surface_format(&[wide_color, srgb]);
        assert!(chosen.format == vk::Format::R8G8B8A8_UNORM);
        assert!(chosen.color_space == vk::ColorSpaceKHR::SRGB_NONLINEAR);
    }
}

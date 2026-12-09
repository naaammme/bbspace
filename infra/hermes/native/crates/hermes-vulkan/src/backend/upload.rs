use super::{
    error::VulkanInitError,
    resources::find_memory_type_index,
    state::{AllocatedBuffer, AllocatedImage, AtlasArrayTexture, ATLAS_FORMAT_COUNT},
};
use ash::{vk, Device, Instance};
use hermes_core::{AtlasPageSnapshot, AtlasPixelFormat, AtlasUploadRect, GlyphInstance};

pub(super) struct PendingArrayCopy {
    pub src_image: vk::Image,
    pub src_layout: vk::ImageLayout,
    pub dst_format: AtlasPixelFormat,
    pub copy_layers: u32,
    pub width_px: u32,
    pub height_px: u32,
}

pub(super) struct PendingRectUpload<'a> {
    pub rect: &'a AtlasUploadRect,
    pub staging_offset: vk::DeviceSize,
}

pub(super) struct PendingAtlasUpload<'a> {
    pub format: AtlasPixelFormat,
    pub layer: u32,
    pub clear_layer: bool,
    pub rects: Vec<PendingRectUpload<'a>>,
}

pub(super) const fn atlas_format_index(format: AtlasPixelFormat) -> usize {
    match format {
        AtlasPixelFormat::Rgba8Premul => 0,
        AtlasPixelFormat::MaskStrokeRg8 => 1,
    }
}

pub(super) fn upload_instance_bytes(
    buffer: &AllocatedBuffer,
    instances: &[GlyphInstance],
) -> Result<(), VulkanInitError> {
    if instances.is_empty() {
        return Ok(());
    }
    let bytes = GlyphInstance::as_byte_slice(instances);
    if buffer.mapped_ptr.is_null() || buffer.size < bytes.len() as vk::DeviceSize {
        return Err(VulkanInitError::InvalidState(
            "instance buffer is not mapped or too small",
        ));
    }
    unsafe {
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), buffer.mapped_ptr, bytes.len());
    }
    Ok(())
}

pub(super) fn ensure_atlas_arrays<'a>(
    device: &Device,
    instance: &Instance,
    physical_device: vk::PhysicalDevice,
    atlas_arrays: &mut [Option<AtlasArrayTexture>; ATLAS_FORMAT_COUNT],
    retired_atlas_textures: &mut Vec<AtlasArrayTexture>,
    descriptor_pool: vk::DescriptorPool,
    descriptor_set_layout: vk::DescriptorSetLayout,
    sampler: vk::Sampler,
    atlas_pages: &'a [AtlasPageSnapshot],
) -> Result<(Vec<PendingArrayCopy>, Vec<PendingAtlasUpload<'a>>), VulkanInitError> {
    let mut needed_layers = [0u32; ATLAS_FORMAT_COUNT];
    let mut needed_extent = [(0u32, 0u32); ATLAS_FORMAT_COUNT];
    for page in atlas_pages {
        let fmt_idx = atlas_format_index(page.format);
        needed_layers[fmt_idx] = needed_layers[fmt_idx].max(page.layer + 1);
        needed_extent[fmt_idx] = (page.width_px, page.height_px);
    }

    let mut pending_copies = Vec::new();
    for (fmt_idx, format) in [
        AtlasPixelFormat::Rgba8Premul,
        AtlasPixelFormat::MaskStrokeRg8,
    ]
    .into_iter()
    .enumerate()
    {
        let required_layers = needed_layers[fmt_idx];
        if required_layers == 0 {
            continue;
        }
        let (width_px, height_px) = needed_extent[fmt_idx];
        let needs_recreate = match atlas_arrays[fmt_idx] {
            Some(array) => {
                array.width_px != width_px
                    || array.height_px != height_px
                    || array.layer_count < required_layers
            }
            None => true,
        };
        if needs_recreate {
            let min_layers = if format == AtlasPixelFormat::MaskStrokeRg8 {
                4
            } else {
                1
            };
            let layer_count = required_layers.max(min_layers).next_power_of_two();
            let new_array = create_atlas_array_texture(
                device,
                instance,
                physical_device,
                descriptor_pool,
                descriptor_set_layout,
                sampler,
                width_px,
                height_px,
                layer_count,
                format,
            )?;
            if let Some(old_array) = atlas_arrays[fmt_idx].take() {
                if old_array.width_px == width_px
                    && old_array.height_px == height_px
                    && old_array.layout != vk::ImageLayout::UNDEFINED
                {
                    pending_copies.push(PendingArrayCopy {
                        src_image: old_array.image.image,
                        src_layout: old_array.layout,
                        dst_format: format,
                        copy_layers: old_array.layer_count.min(required_layers),
                        width_px,
                        height_px,
                    });
                }
                // 延迟到同一帧槽位再次轮转并通过 fence 后再销毁，避免阻塞 GPU 管线。
                retired_atlas_textures.push(old_array);
            }
            atlas_arrays[fmt_idx] = Some(new_array);
        }
    }

    let mut pending_uploads = Vec::new();
    for page in atlas_pages {
        let rects = page
            .uploads
            .iter()
            .filter(|rect| rect.width_px > 0 && rect.height_px > 0 && !rect.pixels.is_empty())
            .map(|rect| PendingRectUpload {
                rect,
                staging_offset: 0,
            })
            .collect::<Vec<_>>();
        if page.clear_layer || !rects.is_empty() {
            pending_uploads.push(PendingAtlasUpload {
                format: page.format,
                layer: page.layer,
                clear_layer: page.clear_layer,
                rects,
            });
        }
    }
    Ok((pending_copies, pending_uploads))
}

fn create_atlas_array_texture(
    device: &Device,
    instance: &Instance,
    physical_device: vk::PhysicalDevice,
    descriptor_pool: vk::DescriptorPool,
    descriptor_set_layout: vk::DescriptorSetLayout,
    sampler: vk::Sampler,
    width_px: u32,
    height_px: u32,
    layer_count: u32,
    format: AtlasPixelFormat,
) -> Result<AtlasArrayTexture, VulkanInitError> {
    let vk_format = match format {
        AtlasPixelFormat::MaskStrokeRg8 => vk::Format::R8G8_UNORM,
        AtlasPixelFormat::Rgba8Premul => vk::Format::R8G8B8A8_UNORM,
    };
    let image_info = vk::ImageCreateInfo::default()
        .image_type(vk::ImageType::TYPE_2D)
        .format(vk_format)
        .extent(vk::Extent3D {
            width: width_px,
            height: height_px,
            depth: 1,
        })
        .mip_levels(1)
        .array_layers(layer_count)
        .samples(vk::SampleCountFlags::TYPE_1)
        .tiling(vk::ImageTiling::OPTIMAL)
        .usage(
            vk::ImageUsageFlags::TRANSFER_SRC
                | vk::ImageUsageFlags::TRANSFER_DST
                | vk::ImageUsageFlags::SAMPLED,
        )
        .sharing_mode(vk::SharingMode::EXCLUSIVE)
        .initial_layout(vk::ImageLayout::UNDEFINED);
    let image =
        unsafe { device.create_image(&image_info, None) }.map_err(VulkanInitError::Device)?;
    let requirements = unsafe { device.get_image_memory_requirements(image) };
    let mut memory = vk::DeviceMemory::null();
    let mut view = vk::ImageView::null();
    let descriptor_set = (|| {
        let memory_type_index = find_memory_type_index(
            instance,
            physical_device,
            requirements.memory_type_bits,
            vk::MemoryPropertyFlags::DEVICE_LOCAL,
        )
        .ok_or_else(|| {
            VulkanInitError::Render("no device local memory type for atlas image".to_string())
        })?;
        let memory_info = vk::MemoryAllocateInfo::default()
            .allocation_size(requirements.size)
            .memory_type_index(memory_type_index);
        memory = unsafe { device.allocate_memory(&memory_info, None) }
            .map_err(VulkanInitError::Memory)?;
        unsafe {
            device
                .bind_image_memory(image, memory, 0)
                .map_err(VulkanInitError::Memory)?;
        }
        let view_info = vk::ImageViewCreateInfo::default()
            .image(image)
            .view_type(vk::ImageViewType::TYPE_2D_ARRAY)
            .format(vk_format)
            .subresource_range(
                vk::ImageSubresourceRange::default()
                    .aspect_mask(vk::ImageAspectFlags::COLOR)
                    .base_mip_level(0)
                    .level_count(1)
                    .base_array_layer(0)
                    .layer_count(layer_count),
            );
        view = unsafe { device.create_image_view(&view_info, None) }
            .map_err(VulkanInitError::ImageView)?;
        let layouts = [descriptor_set_layout];
        let allocate_info = vk::DescriptorSetAllocateInfo::default()
            .descriptor_pool(descriptor_pool)
            .set_layouts(&layouts);
        unsafe { device.allocate_descriptor_sets(&allocate_info) }
            .map(|sets| sets[0])
            .map_err(VulkanInitError::DescriptorSet)
    })()
    .inspect_err(|_| unsafe {
        if view != vk::ImageView::null() {
            device.destroy_image_view(view, None);
        }
        device.destroy_image(image, None);
        if memory != vk::DeviceMemory::null() {
            device.free_memory(memory, None);
        }
    })?;
    let image_info = [vk::DescriptorImageInfo::default()
        .image_view(view)
        .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL)];
    let sampler_info = [vk::DescriptorImageInfo::default().sampler(sampler)];
    let writes = [
        vk::WriteDescriptorSet::default()
            .dst_set(descriptor_set)
            .dst_binding(0)
            .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
            .image_info(&image_info),
        vk::WriteDescriptorSet::default()
            .dst_set(descriptor_set)
            .dst_binding(1)
            .descriptor_type(vk::DescriptorType::SAMPLER)
            .image_info(&sampler_info),
    ];
    unsafe {
        device.update_descriptor_sets(&writes, &[]);
    }
    Ok(AtlasArrayTexture {
        image: AllocatedImage {
            image,
            memory,
            view,
        },
        descriptor_set,
        width_px,
        height_px,
        layer_count,
        layout: vk::ImageLayout::UNDEFINED,
    })
}

fn lcm_u64(a: u64, b: u64) -> u64 {
    let (mut x, mut y) = (a.max(1), b.max(1));
    while y != 0 {
        let r = x % y;
        x = y;
        y = r;
    }
    (a.max(1) / x).saturating_mul(b.max(1))
}

pub(super) fn layout_staging_uploads(
    uploads: &mut [PendingAtlasUpload<'_>],
    optimal_alignment: vk::DeviceSize,
) -> vk::DeviceSize {
    let mut end: vk::DeviceSize = 0;
    let base_alignment = optimal_alignment.max(1);
    for upload in uploads {
        // 同时满足 texel block 对齐（VUID）和硬件 optimalBufferCopyOffsetAlignment。
        let align = lcm_u64(base_alignment, u64::from(upload.format.bytes_per_pixel()));
        for rect_upload in &mut upload.rects {
            let start = end.next_multiple_of(align);
            rect_upload.staging_offset = start;
            end = start + rect_upload.rect.pixels.len() as vk::DeviceSize;
        }
    }
    end
}

pub(super) fn write_pending_atlas_uploads(
    staging_buffer: &AllocatedBuffer,
    pending_uploads: &[PendingAtlasUpload<'_>],
    required_size: vk::DeviceSize,
) -> Result<(), VulkanInitError> {
    if pending_uploads.is_empty() || required_size == 0 {
        return Ok(());
    }
    if staging_buffer.mapped_ptr.is_null() || staging_buffer.size < required_size {
        return Err(VulkanInitError::InvalidState(
            "frame staging buffer is not mapped or smaller than atlas upload payload",
        ));
    }
    unsafe {
        for upload in pending_uploads {
            for rect_upload in &upload.rects {
                let bytes = rect_upload.rect.pixels.len();
                std::ptr::copy_nonoverlapping(
                    rect_upload.rect.pixels.as_ptr(),
                    staging_buffer
                        .mapped_ptr
                        .add(rect_upload.staging_offset as usize),
                    bytes,
                );
            }
        }
    }
    Ok(())
}

pub(super) fn record_pending_atlas_uploads(
    device: &Device,
    command_buffer: vk::CommandBuffer,
    staging_buffer: &AllocatedBuffer,
    atlas_arrays: &mut [Option<AtlasArrayTexture>; ATLAS_FORMAT_COUNT],
    pending_copies: &[PendingArrayCopy],
    pending_uploads: &[PendingAtlasUpload<'_>],
    copy_regions: &mut Vec<vk::BufferImageCopy>,
) {
    for copy in pending_copies {
        let Some(Some(dst)) = atlas_arrays.get_mut(atlas_format_index(copy.dst_format)) else {
            continue;
        };
        transition_image_layout(
            device,
            command_buffer,
            copy.src_image,
            copy.src_layout,
            vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
            0,
            copy.copy_layers,
        );
        transition_image_layout(
            device,
            command_buffer,
            dst.image.image,
            dst.layout,
            vk::ImageLayout::TRANSFER_DST_OPTIMAL,
            0,
            dst.layer_count,
        );
        let region = [vk::ImageCopy::default()
            .src_subresource(
                vk::ImageSubresourceLayers::default()
                    .aspect_mask(vk::ImageAspectFlags::COLOR)
                    .mip_level(0)
                    .base_array_layer(0)
                    .layer_count(copy.copy_layers),
            )
            .dst_subresource(
                vk::ImageSubresourceLayers::default()
                    .aspect_mask(vk::ImageAspectFlags::COLOR)
                    .mip_level(0)
                    .base_array_layer(0)
                    .layer_count(copy.copy_layers),
            )
            .extent(vk::Extent3D {
                width: copy.width_px,
                height: copy.height_px,
                depth: 1,
            })];
        unsafe {
            device.cmd_copy_image(
                command_buffer,
                copy.src_image,
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                dst.image.image,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                &region,
            );
        }
        transition_image_layout(
            device,
            command_buffer,
            dst.image.image,
            vk::ImageLayout::TRANSFER_DST_OPTIMAL,
            vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
            0,
            dst.layer_count,
        );
        dst.layout = vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL;
    }

    let clear_zero = vk::ClearColorValue {
        float32: [0.0, 0.0, 0.0, 0.0],
    };
    for upload in pending_uploads {
        let Some(Some(array_tex)) = atlas_arrays.get_mut(atlas_format_index(upload.format)) else {
            continue;
        };
        let (transition_base, transition_count) = if array_tex.layout == vk::ImageLayout::UNDEFINED
        {
            (0, array_tex.layer_count)
        } else {
            (upload.layer, 1)
        };
        transition_image_layout(
            device,
            command_buffer,
            array_tex.image.image,
            array_tex.layout,
            vk::ImageLayout::TRANSFER_DST_OPTIMAL,
            transition_base,
            transition_count,
        );
        if upload.clear_layer {
            let clear_range = [vk::ImageSubresourceRange::default()
                .aspect_mask(vk::ImageAspectFlags::COLOR)
                .base_mip_level(0)
                .level_count(1)
                .base_array_layer(upload.layer)
                .layer_count(1)];
            unsafe {
                device.cmd_clear_color_image(
                    command_buffer,
                    array_tex.image.image,
                    vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                    &clear_zero,
                    &clear_range,
                );
            }
            if !upload.rects.is_empty() {
                // 同步 clear 与后续 copy 对同一 layer 的 TRANSFER_WRITE，避免 WAW 竞态。
                let waw_barrier = [vk::ImageMemoryBarrier::default()
                    .old_layout(vk::ImageLayout::TRANSFER_DST_OPTIMAL)
                    .new_layout(vk::ImageLayout::TRANSFER_DST_OPTIMAL)
                    .src_access_mask(vk::AccessFlags::TRANSFER_WRITE)
                    .dst_access_mask(vk::AccessFlags::TRANSFER_WRITE)
                    .image(array_tex.image.image)
                    .subresource_range(clear_range[0])];
                unsafe {
                    device.cmd_pipeline_barrier(
                        command_buffer,
                        vk::PipelineStageFlags::TRANSFER,
                        vk::PipelineStageFlags::TRANSFER,
                        vk::DependencyFlags::empty(),
                        &[],
                        &[],
                        &waw_barrier,
                    );
                }
            }
        }
        if !upload.rects.is_empty() {
            copy_regions.clear();
            copy_regions.extend(upload.rects.iter().map(|rect_upload| {
                vk::BufferImageCopy::default()
                    .buffer_offset(rect_upload.staging_offset)
                    .buffer_row_length(rect_upload.rect.width_px)
                    .buffer_image_height(rect_upload.rect.height_px)
                    .image_subresource(
                        vk::ImageSubresourceLayers::default()
                            .aspect_mask(vk::ImageAspectFlags::COLOR)
                            .mip_level(0)
                            .base_array_layer(upload.layer)
                            .layer_count(1),
                    )
                    .image_offset(vk::Offset3D {
                        x: rect_upload.rect.x_px as i32,
                        y: rect_upload.rect.y_px as i32,
                        z: 0,
                    })
                    .image_extent(vk::Extent3D {
                        width: rect_upload.rect.width_px,
                        height: rect_upload.rect.height_px,
                        depth: 1,
                    })
            }));
            unsafe {
                device.cmd_copy_buffer_to_image(
                    command_buffer,
                    staging_buffer.buffer,
                    array_tex.image.image,
                    vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                    copy_regions,
                );
            }
        }
        transition_image_layout(
            device,
            command_buffer,
            array_tex.image.image,
            vk::ImageLayout::TRANSFER_DST_OPTIMAL,
            vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
            transition_base,
            transition_count,
        );
        array_tex.layout = vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL;
    }
}

fn transition_image_layout(
    device: &Device,
    command_buffer: vk::CommandBuffer,
    image: vk::Image,
    old_layout: vk::ImageLayout,
    new_layout: vk::ImageLayout,
    base_array_layer: u32,
    layer_count: u32,
) {
    let (src_stage, src_access, dst_stage, dst_access) = match (old_layout, new_layout) {
        (vk::ImageLayout::UNDEFINED, vk::ImageLayout::TRANSFER_DST_OPTIMAL) => (
            vk::PipelineStageFlags::TOP_OF_PIPE,
            vk::AccessFlags::empty(),
            vk::PipelineStageFlags::TRANSFER,
            vk::AccessFlags::TRANSFER_WRITE,
        ),
        (vk::ImageLayout::TRANSFER_DST_OPTIMAL, vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL) => (
            vk::PipelineStageFlags::TRANSFER,
            vk::AccessFlags::TRANSFER_WRITE,
            vk::PipelineStageFlags::FRAGMENT_SHADER,
            vk::AccessFlags::SHADER_READ,
        ),
        (vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL, vk::ImageLayout::TRANSFER_DST_OPTIMAL) => (
            vk::PipelineStageFlags::FRAGMENT_SHADER,
            vk::AccessFlags::SHADER_READ,
            vk::PipelineStageFlags::TRANSFER,
            vk::AccessFlags::TRANSFER_WRITE,
        ),
        (vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL, vk::ImageLayout::TRANSFER_SRC_OPTIMAL) => (
            vk::PipelineStageFlags::FRAGMENT_SHADER,
            vk::AccessFlags::SHADER_READ,
            vk::PipelineStageFlags::TRANSFER,
            vk::AccessFlags::TRANSFER_READ,
        ),
        _ => (
            vk::PipelineStageFlags::ALL_COMMANDS,
            vk::AccessFlags::MEMORY_WRITE,
            vk::PipelineStageFlags::ALL_COMMANDS,
            vk::AccessFlags::MEMORY_READ | vk::AccessFlags::MEMORY_WRITE,
        ),
    };
    let barriers = [vk::ImageMemoryBarrier::default()
        .old_layout(old_layout)
        .new_layout(new_layout)
        .src_access_mask(src_access)
        .dst_access_mask(dst_access)
        .image(image)
        .subresource_range(
            vk::ImageSubresourceRange::default()
                .aspect_mask(vk::ImageAspectFlags::COLOR)
                .base_mip_level(0)
                .level_count(1)
                .base_array_layer(base_array_layer)
                .layer_count(layer_count),
        )];
    unsafe {
        device.cmd_pipeline_barrier(
            command_buffer,
            src_stage,
            dst_stage,
            vk::DependencyFlags::empty(),
            &[],
            &[],
            &barriers,
        );
    }
}

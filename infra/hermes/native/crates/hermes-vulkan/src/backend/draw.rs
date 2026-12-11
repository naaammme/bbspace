use super::{
    error::VulkanInitError,
    state::{AllocatedBuffer, AtlasArrayTexture, ATLAS_FORMAT_COUNT},
    types::DrawPushConstants,
    upload::{
        atlas_format_index, record_pending_atlas_uploads, PendingArrayCopy, PendingAtlasUpload,
    },
};
use ash::{vk, Device};
use bytemuck::bytes_of;
use hermes_core::RenderBatch;

pub(super) struct DrawTarget {
    pub render_pass: vk::RenderPass,
    pub pipeline_layout: vk::PipelineLayout,
    pub pipeline: vk::Pipeline,
    pub framebuffer: vk::Framebuffer,
    pub extent: vk::Extent2D,
    pub logical_extent: vk::Extent2D,
    pub pre_rotation: u32,
}

pub(super) fn record_draw_commands(
    device: &Device,
    target: &DrawTarget,
    command_buffer: vk::CommandBuffer,
    instance_buffer: vk::Buffer,
    staging_buffer: &AllocatedBuffer,
    atlas_arrays: &mut [Option<AtlasArrayTexture>; ATLAS_FORMAT_COUNT],
    pending_copies: &[PendingArrayCopy],
    pending_atlas_uploads: &[PendingAtlasUpload<'_>],
    copy_regions: &mut Vec<vk::BufferImageCopy>,
    batches: &[RenderBatch],
) -> Result<(), VulkanInitError> {
    let begin_info =
        vk::CommandBufferBeginInfo::default().flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT);
    unsafe {
        device
            .begin_command_buffer(command_buffer, &begin_info)
            .map_err(VulkanInitError::CommandBuffer)?;
    }
    record_pending_atlas_uploads(
        device,
        command_buffer,
        staging_buffer,
        atlas_arrays,
        pending_copies,
        pending_atlas_uploads,
        copy_regions,
    );
    let full_rect = vk::Rect2D {
        offset: vk::Offset2D { x: 0, y: 0 },
        extent: target.extent,
    };
    let clear_values = [vk::ClearValue {
        color: vk::ClearColorValue {
            float32: [0.0, 0.0, 0.0, 0.0],
        },
    }];
    let render_pass_info = vk::RenderPassBeginInfo::default()
        .render_pass(target.render_pass)
        .framebuffer(target.framebuffer)
        .render_area(full_rect)
        .clear_values(&clear_values);
    unsafe {
        device.cmd_begin_render_pass(
            command_buffer,
            &render_pass_info,
            vk::SubpassContents::INLINE,
        );
        device.cmd_bind_pipeline(
            command_buffer,
            vk::PipelineBindPoint::GRAPHICS,
            target.pipeline,
        );
    }
    let viewport = [vk::Viewport::default()
        .x(0.0)
        .y(0.0)
        .width(target.extent.width as f32)
        .height(target.extent.height as f32)
        .min_depth(0.0)
        .max_depth(1.0)];
    let scissors = [full_rect];
    unsafe {
        device.cmd_set_viewport(command_buffer, 0, &viewport);
        device.cmd_set_scissor(command_buffer, 0, &scissors);
        device.cmd_bind_vertex_buffers(command_buffer, 0, &[instance_buffer], &[0]);
    }

    for batch in batches {
        let format_idx = atlas_format_index(batch.atlas_format);
        let Some(Some(texture)) = atlas_arrays.get(format_idx) else {
            continue;
        };
        let descriptor_sets = [texture.descriptor_set];
        let push_constants = DrawPushConstants {
            viewport: [
                target.logical_extent.width as f32,
                target.logical_extent.height as f32,
            ],
            atlas_format: format_idx as u32,
            pre_rotation: target.pre_rotation,
        };
        unsafe {
            device.cmd_bind_descriptor_sets(
                command_buffer,
                vk::PipelineBindPoint::GRAPHICS,
                target.pipeline_layout,
                0,
                &descriptor_sets,
                &[],
            );
            device.cmd_push_constants(
                command_buffer,
                target.pipeline_layout,
                vk::ShaderStageFlags::VERTEX | vk::ShaderStageFlags::FRAGMENT,
                0,
                bytes_of(&push_constants),
            );
            device.cmd_draw(command_buffer, 4, batch.instance_count, 0, batch.start_instance);
        }
    }

    unsafe {
        device.cmd_end_render_pass(command_buffer);
        device
            .end_command_buffer(command_buffer)
            .map_err(VulkanInitError::CommandBuffer)?;
    }
    Ok(())
}

use super::{
    error::VulkanInitError,
    state::{
        AllocatedBuffer, AtlasArrayTexture, FrameState, VulkanPipelineState, ATLAS_FORMAT_COUNT,
        MAX_ATLAS_DESCRIPTOR_SETS,
    },
    types::DrawPushConstants,
};
use ash::{util, vk, Device, Instance};
use hermes_core::GlyphInstance;
use std::ffi::CString;
use std::io::Cursor;
use std::mem::{offset_of, size_of};
use std::ptr;

const INITIAL_INSTANCE_BUFFER_BYTES: vk::DeviceSize = 4 * 1024;
const INITIAL_STAGING_BUFFER_BYTES: vk::DeviceSize = 512 * 1024;

pub(super) fn create_pipeline_state(
    device: &Device,
    pipeline_layout: vk::PipelineLayout,
    format: vk::Format,
) -> Result<VulkanPipelineState, VulkanInitError> {
    let render_pass = create_render_pass(device, format)?;
    let pipeline = match create_pipeline(device, render_pass, pipeline_layout) {
        Ok(pipeline) => pipeline,
        Err(err) => {
            unsafe { device.destroy_render_pass(render_pass, None) };
            return Err(err);
        }
    };
    Ok(VulkanPipelineState {
        format,
        render_pass,
        pipeline,
    })
}

pub(super) fn destroy_pipeline_state(device: &Device, state: VulkanPipelineState) {
    unsafe {
        device.destroy_pipeline(state.pipeline, None);
        device.destroy_render_pass(state.render_pass, None);
    }
}

fn create_render_pass(device: &Device, format: vk::Format) -> Result<vk::RenderPass, VulkanInitError> {
    let attachments = [vk::AttachmentDescription::default()
        .format(format)
        .samples(vk::SampleCountFlags::TYPE_1)
        .load_op(vk::AttachmentLoadOp::CLEAR)
        .store_op(vk::AttachmentStoreOp::STORE)
        .stencil_load_op(vk::AttachmentLoadOp::DONT_CARE)
        .stencil_store_op(vk::AttachmentStoreOp::DONT_CARE)
        .initial_layout(vk::ImageLayout::UNDEFINED)
        .final_layout(vk::ImageLayout::PRESENT_SRC_KHR)];
    let color_attachments = [vk::AttachmentReference::default()
        .attachment(0)
        .layout(vk::ImageLayout::COLOR_ATTACHMENT_OPTIMAL)];
    let subpasses = [vk::SubpassDescription::default()
        .pipeline_bind_point(vk::PipelineBindPoint::GRAPHICS)
        .color_attachments(&color_attachments)];
    let dependencies = [
        vk::SubpassDependency::default()
            .src_subpass(vk::SUBPASS_EXTERNAL)
            .dst_subpass(0)
            .src_stage_mask(vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT)
            .dst_stage_mask(vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT)
            .dst_access_mask(vk::AccessFlags::COLOR_ATTACHMENT_WRITE),
        vk::SubpassDependency::default()
            .src_subpass(0)
            .dst_subpass(vk::SUBPASS_EXTERNAL)
            .src_stage_mask(vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT)
            .dst_stage_mask(vk::PipelineStageFlags::BOTTOM_OF_PIPE)
            .src_access_mask(vk::AccessFlags::COLOR_ATTACHMENT_WRITE),
    ];
    let create_info = vk::RenderPassCreateInfo::default()
        .attachments(&attachments)
        .subpasses(&subpasses)
        .dependencies(&dependencies);
    unsafe { device.create_render_pass(&create_info, None) }.map_err(VulkanInitError::RenderPass)
}

pub(super) fn create_device_atlas_resources(
    device: &Device,
) -> Result<
    (
        vk::DescriptorSetLayout,
        vk::DescriptorPool,
        vk::Sampler,
        vk::PipelineLayout,
    ),
    VulkanInitError,
> {
    let descriptor_set_layout = create_descriptor_set_layout(device)?;
    let descriptor_pool = match create_descriptor_pool(device) {
        Ok(pool) => pool,
        Err(err) => {
            unsafe { device.destroy_descriptor_set_layout(descriptor_set_layout, None) };
            return Err(err);
        }
    };
    let sampler = match create_sampler(device) {
        Ok(sampler) => sampler,
        Err(err) => {
            unsafe {
                device.destroy_descriptor_pool(descriptor_pool, None);
                device.destroy_descriptor_set_layout(descriptor_set_layout, None);
            }
            return Err(err);
        }
    };
    let pipeline_layout = match create_pipeline_layout(device, descriptor_set_layout) {
        Ok(layout) => layout,
        Err(err) => {
            unsafe {
                device.destroy_sampler(sampler, None);
                device.destroy_descriptor_pool(descriptor_pool, None);
                device.destroy_descriptor_set_layout(descriptor_set_layout, None);
            }
            return Err(err);
        }
    };
    Ok((
        descriptor_set_layout,
        descriptor_pool,
        sampler,
        pipeline_layout,
    ))
}

pub(super) fn destroy_atlas_texture(
    device: &Device,
    descriptor_pool: vk::DescriptorPool,
    texture: AtlasArrayTexture,
) {
    unsafe {
        device
            .free_descriptor_sets(descriptor_pool, &[texture.descriptor_set])
            .ok();
        device.destroy_image_view(texture.image.view, None);
        device.destroy_image(texture.image.image, None);
        device.free_memory(texture.image.memory, None);
    }
}

pub(super) fn destroy_device_atlas_resources(
    device: &Device,
    descriptor_set_layout: vk::DescriptorSetLayout,
    descriptor_pool: vk::DescriptorPool,
    sampler: vk::Sampler,
    pipeline_layout: vk::PipelineLayout,
    atlas_arrays: [Option<AtlasArrayTexture>; ATLAS_FORMAT_COUNT],
) {
    for atlas in atlas_arrays.into_iter().flatten() {
        destroy_atlas_texture(device, descriptor_pool, atlas);
    }
    unsafe {
        device.destroy_pipeline_layout(pipeline_layout, None);
        device.destroy_sampler(sampler, None);
        device.destroy_descriptor_pool(descriptor_pool, None);
        device.destroy_descriptor_set_layout(descriptor_set_layout, None);
    }
}

pub(super) fn create_frame_resources(
    device: &Device,
    instance: &Instance,
    physical_device: vk::PhysicalDevice,
    descriptor_pool: vk::DescriptorPool,
    queue_family_index: u32,
    frame_count: usize,
) -> Result<(vk::CommandPool, Vec<FrameState>), VulkanInitError> {
    let frame_count = frame_count.clamp(1, 3);
    let command_pool_info = vk::CommandPoolCreateInfo::default()
        .queue_family_index(queue_family_index)
        .flags(vk::CommandPoolCreateFlags::RESET_COMMAND_BUFFER);
    let command_pool = unsafe { device.create_command_pool(&command_pool_info, None) }
        .map_err(VulkanInitError::CommandPool)?;
    let mut frames = Vec::with_capacity(frame_count);
    let result = (|| {
        let command_buffer_info = vk::CommandBufferAllocateInfo::default()
            .command_pool(command_pool)
            .level(vk::CommandBufferLevel::PRIMARY)
            .command_buffer_count(frame_count as u32);
        let command_buffers = unsafe { device.allocate_command_buffers(&command_buffer_info) }
            .map_err(VulkanInitError::CommandBuffer)?;
        let acquire_fence_info = vk::FenceCreateInfo::default();
        let in_flight_fence_info =
            vk::FenceCreateInfo::default().flags(vk::FenceCreateFlags::SIGNALED);
        let host_memory =
            vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT;
        for command_buffer in command_buffers {
            frames.push(FrameState {
                command_buffer,
                ..FrameState::default()
            });
            let frame = frames.last_mut().expect("just pushed frame");
            frame.acquire_fence = unsafe { device.create_fence(&acquire_fence_info, None) }
                .map_err(VulkanInitError::Fence)?;
            frame.in_flight_fence = unsafe { device.create_fence(&in_flight_fence_info, None) }
                .map_err(VulkanInitError::Fence)?;
            frame.instance_buffer = create_buffer_with_handles(
                device,
                instance,
                physical_device,
                INITIAL_INSTANCE_BUFFER_BYTES,
                vk::BufferUsageFlags::VERTEX_BUFFER,
                host_memory,
            )?;
            frame.staging_buffer = create_buffer_with_handles(
                device,
                instance,
                physical_device,
                INITIAL_STAGING_BUFFER_BYTES,
                vk::BufferUsageFlags::TRANSFER_SRC,
                host_memory,
            )?;
        }
        Ok(())
    })();
    match result {
        Ok(()) => Ok((command_pool, frames)),
        Err(error) => {
            destroy_frame_resources(device, descriptor_pool, command_pool, frames);
            Err(error)
        }
    }
}

pub(super) fn destroy_frame_resources(
    device: &Device,
    descriptor_pool: vk::DescriptorPool,
    command_pool: vk::CommandPool,
    frames: Vec<FrameState>,
) {
    unsafe {
        if command_pool != vk::CommandPool::null() {
            device.destroy_command_pool(command_pool, None);
        }
        for frame in frames {
            for retired in frame.retired_atlas_textures {
                destroy_atlas_texture(device, descriptor_pool, retired);
            }
            destroy_buffer(device, frame.instance_buffer);
            destroy_buffer(device, frame.staging_buffer);
            if frame.acquire_fence != vk::Fence::null() {
                device.destroy_fence(frame.acquire_fence, None);
            }
            if frame.in_flight_fence != vk::Fence::null() {
                device.destroy_fence(frame.in_flight_fence, None);
            }
        }
    }
}

pub(super) fn ensure_host_buffer_capacity(
    device: &Device,
    instance: &Instance,
    physical_device: vk::PhysicalDevice,
    buffer: &mut AllocatedBuffer,
    required_size: vk::DeviceSize,
    usage: vk::BufferUsageFlags,
) -> Result<(), VulkanInitError> {
    if buffer.size >= required_size {
        return Ok(());
    }
    let replacement = create_buffer_with_handles(
        device,
        instance,
        physical_device,
        required_size.next_power_of_two(),
        usage,
        vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT,
    )?;
    destroy_buffer(device, std::mem::replace(buffer, replacement));
    Ok(())
}

pub(super) fn destroy_buffer(device: &Device, buffer: AllocatedBuffer) {
    unsafe {
        if !buffer.mapped_ptr.is_null() && buffer.memory != vk::DeviceMemory::null() {
            device.unmap_memory(buffer.memory);
        }
        if buffer.buffer != vk::Buffer::null() {
            device.destroy_buffer(buffer.buffer, None);
        }
        if buffer.memory != vk::DeviceMemory::null() {
            device.free_memory(buffer.memory, None);
        }
    }
}

pub(super) fn create_buffer_with_handles(
    device: &Device,
    instance: &Instance,
    physical_device: vk::PhysicalDevice,
    size: vk::DeviceSize,
    usage: vk::BufferUsageFlags,
    memory_properties: vk::MemoryPropertyFlags,
) -> Result<AllocatedBuffer, VulkanInitError> {
    let size = size.max(1);
    let buffer_info = vk::BufferCreateInfo::default()
        .size(size)
        .usage(usage)
        .sharing_mode(vk::SharingMode::EXCLUSIVE);
    let buffer =
        unsafe { device.create_buffer(&buffer_info, None) }.map_err(VulkanInitError::Buffer)?;
    let requirements = unsafe { device.get_buffer_memory_requirements(buffer) };
    let result = (|| {
        let memory_type_index = find_memory_type_index(
            instance,
            physical_device,
            requirements.memory_type_bits,
            memory_properties,
        )
        .ok_or_else(|| VulkanInitError::Render("no matching Vulkan memory type".to_string()))?;
        let allocate_info = vk::MemoryAllocateInfo::default()
            .allocation_size(requirements.size)
            .memory_type_index(memory_type_index);
        let memory = unsafe { device.allocate_memory(&allocate_info, None) }
            .map_err(VulkanInitError::Memory)?;
        if let Err(err) = unsafe { device.bind_buffer_memory(buffer, memory, 0) } {
            unsafe { device.free_memory(memory, None) };
            return Err(VulkanInitError::Memory(err));
        }
        let mapped_ptr = if memory_properties.contains(vk::MemoryPropertyFlags::HOST_VISIBLE) {
            match unsafe {
                device.map_memory(memory, 0, vk::WHOLE_SIZE, vk::MemoryMapFlags::empty())
            } {
                Ok(mapped) => mapped.cast::<u8>(),
                Err(err) => {
                    unsafe { device.free_memory(memory, None) };
                    return Err(VulkanInitError::Memory(err));
                }
            }
        } else {
            ptr::null_mut()
        };
        Ok(AllocatedBuffer {
            buffer,
            memory,
            size,
            mapped_ptr,
        })
    })();
    if result.is_err() {
        unsafe { device.destroy_buffer(buffer, None) };
    }
    result
}

pub(super) fn find_memory_type_index(
    instance: &Instance,
    physical_device: vk::PhysicalDevice,
    type_bits: u32,
    properties: vk::MemoryPropertyFlags,
) -> Option<u32> {
    let memory_properties =
        unsafe { instance.get_physical_device_memory_properties(physical_device) };
    for index in 0..memory_properties.memory_type_count {
        let supports_type = (type_bits & (1 << index)) != 0;
        let flags = memory_properties.memory_types[index as usize].property_flags;
        if supports_type && flags.contains(properties) {
            return Some(index);
        }
    }
    None
}

fn create_descriptor_set_layout(
    device: &Device,
) -> Result<vk::DescriptorSetLayout, VulkanInitError> {
    let bindings = [
        vk::DescriptorSetLayoutBinding::default()
            .binding(0)
            .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
            .descriptor_count(1)
            .stage_flags(vk::ShaderStageFlags::FRAGMENT),
        vk::DescriptorSetLayoutBinding::default()
            .binding(1)
            .descriptor_type(vk::DescriptorType::SAMPLER)
            .descriptor_count(1)
            .stage_flags(vk::ShaderStageFlags::FRAGMENT),
    ];
    let create_info = vk::DescriptorSetLayoutCreateInfo::default().bindings(&bindings);
    unsafe { device.create_descriptor_set_layout(&create_info, None) }
        .map_err(VulkanInitError::DescriptorSetLayout)
}

fn create_descriptor_pool(device: &Device) -> Result<vk::DescriptorPool, VulkanInitError> {
    let pool_sizes = [
        vk::DescriptorPoolSize::default()
            .ty(vk::DescriptorType::SAMPLED_IMAGE)
            .descriptor_count(MAX_ATLAS_DESCRIPTOR_SETS),
        vk::DescriptorPoolSize::default()
            .ty(vk::DescriptorType::SAMPLER)
            .descriptor_count(MAX_ATLAS_DESCRIPTOR_SETS),
    ];
    let create_info = vk::DescriptorPoolCreateInfo::default()
        .flags(vk::DescriptorPoolCreateFlags::FREE_DESCRIPTOR_SET)
        .pool_sizes(&pool_sizes)
        .max_sets(MAX_ATLAS_DESCRIPTOR_SETS);
    unsafe { device.create_descriptor_pool(&create_info, None) }
        .map_err(VulkanInitError::DescriptorPool)
}

fn create_sampler(device: &Device) -> Result<vk::Sampler, VulkanInitError> {
    let create_info = vk::SamplerCreateInfo::default()
        .mag_filter(vk::Filter::LINEAR)
        .min_filter(vk::Filter::LINEAR)
        .mipmap_mode(vk::SamplerMipmapMode::LINEAR)
        .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
        .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
        .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE)
        .max_lod(0.0);
    unsafe { device.create_sampler(&create_info, None) }.map_err(VulkanInitError::Sampler)
}

fn create_pipeline_layout(
    device: &Device,
    descriptor_set_layout: vk::DescriptorSetLayout,
) -> Result<vk::PipelineLayout, VulkanInitError> {
    let set_layouts = [descriptor_set_layout];
    let push_constant_ranges = [vk::PushConstantRange::default()
        .stage_flags(vk::ShaderStageFlags::VERTEX | vk::ShaderStageFlags::FRAGMENT)
        .offset(0)
        .size(size_of::<DrawPushConstants>() as u32)];
    let create_info = vk::PipelineLayoutCreateInfo::default()
        .set_layouts(&set_layouts)
        .push_constant_ranges(&push_constant_ranges);
    unsafe { device.create_pipeline_layout(&create_info, None) }
        .map_err(VulkanInitError::PipelineLayout)
}

fn create_pipeline(
    device: &Device,
    render_pass: vk::RenderPass,
    pipeline_layout: vk::PipelineLayout,
) -> Result<vk::Pipeline, VulkanInitError> {
    let vertex_shader = create_shader_module(
        device,
        include_bytes!(concat!(env!("OUT_DIR"), "/glyph.vert.spv")),
    )?;
    let fragment_shader = match create_shader_module(
        device,
        include_bytes!(concat!(env!("OUT_DIR"), "/glyph.frag.spv")),
    ) {
        Ok(shader) => shader,
        Err(error) => {
            unsafe { device.destroy_shader_module(vertex_shader, None) };
            return Err(error);
        }
    };
    let entry_name = CString::new("main").expect("static shader entry name");
    let shader_stages = [
        vk::PipelineShaderStageCreateInfo::default()
            .module(vertex_shader)
            .name(&entry_name)
            .stage(vk::ShaderStageFlags::VERTEX),
        vk::PipelineShaderStageCreateInfo::default()
            .module(fragment_shader)
            .name(&entry_name)
            .stage(vk::ShaderStageFlags::FRAGMENT),
    ];
    let vertex_bindings = [vk::VertexInputBindingDescription::default()
        .binding(0)
        .stride(size_of::<GlyphInstance>() as u32)
        .input_rate(vk::VertexInputRate::INSTANCE)];
    let vertex_attributes = [
        vk::VertexInputAttributeDescription::default()
            .location(0)
            .binding(0)
            .format(vk::Format::R32G32_SFLOAT)
            .offset(offset_of!(GlyphInstance, pos_min) as u32),
        vk::VertexInputAttributeDescription::default()
            .location(1)
            .binding(0)
            .format(vk::Format::R32G32_SFLOAT)
            .offset(offset_of!(GlyphInstance, pos_max) as u32),
        vk::VertexInputAttributeDescription::default()
            .location(2)
            .binding(0)
            .format(vk::Format::R32G32_SFLOAT)
            .offset(offset_of!(GlyphInstance, uv_min) as u32),
        vk::VertexInputAttributeDescription::default()
            .location(3)
            .binding(0)
            .format(vk::Format::R32G32_SFLOAT)
            .offset(offset_of!(GlyphInstance, uv_max) as u32),
        vk::VertexInputAttributeDescription::default()
            .location(4)
            .binding(0)
            .format(vk::Format::R8G8B8A8_UNORM)
            .offset(offset_of!(GlyphInstance, color_rgba8) as u32),
        vk::VertexInputAttributeDescription::default()
            .location(5)
            .binding(0)
            .format(vk::Format::R32_UINT)
            .offset(offset_of!(GlyphInstance, atlas_layer) as u32),
    ];
    let vertex_input = vk::PipelineVertexInputStateCreateInfo::default()
        .vertex_binding_descriptions(&vertex_bindings)
        .vertex_attribute_descriptions(&vertex_attributes);
    let input_assembly = vk::PipelineInputAssemblyStateCreateInfo::default()
        .topology(vk::PrimitiveTopology::TRIANGLE_STRIP);
    let viewport_state = vk::PipelineViewportStateCreateInfo::default()
        .viewport_count(1)
        .scissor_count(1);
    let rasterization = vk::PipelineRasterizationStateCreateInfo::default()
        .polygon_mode(vk::PolygonMode::FILL)
        .cull_mode(vk::CullModeFlags::NONE)
        .front_face(vk::FrontFace::COUNTER_CLOCKWISE)
        .line_width(1.0);
    let multisample = vk::PipelineMultisampleStateCreateInfo::default()
        .rasterization_samples(vk::SampleCountFlags::TYPE_1);
    let color_blend_attachments = [vk::PipelineColorBlendAttachmentState::default()
        .blend_enable(true)
        .src_color_blend_factor(vk::BlendFactor::ONE)
        .dst_color_blend_factor(vk::BlendFactor::ONE_MINUS_SRC_ALPHA)
        .color_blend_op(vk::BlendOp::ADD)
        .src_alpha_blend_factor(vk::BlendFactor::ONE)
        .dst_alpha_blend_factor(vk::BlendFactor::ONE_MINUS_SRC_ALPHA)
        .alpha_blend_op(vk::BlendOp::ADD)
        .color_write_mask(
            vk::ColorComponentFlags::R
                | vk::ColorComponentFlags::G
                | vk::ColorComponentFlags::B
                | vk::ColorComponentFlags::A,
        )];
    let color_blend =
        vk::PipelineColorBlendStateCreateInfo::default().attachments(&color_blend_attachments);
    let dynamic_states = [vk::DynamicState::VIEWPORT, vk::DynamicState::SCISSOR];
    let dynamic_state =
        vk::PipelineDynamicStateCreateInfo::default().dynamic_states(&dynamic_states);
    let graphics_pipeline_info = [vk::GraphicsPipelineCreateInfo::default()
        .stages(&shader_stages)
        .vertex_input_state(&vertex_input)
        .input_assembly_state(&input_assembly)
        .viewport_state(&viewport_state)
        .rasterization_state(&rasterization)
        .multisample_state(&multisample)
        .color_blend_state(&color_blend)
        .dynamic_state(&dynamic_state)
        .layout(pipeline_layout)
        .render_pass(render_pass)
        .subpass(0)];
    let pipeline = unsafe {
        device.create_graphics_pipelines(vk::PipelineCache::null(), &graphics_pipeline_info, None)
    };
    unsafe {
        device.destroy_shader_module(vertex_shader, None);
        device.destroy_shader_module(fragment_shader, None);
    }
    match pipeline {
        Ok(pipelines) => Ok(pipelines[0]),
        Err((pipelines, error)) => {
            for pipeline in pipelines {
                unsafe { device.destroy_pipeline(pipeline, None) };
            }
            Err(VulkanInitError::Pipeline(error))
        }
    }
}

fn create_shader_module(
    device: &Device,
    bytes: &[u8],
) -> Result<vk::ShaderModule, VulkanInitError> {
    let mut cursor = Cursor::new(bytes);
    let words = util::read_spv(&mut cursor).map_err(VulkanInitError::Shader)?;
    let create_info = vk::ShaderModuleCreateInfo::default().code(&words);
    unsafe { device.create_shader_module(&create_info, None) }.map_err(VulkanInitError::Device)
}

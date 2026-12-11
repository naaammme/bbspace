use ash::{khr, vk, Device, Entry, Instance};
use std::ptr;

pub(super) const MAX_ATLAS_DESCRIPTOR_SETS: u32 = 128;
pub(super) const ATLAS_FORMAT_COUNT: usize = 2;

pub(super) struct VulkanSwapchainState {
    pub loader: khr::swapchain::Device,
    pub handle: vk::SwapchainKHR,
    pub extent: vk::Extent2D,
    pub logical_extent: vk::Extent2D,
    pub pre_transform: vk::SurfaceTransformFlagsKHR,
    pub pre_rotation: u32,
    pub images: Vec<vk::Image>,
    pub image_views: Vec<vk::ImageView>,
    pub framebuffers: Vec<vk::Framebuffer>,
    /// 最近一次渲染该 swapchain image 的 frame fence（确保不会覆写仍在 GPU 上渲染的图像）。
    pub image_in_flight_fences: Vec<vk::Fence>,
    /// 每个 swapchain image 独占一个 present semaphore，用于 submit 到 present 同步。
    pub present_semaphores: Vec<vk::Semaphore>,
    pub refresh_duration_ns: Option<u64>,
    pub next_present_id: u32,
}

pub(super) struct VulkanPipelineState {
    pub format: vk::Format,
    pub render_pass: vk::RenderPass,
    pub pipeline: vk::Pipeline,
}

#[derive(Clone, Copy)]
pub(super) struct AllocatedBuffer {
    pub buffer: vk::Buffer,
    pub memory: vk::DeviceMemory,
    pub size: vk::DeviceSize,
    pub mapped_ptr: *mut u8,
}

impl Default for AllocatedBuffer {
    fn default() -> Self {
        Self {
            buffer: vk::Buffer::null(),
            memory: vk::DeviceMemory::null(),
            size: 0,
            mapped_ptr: ptr::null_mut(),
        }
    }
}

#[derive(Clone, Copy)]
pub(super) struct AllocatedImage {
    pub image: vk::Image,
    pub memory: vk::DeviceMemory,
    pub view: vk::ImageView,
}

#[derive(Clone, Copy)]
pub(super) struct AtlasArrayTexture {
    pub image: AllocatedImage,
    pub descriptor_set: vk::DescriptorSet,
    pub width_px: u32,
    pub height_px: u32,
    pub layer_count: u32,
    pub layout: vk::ImageLayout,
}

#[derive(Default)]
pub(super) struct FrameState {
    pub command_buffer: vk::CommandBuffer,
    pub acquire_semaphore: vk::Semaphore,
    pub in_flight_fence: vk::Fence,
    pub instance_buffer: AllocatedBuffer,
    pub staging_buffer: AllocatedBuffer,
    pub retired_atlas_textures: Vec<AtlasArrayTexture>,
}

pub(super) struct VulkanDeviceContext {
    pub _entry: Entry,
    pub instance: Instance,
    pub surface_loader: khr::surface::Instance,
    pub android_surface_loader: khr::android_surface::Instance,
    pub physical_device: vk::PhysicalDevice,
    pub device: Device,
    pub graphics_queue_family_index: u32,
    pub graphics_queue: vk::Queue,
    pub optimal_buffer_copy_offset_alignment: vk::DeviceSize,
    pub display_timing_loader: Option<ash::google::display_timing::Device>,
    pub descriptor_set_layout: vk::DescriptorSetLayout,
    pub descriptor_pool: vk::DescriptorPool,
    pub sampler: vk::Sampler,
    pub pipeline_layout: vk::PipelineLayout,
    pub command_pool: vk::CommandPool,
    pub frames: Vec<FrameState>,
    pub current_frame: usize,
    pub atlas_arrays: [Option<AtlasArrayTexture>; ATLAS_FORMAT_COUNT],
    pub upload_copy_regions: Vec<vk::BufferImageCopy>,
}

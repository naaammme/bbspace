use ash::vk;

#[derive(Debug)]
pub enum VulkanInitError {
    Loader(String),
    Instance(vk::Result),
    Surface(vk::Result),
    NoGraphicsQueue,
    Device(vk::Result),
    Swapchain(vk::Result),
    ImageView(vk::Result),
    CommandPool(vk::Result),
    Buffer(vk::Result),
    Memory(vk::Result),
    RenderPass(vk::Result),
    Framebuffer(vk::Result),
    DescriptorSetLayout(vk::Result),
    DescriptorPool(vk::Result),
    DescriptorSet(vk::Result),
    Sampler(vk::Result),
    PipelineLayout(vk::Result),
    Pipeline(vk::Result),
    Shader(std::io::Error),
    Fence(vk::Result),
    Semaphore(vk::Result),
    CommandBuffer(vk::Result),
    Acquire(vk::Result),
    Submit(vk::Result),
    Present(vk::Result),
    Render(String),
    InvalidState(&'static str),
}

impl core::fmt::Display for VulkanInitError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            Self::Loader(err) => write!(f, "failed to load Vulkan loader: {err}"),
            Self::Instance(err) => write!(f, "failed to create Vulkan instance: {err:?}"),
            Self::Surface(err) => write!(f, "failed to create Android Vulkan surface: {err:?}"),
            Self::NoGraphicsQueue => write!(f, "no graphics+present queue family available"),
            Self::Device(err) => write!(f, "failed to create Vulkan device: {err:?}"),
            Self::Swapchain(err) => write!(f, "failed to create Vulkan swapchain: {err:?}"),
            Self::ImageView(err) => write!(f, "failed to create Vulkan image view: {err:?}"),
            Self::CommandPool(err) => write!(f, "failed to create Vulkan command pool: {err:?}"),
            Self::Buffer(err) => write!(f, "failed to create Vulkan buffer: {err:?}"),
            Self::Memory(err) => write!(f, "failed to allocate Vulkan memory: {err:?}"),
            Self::RenderPass(err) => write!(f, "failed to create Vulkan render pass: {err:?}"),
            Self::Framebuffer(err) => write!(f, "failed to create Vulkan framebuffer: {err:?}"),
            Self::DescriptorSetLayout(err) => {
                write!(f, "failed to create descriptor set layout: {err:?}")
            }
            Self::DescriptorPool(err) => write!(f, "failed to create descriptor pool: {err:?}"),
            Self::DescriptorSet(err) => write!(f, "failed to allocate descriptor set: {err:?}"),
            Self::Sampler(err) => write!(f, "failed to create sampler: {err:?}"),
            Self::PipelineLayout(err) => {
                write!(f, "failed to create Vulkan pipeline layout: {err:?}")
            }
            Self::Pipeline(err) => write!(f, "failed to create Vulkan graphics pipeline: {err:?}"),
            Self::Shader(err) => write!(f, "failed to read shader bytes: {err}"),
            Self::Fence(err) => write!(f, "failed to create fence: {err:?}"),
            Self::Semaphore(err) => write!(f, "failed to create semaphore: {err:?}"),
            Self::CommandBuffer(err) => write!(f, "failed to allocate command buffer: {err:?}"),
            Self::Acquire(err) => write!(f, "failed to acquire swapchain image: {err:?}"),
            Self::Submit(err) => write!(f, "failed to submit Vulkan work: {err:?}"),
            Self::Present(err) => write!(f, "failed to present swapchain image: {err:?}"),
            Self::Render(err) => write!(f, "failed to render Vulkan frame: {err}"),
            Self::InvalidState(err) => f.write_str(err),
        }
    }
}

impl std::error::Error for VulkanInitError {}

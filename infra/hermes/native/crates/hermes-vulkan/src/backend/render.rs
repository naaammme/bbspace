use super::{
    draw::{self, DrawTarget},
    error::VulkanInitError,
    resources, swapchain,
    types::VulkanRenderOutcome,
    upload, VulkanBackend,
};
use ash::vk;
use hermes_core::RenderPacket;
use std::mem::size_of_val;

const FRAME_WAIT_NS: u64 = 50_000_000;
const IMAGE_FENCE_WAIT_NS: u64 = 200_000_000;

impl VulkanBackend {
    pub fn render_frame_with_present_time(
        &mut self,
        packet: &RenderPacket,
        content_changed: bool,
        desired_present_time_ns: u64,
    ) -> Result<VulkanRenderOutcome, VulkanInitError> {
        let result = self.try_render_frame(packet, content_changed, desired_present_time_ns);
        if let Err(error) = &result {
            self.recover_from_error(error);
        }
        result
    }

    fn try_render_frame(
        &mut self,
        packet: &RenderPacket,
        content_changed: bool,
        desired_present_time_ns: u64,
    ) -> Result<VulkanRenderOutcome, VulkanInitError> {
        if self.device_ctx.is_none() || self.surface == vk::SurfaceKHR::null() {
            self.ensure_runtime()?;
        }
        if self.swapchain.is_none() && self.bound_surface.is_some() {
            let width = self
                .desired_extent
                .map_or(packet.viewport_width_px.max(1.0) as u32, |e| e.width);
            let height = self
                .desired_extent
                .map_or(packet.viewport_height_px.max(1.0) as u32, |e| e.height);
            self.ensure_swapchain(width, height)?;
        }
        let is_empty = packet.instances.is_empty();
        if self.swapchain.is_some()
            && self.has_presented_since_rebuild
            && packet.atlas_pages.is_empty()
            && ((is_empty && !self.surface_has_content)
                || (!is_empty && self.surface_has_content && !content_changed))
        {
            return Ok(VulkanRenderOutcome::SkippedIdle);
        }

        self.submit_frame(packet, desired_present_time_ns)
    }

    /// 按错误级别分级恢复：
    /// - `ERROR_SURFACE_LOST_KHR`：仅重建 surface + swapchain，保留 VkDevice 与 GPU 图集。
    /// - 临时 acquire 超时 / swapchain 异常：仅销毁 swapchain 等待下次重建，保留 VkDevice 与图集。
    /// - `ERROR_DEVICE_LOST` / OOM / 初始化错误：重建整套设备上下文并标记重置图集缓存。
    fn recover_from_error(&mut self, error: &VulkanInitError) {
        match error {
            VulkanInitError::Acquire(vk::Result::ERROR_SURFACE_LOST_KHR)
            | VulkanInitError::Present(vk::Result::ERROR_SURFACE_LOST_KHR)
            | VulkanInitError::Surface(vk::Result::ERROR_SURFACE_LOST_KHR) => {
                self.reset_surface_only();
            }
            VulkanInitError::Acquire(vk::Result::TIMEOUT)
            | VulkanInitError::Swapchain(_)
            | VulkanInitError::ImageView(_)
            | VulkanInitError::Framebuffer(_)
                if self.device_ctx.is_some() =>
            {
                self.reset_swapchain_only();
            }
            _ => {
                self.reset_device_context();
            }
        }
    }

    fn reset_swapchain_only(&mut self) {
        if let Some(device_ctx) = self.device_ctx.as_mut() {
            unsafe {
                let _ = device_ctx.device.device_wait_idle();
            }
            if let Some(sw) = self.swapchain.take() {
                swapchain::destroy_swapchain_state(&device_ctx.device, sw);
            }
        }
        self.surface_has_content = false;
        self.has_presented_since_rebuild = false;
    }

    fn reset_surface_only(&mut self) {
        let surface = self.bound_surface;
        let extent = self.desired_extent;
        self.unbind_android_surface();
        self.bound_surface = surface;
        self.desired_extent = extent;
    }

    fn reset_device_context(&mut self) {
        let surface = self.bound_surface;
        let extent = self.desired_extent;
        self.unbind_android_surface();
        self.destroy_device_and_pipeline();
        self.bound_surface = surface;
        self.desired_extent = extent;
        self.atlas_reset_required = true;
    }

    fn submit_frame(
        &mut self,
        packet: &RenderPacket,
        desired_present_time_ns: u64,
    ) -> Result<VulkanRenderOutcome, VulkanInitError> {
        let device_ctx = self
            .device_ctx
            .as_mut()
            .ok_or(VulkanInitError::InvalidState(
                "Vulkan runtime is not initialized",
            ))?;
        let pipeline_state = self
            .pipeline_state
            .as_ref()
            .ok_or(VulkanInitError::InvalidState(
                "pipeline state is not initialized",
            ))?;
        let swapchain = self
            .swapchain
            .as_mut()
            .ok_or(VulkanInitError::InvalidState(
                "swapchain is not initialized",
            ))?;
        let frame_index = device_ctx.current_frame;
        let in_flight_fence = device_ctx.frames[frame_index].in_flight_fence;
        let acquire_semaphore = device_ctx.frames[frame_index].acquire_semaphore;

        match unsafe {
            device_ctx
                .device
                .wait_for_fences(&[in_flight_fence], true, FRAME_WAIT_NS)
        } {
            Ok(()) => {}
            Err(vk::Result::TIMEOUT) => return Ok(VulkanRenderOutcome::FrameDeferred),
            Err(error) => return Err(VulkanInitError::Submit(error)),
        }

        // 按 Khronos Swapchain Semaphore Reuse 规范：per-frame acquire_semaphore 在设备侧同步
        // swapchain 交还图像与上次 present wait 结束（满足 VUID-00067），不阻塞 CPU 流水线。
        let (image_index, acquire_suboptimal) = match unsafe {
            swapchain.loader.acquire_next_image(
                swapchain.handle,
                FRAME_WAIT_NS,
                acquire_semaphore,
                vk::Fence::null(),
            )
        } {
            Ok(result) => result,
            Err(vk::Result::TIMEOUT | vk::Result::NOT_READY) => {
                return Ok(VulkanRenderOutcome::FrameDeferred);
            }
            Err(vk::Result::ERROR_OUT_OF_DATE_KHR) => {
                self.rebuild_swapchain_for_current_extent()?;
                return Ok(VulkanRenderOutcome::SwapchainRebuilt);
            }
            Err(err) => return Err(VulkanInitError::Acquire(err)),
        };

        let idx = image_index as usize;
        let framebuffer = swapchain.framebuffers[idx];
        let present_semaphore = swapchain.present_semaphores[idx];
        let prev_image_fence = swapchain.image_in_flight_fences[idx];
        if prev_image_fence != vk::Fence::null() && prev_image_fence != in_flight_fence {
            unsafe {
                device_ctx
                    .device
                    .wait_for_fences(&[prev_image_fence], true, IMAGE_FENCE_WAIT_NS)
                    .map_err(VulkanInitError::Submit)?;
            }
        }

        let frame = &mut device_ctx.frames[frame_index];
        for retired in frame.retired_atlas_textures.drain(..) {
            resources::destroy_atlas_texture(
                &device_ctx.device,
                device_ctx.descriptor_pool,
                retired,
            );
        }
        let (pending_array_copies, mut pending_atlas_uploads) = upload::ensure_atlas_arrays(
            &device_ctx.device,
            &device_ctx.instance,
            device_ctx.physical_device,
            &mut device_ctx.atlas_arrays,
            &mut frame.retired_atlas_textures,
            device_ctx.descriptor_pool,
            device_ctx.descriptor_set_layout,
            &packet.atlas_pages,
        )?;
        let staging_size = upload::layout_staging_uploads(
            &mut pending_atlas_uploads,
            device_ctx.optimal_buffer_copy_offset_alignment,
        );
        resources::ensure_host_buffer_capacity(
            &device_ctx.device,
            &device_ctx.instance,
            device_ctx.physical_device,
            &mut frame.staging_buffer,
            staging_size,
            vk::BufferUsageFlags::TRANSFER_SRC,
        )?;
        upload::write_pending_atlas_uploads(
            &frame.staging_buffer,
            &pending_atlas_uploads,
            staging_size,
        )?;
        resources::ensure_host_buffer_capacity(
            &device_ctx.device,
            &device_ctx.instance,
            device_ctx.physical_device,
            &mut frame.instance_buffer,
            size_of_val(packet.instances.as_slice()) as vk::DeviceSize,
            vk::BufferUsageFlags::VERTEX_BUFFER,
        )?;
        upload::upload_instance_bytes(&frame.instance_buffer, &packet.instances)?;
        let command_buffer = frame.command_buffer;
        let instance_buffer = frame.instance_buffer.buffer;
        let staging_buffer = frame.staging_buffer;

        unsafe {
            device_ctx
                .device
                .reset_command_buffer(command_buffer, vk::CommandBufferResetFlags::empty())
                .map_err(VulkanInitError::CommandBuffer)?;
        }
        let target = DrawTarget {
            render_pass: pipeline_state.render_pass,
            pipeline_layout: device_ctx.pipeline_layout,
            pipeline: pipeline_state.pipeline,
            framebuffer,
            extent: swapchain.extent,
            logical_extent: swapchain.logical_extent,
            pre_rotation: swapchain.pre_rotation,
        };
        draw::record_draw_commands(
            &device_ctx.device,
            &target,
            command_buffer,
            instance_buffer,
            &staging_buffer,
            &mut device_ctx.atlas_arrays,
            &pending_array_copies,
            &pending_atlas_uploads,
            &mut device_ctx.upload_copy_regions,
            &packet.batches,
        )?;

        let wait_semaphores = [acquire_semaphore];
        let wait_stages = [vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT];
        let command_buffers = [command_buffer];
        let signal_semaphores = [present_semaphore];
        let submit_info = [vk::SubmitInfo::default()
            .wait_semaphores(&wait_semaphores)
            .wait_dst_stage_mask(&wait_stages)
            .command_buffers(&command_buffers)
            .signal_semaphores(&signal_semaphores)];
        unsafe {
            device_ctx
                .device
                .reset_fences(&[in_flight_fence])
                .map_err(VulkanInitError::Submit)?;
            device_ctx
                .device
                .queue_submit(device_ctx.graphics_queue, &submit_info, in_flight_fence)
                .map_err(VulkanInitError::Submit)?;
        }
        swapchain.image_in_flight_fences[idx] = in_flight_fence;

        let present_id = swapchain.next_present_id;
        swapchain.next_present_id = present_id.wrapping_add(1).max(1);
        let swapchains = [swapchain.handle];
        let image_indices = [image_index];
        let present_times = [vk::PresentTimeGOOGLE::default()
            .present_id(present_id)
            .desired_present_time(desired_present_time_ns)];
        let mut present_times_info = vk::PresentTimesInfoGOOGLE::default().times(&present_times);
        let mut present_info = vk::PresentInfoKHR::default()
            .wait_semaphores(&signal_semaphores)
            .swapchains(&swapchains)
            .image_indices(&image_indices);
        if desired_present_time_ns > 0 && device_ctx.display_timing_loader.is_some() {
            present_info = present_info.push_next(&mut present_times_info);
        }
        let present_suboptimal = match unsafe {
            swapchain
                .loader
                .queue_present(device_ctx.graphics_queue, &present_info)
        } {
            Ok(suboptimal) => suboptimal,
            Err(vk::Result::ERROR_OUT_OF_DATE_KHR) => {
                self.rebuild_swapchain_for_current_extent()?;
                return Ok(VulkanRenderOutcome::SwapchainRebuilt);
            }
            Err(err) => return Err(VulkanInitError::Present(err)),
        };

        device_ctx.current_frame = (frame_index + 1) % device_ctx.frames.len();
        if (acquire_suboptimal || present_suboptimal) && self.needs_transform_rebuild() {
            self.rebuild_swapchain_for_current_extent()?;
            return Ok(VulkanRenderOutcome::SwapchainRebuilt);
        }

        self.has_presented_since_rebuild = true;
        self.surface_has_content = !packet.instances.is_empty();
        Ok(VulkanRenderOutcome::PresentQueued)
    }

    fn needs_transform_rebuild(&self) -> bool {
        let (Some(device_ctx), Some(swapchain)) = (&self.device_ctx, &self.swapchain) else {
            return false;
        };
        unsafe {
            device_ctx
                .surface_loader
                .get_physical_device_surface_capabilities(device_ctx.physical_device, self.surface)
        }
        .is_ok_and(|caps| swapchain::select_pre_transform(&caps).0 != swapchain.pre_transform)
    }

    fn rebuild_swapchain_for_current_extent(&mut self) -> Result<(), VulkanInitError> {
        let extent = self
            .desired_extent
            .or(self.last_swapchain_extent)
            .or_else(|| {
                self.swapchain
                    .as_ref()
                    .map(|swapchain| swapchain.logical_extent)
            })
            .ok_or(VulkanInitError::InvalidState(
                "swapchain rebuild requested before initial swapchain creation",
            ))?;
        self.ensure_swapchain(extent.width, extent.height)?;
        Ok(())
    }
}

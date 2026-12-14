#[cfg(test)]
use crate::model::{DanmakuId, DanmakuKind};
use hermes_text::{AtlasPageSnapshot, AtlasPixelFormat};
#[cfg(test)]
use hermes_text::{TextCacheKey, TextStyle};
#[cfg(test)]
use std::sync::Arc;

#[cfg(test)]
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct EngineStats {
    pub queued: usize,
    pub active: usize,
    pub lane_conflicts: usize,
    pub dropped_due_to_capacity: usize,
    pub dropped_due_to_text: usize,
    pub filtered: usize,
    pub cached_text_entries: usize,
    pub prewarmed_text_bitmaps: usize,
    pub prewarm_hits: u64,
    pub evicted_atlas_pages: u64,
    pub advance_calls: u64,
    pub activation_budget_deferrals: u64,
    pub synchronous_rasterizations: u64,
}

#[cfg(test)]
#[derive(Debug, Clone, PartialEq)]
pub struct FrameDanmaku {
    pub id: DanmakuId,
    pub text: Arc<str>,
    pub kind: DanmakuKind,
    pub priority: u8,
    pub lane: usize,
    pub x_px: f32,
    pub y_px: f32,
    pub width_px: f32,
    pub height_px: f32,
    pub style: TextStyle,
    pub cache_key: TextCacheKey,
}

#[cfg(test)]
#[derive(Debug, Clone, PartialEq)]
pub struct FrameSnapshot {
    pub timestamp_ms: u64,
    pub viewport_width_px: f32,
    pub viewport_height_px: f32,
    pub active: Vec<FrameDanmaku>,
    pub stats: EngineStats,
}

/// 直接对应 Vulkan 顶点实例缓冲区布局（40 字节，无内部 padding），上传 GPU 时零二次拷贝。
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct GlyphInstance {
    pub pos_min: [f32; 2],
    pub pos_max: [f32; 2],
    pub uv_min: [f32; 2],
    pub uv_max: [f32; 2],
    pub color_rgba8: [u8; 4],
    pub atlas_layer: u32,
}

const _: () = assert!(std::mem::size_of::<GlyphInstance>() == 40);
const _: () = assert!(std::mem::align_of::<GlyphInstance>() == 4);

impl GlyphInstance {
    pub fn as_byte_slice(instances: &[Self]) -> &[u8] {
        // SAFETY: `GlyphInstance` is `#[repr(C)]`, 40 bytes with no uninitialized padding bytes.
        unsafe {
            std::slice::from_raw_parts(
                instances.as_ptr().cast::<u8>(),
                std::mem::size_of_val(instances),
            )
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RenderBatch {
    pub atlas_format: AtlasPixelFormat,
    pub start_instance: u32,
    pub instance_count: u32,
}

#[derive(Debug, Clone, PartialEq, Default)]
pub struct RenderPacket {
    #[cfg(test)]
    pub timestamp_ms: u64,
    pub viewport_width_px: f32,
    pub viewport_height_px: f32,
    pub atlas_pages: Vec<AtlasPageSnapshot>,
    pub instances: Vec<GlyphInstance>,
    pub batches: Vec<RenderBatch>,
    #[cfg(test)]
    pub stats: EngineStats,
}

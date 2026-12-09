//! Hermes 原生弹幕核心。
//!
//! 负责时间推进、轨道分配、整条弹幕预热缓存与单 Quad 实例帧生成。

mod config;
mod filter;
#[path = "engine/mod.rs"]
mod engine;
#[path = "frame/mod.rs"]
mod frame;
#[path = "model/mod.rs"]
mod model;

pub use config::{EngineConfig, TextWorkerConfig};
pub use engine::HermesEngine;
pub use filter::DanmakuFilters;
pub use frame::{EngineStats, GlyphInstance, RenderBatch, RenderPacket};
#[cfg(test)]
pub use frame::{FrameDanmaku, FrameSnapshot};
pub use hermes_text::{
    can_use_mask_stroke, AtlasPageSnapshot, AtlasPixelFormat, AtlasUploadRect, CachedText,
    FallbackRasterizer, RasterizedText, Rgba8, StrokeStyle, TextCacheKey, TextMeasurement,
    TextRasterizer, TextStyle,
};
pub use model::{Danmaku, DanmakuId, DanmakuKind, Timeline};

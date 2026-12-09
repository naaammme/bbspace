#[cfg(any(target_os = "android", test))]
use hermes_core::{
    Danmaku, DanmakuKind, Rgba8, StrokeStyle, TextMeasurement, TextStyle,
};
use hermes_core::{EngineConfig, HermesEngine, TextRasterizer};
use hermes_vulkan::{VulkanBackend, VulkanBackendConfig};
use std::sync::Arc;

#[cfg(any(target_os = "android", test))]
mod playback_clock;

#[cfg_attr(not(target_os = "android"), allow(dead_code))]
pub(crate) struct AndroidEngineHandle {
    pub(crate) engine: HermesEngine,
    pub(crate) vulkan: VulkanBackend,
    pub(crate) native_window: Option<*mut core::ffi::c_void>,
}

impl AndroidEngineHandle {
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub(crate) fn new_with_rasterizer(
        viewport_width_px: f32,
        viewport_height_px: f32,
        rasterizer: Arc<dyn TextRasterizer>,
    ) -> Self {
        let mut config = EngineConfig::new(viewport_width_px, viewport_height_px);
        config.max_candidates_per_advance = 32;
        config.max_synchronous_rasterizations_per_advance = 1;
        Self {
            engine: HermesEngine::new_with_rasterizer(config, rasterizer),
            vulkan: VulkanBackend::new(VulkanBackendConfig::default()),
            native_window: None,
        }
    }
}

#[cfg(any(target_os = "android", test))]
fn map_host_kind(value: i32) -> DanmakuKind {
    match value {
        4 => DanmakuKind::Bottom,
        5 => DanmakuKind::Top,
        6 => DanmakuKind::ScrollLr,
        _ => DanmakuKind::ScrollRl,
    }
}

#[cfg(any(target_os = "android", test))]
fn unpack_android_color(value: i32) -> Rgba8 {
    let value = value as u32;
    let alpha = ((value >> 24) & 0xFF) as u8;
    Rgba8::new(
        ((value >> 16) & 0xFF) as u8,
        ((value >> 8) & 0xFF) as u8,
        (value & 0xFF) as u8,
        if alpha == 0 { 255 } else { alpha },
    )
}

#[cfg(any(target_os = "android", test))]
pub(crate) fn build_host_danmaku(
    text: &str,
    start_time_ms: u64,
    duration_ms: u64,
    mode: i32,
    font_size_px: f32,
    color: i32,
    priority: i32,
) -> Option<Danmaku> {
    if text.trim().is_empty() {
        return None;
    }
    let clamped_size = font_size_px.max(1.0);
    let fill = unpack_android_color(color);
    let stroke_width = (clamped_size * 0.032).clamp(1.0, 2.5);
    let mut style = TextStyle::new(clamped_size);
    style.stroke = Some(StrokeStyle::new(stroke_width, Rgba8::BLACK));
    style.fill = fill;
    Some(
        Danmaku::new(
            text,
            start_time_ms,
            duration_ms.max(1),
            TextMeasurement::new(0.0, 0.0),
            style,
        )
        .with_kind(map_host_kind(mode))
        .with_priority(priority.clamp(0, u8::MAX as i32) as u8),
    )
}

#[cfg(target_os = "android")]
pub mod jni;
#[cfg(target_os = "android")]
mod rasterizer;
#[cfg(target_os = "android")]
mod render_thread;

#[cfg(test)]
mod tests {
    use super::build_host_danmaku;
    use hermes_core::{DanmakuKind, Rgba8};

    #[test]
    fn host_item_maps_bilibili_mode_and_android_color() {
        let danmaku =
            build_host_danmaku("top", 10, 0, 5, 32.0, 0x00FF8040, 300).expect("host danmaku");

        assert_eq!(danmaku.kind, DanmakuKind::Top);
        assert_eq!(danmaku.timeline.duration_ms, 1);
        assert_eq!(danmaku.style.fill, Rgba8::new(255, 128, 64, 255));
        assert!(danmaku.style.stroke.is_some());
        assert_eq!(danmaku.priority, u8::MAX);
    }

    #[test]
    fn host_item_rejects_blank_text() {
        assert!(build_host_danmaku("   ", 0, 4_000, 1, 25.0, 0x00FFFFFF, 0).is_none());
    }
}

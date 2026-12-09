use std::sync::Arc;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Rgba8 {
    pub r: u8,
    pub g: u8,
    pub b: u8,
    pub a: u8,
}

impl Rgba8 {
    pub const WHITE: Self = Self::new(255, 255, 255, 255);
    pub const BLACK: Self = Self::new(0, 0, 0, 255);

    pub const fn new(r: u8, g: u8, b: u8, a: u8) -> Self {
        Self { r, g, b, a }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct StrokeStyle {
    pub width_px: f32,
    pub color: Rgba8,
}

impl StrokeStyle {
    pub const fn new(width_px: f32, color: Rgba8) -> Self {
        Self { width_px, color }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct TextStyle {
    pub font_size_px: f32,
    pub fill: Rgba8,
    pub stroke: Option<StrokeStyle>,
}

impl TextStyle {
    pub fn new(font_size_px: f32) -> Self {
        Self {
            font_size_px,
            fill: Rgba8::WHITE,
            stroke: None,
        }
    }
}

impl Default for TextStyle {
    fn default() -> Self {
        Self::new(36.0)
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TextMeasurement {
    pub width_px: f32,
    pub height_px: f32,
}

impl TextMeasurement {
    pub const fn new(width_px: f32, height_px: f32) -> Self {
        Self {
            width_px,
            height_px,
        }
    }
}

/// 判断文本是否可能包含彩色 Emoji 或需要保留原色位图的符号。
/// 对普通中英文/假名/数字/标点返回 false，以便走 `MaskStrokeRg8` 遮罩共享缓存。
pub fn text_may_contain_color_glyph(text: &str) -> bool {
    text.chars().any(|ch| {
        let code = ch as u32;
        code >= 0x1_0000
            || matches!(
                code,
                0x00A9
                    | 0x00AE
                    | 0x200D
                    | 0x203C
                    | 0x2049
                    | 0x20E3
                    | 0x2122
                    | 0x2139
                    | 0x2194..=0x21AA
                    | 0x2300..=0x23FF
                    | 0x24C2
                    | 0x25AA..=0x25FE
                    | 0x2600..=0x27BF
                    | 0x2934..=0x2935
                    | 0x2B00..=0x2BFF
                    | 0x3030
                    | 0x303D
                    | 0x3297
                    | 0x3299
                    | 0xFE0F
            )
    })
}

/// 判断给定文本与样式是否可走 `MaskStrokeRg8` 遮罩共享缓存（白字黑描边，运行时着色）。
pub fn can_use_mask_stroke(text: &str, style: &TextStyle) -> bool {
    style
        .stroke
        .is_none_or(|stroke| stroke.width_px <= 0.0 || stroke.color == Rgba8::BLACK)
        && !text_may_contain_color_glyph(text)
}

/// 不包含总体透明度 fill.a；可走 `MaskStrokeRg8` 着色的普通文本同时忽略 fill_rgb，
/// 调节透明度或不同颜色的相同弹幕文本可直接复用同一份图集遮罩。
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct TextCacheKey {
    pub text: Arc<str>,
    pub font_size_bits: u32,
    pub fill_rgb: [u8; 3],
    pub stroke_width_bits: Option<u32>,
    pub stroke_rgba: Option<[u8; 4]>,
}

impl TextCacheKey {
    pub fn new(text: &str, style: &TextStyle) -> Self {
        Self::from_arc(Arc::from(text), style)
    }

    pub fn from_arc(text: Arc<str>, style: &TextStyle) -> Self {
        let fill_rgb = if can_use_mask_stroke(&text, style) {
            [255, 255, 255]
        } else {
            [style.fill.r, style.fill.g, style.fill.b]
        };
        Self {
            text,
            font_size_bits: style.font_size_px.to_bits(),
            fill_rgb,
            stroke_width_bits: style.stroke.map(|value| value.width_px.to_bits()),
            stroke_rgba: style
                .stroke
                .map(|value| [value.color.r, value.color.g, value.color.b, value.color.a]),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum AtlasPixelFormat {
    Rgba8Premul,
    MaskStrokeRg8,
}

impl AtlasPixelFormat {
    pub const fn bytes_per_pixel(self) -> u32 {
        match self {
            Self::MaskStrokeRg8 => 2,
            Self::Rgba8Premul => 4,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AtlasRegion {
    pub page_index: u16,
    pub layer: u32,
    pub format: AtlasPixelFormat,
    pub x: u16,
    pub y: u16,
    pub width: u16,
    pub height: u16,
}

#[derive(Debug, Clone, PartialEq)]
pub struct RasterizedText {
    pub key: TextCacheKey,
    pub measurement: TextMeasurement,
    pub format: AtlasPixelFormat,
    pub width_px: u16,
    pub height_px: u16,
    pub pixels: Arc<[u8]>,
}

impl RasterizedText {
    pub fn is_valid(&self) -> bool {
        self.width_px > 0
            && self.height_px > 0
            && self.measurement.width_px.is_finite()
            && self.measurement.height_px.is_finite()
            && self.measurement.width_px > 0.0
            && self.measurement.height_px > 0.0
            && usize::from(self.width_px)
                .checked_mul(usize::from(self.height_px))
                .and_then(|area| area.checked_mul(self.format.bytes_per_pixel() as usize))
                == Some(self.pixels.len())
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AtlasUploadRect {
    pub x_px: u32,
    pub y_px: u32,
    pub width_px: u32,
    pub height_px: u32,
    pub pixels: Arc<[u8]>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AtlasPageSnapshot {
    pub page_index: u16,
    pub layer: u32,
    pub width_px: u32,
    pub height_px: u32,
    pub format: AtlasPixelFormat,
    pub stride: u32,
    pub revision: u64,
    pub clear_layer: bool,
    pub uploads: Vec<AtlasUploadRect>,
}

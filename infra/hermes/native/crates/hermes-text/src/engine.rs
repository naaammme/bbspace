use crate::atlas::{AlphaAtlas, AtlasConfig};
use crate::types::{
    AtlasPageSnapshot, AtlasPixelFormat, AtlasRegion, RasterizedText, TextCacheKey,
    TextMeasurement, TextStyle,
};
use std::collections::{HashMap, VecDeque};
use std::sync::Arc;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TextEngineConfig {
    pub atlas: AtlasConfig,
    pub cache_capacity: usize,
}

impl Default for TextEngineConfig {
    fn default() -> Self {
        Self {
            atlas: AtlasConfig::default(),
            cache_capacity: 8_192,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct GlyphAtlasStats {
    pub cached_text_entries: usize,
    pub atlas_pages: usize,
    pub evicted_atlas_pages: u64,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CachedText {
    pub region: AtlasRegion,
    pub measurement: TextMeasurement,
}

pub trait TextRasterizer: Send + Sync {
    /// Returns the drawing cache entry for this key. The same implementation is used
    /// on the render thread and in background workers.
    fn rasterize(&self, text: &str, style: &TextStyle, key: TextCacheKey)
        -> Option<RasterizedText>;
}

/// 桌面冒烟测试和纯单元测试用的无字体依赖占位光栅化器。
#[derive(Debug, Default)]
pub struct FallbackRasterizer;

impl TextRasterizer for FallbackRasterizer {
    fn rasterize(
        &self,
        text: &str,
        style: &TextStyle,
        key: TextCacheKey,
    ) -> Option<RasterizedText> {
        let char_count = text.chars().count();
        if char_count == 0 {
            return None;
        }
        let width_px =
            ((char_count as f32 * style.font_size_px * 0.65).ceil() as u16).clamp(1, 2040);
        let height_px = (style.font_size_px.ceil() as u16).clamp(1, 256);
        let mut pixels = vec![0u8; usize::from(width_px) * usize::from(height_px) * 4];
        for chunk in pixels.chunks_exact_mut(4) {
            chunk[0] = style.fill.r;
            chunk[1] = style.fill.g;
            chunk[2] = style.fill.b;
            chunk[3] = 255;
        }
        Some(RasterizedText {
            key,
            measurement: TextMeasurement::new(f32::from(width_px), f32::from(height_px)),
            format: AtlasPixelFormat::Rgba8Premul,
            width_px,
            height_px,
            pixels: Arc::from(pixels.into_boxed_slice()),
        })
    }
}

#[derive(Clone, Copy)]
struct CacheEntry {
    value: CachedText,
    last_used: u64,
}

pub struct TextEngine {
    rasterizer: Arc<dyn TextRasterizer>,
    config: TextEngineConfig,
    cache: HashMap<TextCacheKey, CacheEntry>,
    lru_order: VecDeque<(TextCacheKey, u64)>,
    lru_tick: u64,
    atlas: AlphaAtlas,
    evicted_atlas_pages: u64,
}

impl TextEngine {
    pub fn new(config: TextEngineConfig, rasterizer: Arc<dyn TextRasterizer>) -> Self {
        Self {
            rasterizer,
            atlas: AlphaAtlas::new(config.atlas.clone()),
            config,
            cache: HashMap::new(),
            lru_order: VecDeque::new(),
            lru_tick: 0,
            evicted_atlas_pages: 0,
        }
    }

    pub fn rasterizer(&self) -> Arc<dyn TextRasterizer> {
        Arc::clone(&self.rasterizer)
    }

    pub fn stats(&self) -> GlyphAtlasStats {
        GlyphAtlasStats {
            cached_text_entries: self.cache.len(),
            atlas_pages: self.atlas.pages().len(),
            evicted_atlas_pages: self.evicted_atlas_pages,
        }
    }

    pub fn atlas_page_extent(&self) -> (u32, u32) {
        self.atlas.page_extent()
    }

    #[cfg(test)]
    pub fn atlas_page_generation(&self, page_index: u16) -> u64 {
        self.atlas.page_generation(page_index)
    }

    pub fn touch_atlas_page(&mut self, page_index: u16) {
        self.atlas.touch_page(page_index);
    }

    pub fn peek_dirty_atlas_pages(&self, out: &mut Vec<AtlasPageSnapshot>) {
        self.atlas.peek_dirty_pages(out);
    }

    pub fn commit_atlas_page_upload(&mut self, page_index: u16, revision: u64) {
        self.atlas.commit_page_upload(page_index, revision);
    }

    #[cfg(test)]
    pub fn snapshot_dirty_atlas_page(&mut self, page_index: u16) -> Option<AtlasPageSnapshot> {
        self.atlas.snapshot_dirty_page(page_index)
    }

    pub fn begin_frame(&mut self) {
        self.atlas.begin_frame();
    }

    pub fn end_frame(&mut self) {
        self.atlas.end_frame();
    }

    pub fn clear_cache(&mut self) {
        self.cache.clear();
        self.lru_order.clear();
        self.atlas.clear();
    }

    pub fn contains_key(&self, key: &TextCacheKey) -> bool {
        self.cache.contains_key(key)
    }

    pub fn get_cached(&mut self, key: &TextCacheKey) -> Option<CachedText> {
        let tick = self.next_tick();
        let entry = self.cache.get_mut(key)?;
        entry.last_used = tick;
        let hit = entry.value;
        self.record_lru(key.clone(), tick);
        self.atlas.touch_page(hit.region.page_index);
        Some(hit)
    }

    pub fn install_rasterized(&mut self, raster: RasterizedText) -> Option<CachedText> {
        if !raster.is_valid() {
            return None;
        }
        if let Some(hit) = self.get_cached(&raster.key) {
            return Some(hit);
        }
        let inserted = self.atlas.insert(
            raster.format,
            u32::from(raster.width_px),
            u32::from(raster.height_px),
            raster.pixels,
        )?;
        if let Some(evicted_page) = inserted.evicted_page {
            self.handle_evicted_page(evicted_page);
        }
        let cached = CachedText {
            region: inserted.region,
            measurement: raster.measurement,
        };
        if self.config.cache_capacity != 0 {
            self.insert_cached(raster.key, cached);
        }
        Some(cached)
    }

    #[cfg(test)]
    pub fn prepare_text(
        &mut self,
        text: &str,
        style: &TextStyle,
        key: &TextCacheKey,
    ) -> Option<CachedText> {
        if let Some(hit) = self.get_cached(key) {
            return Some(hit);
        }
        let raster = self.rasterize_only(text, style, key)?;
        self.install_rasterized(raster)
    }

    pub fn rasterize_only(
        &self,
        text: &str,
        style: &TextStyle,
        key: &TextCacheKey,
    ) -> Option<RasterizedText> {
        let raster = self.rasterizer.rasterize(text, style, key.clone())?;
        (raster.key == *key && raster.is_valid()).then_some(raster)
    }

    fn handle_evicted_page(&mut self, page_index: u16) {
        self.cache
            .retain(|_, entry| entry.value.region.page_index != page_index);
        self.evicted_atlas_pages = self.evicted_atlas_pages.saturating_add(1);
    }

    fn insert_cached(&mut self, key: TextCacheKey, value: CachedText) {
        let tick = self.next_tick();
        if let Some(entry) = self.cache.get_mut(&key) {
            entry.value = value;
            entry.last_used = tick;
            self.record_lru(key, tick);
            return;
        }
        while self.cache.len() >= self.config.cache_capacity {
            let Some((candidate, stamp)) = self.lru_order.pop_front() else {
                break;
            };
            if self
                .cache
                .get(&candidate)
                .is_some_and(|entry| entry.last_used == stamp)
            {
                self.cache.remove(&candidate);
            }
        }
        self.cache
            .insert(key.clone(), CacheEntry { value, last_used: tick });
        self.record_lru(key, tick);
    }

    fn record_lru(&mut self, key: TextCacheKey, tick: u64) {
        self.lru_order.push_back((key, tick));
        let limit = self.cache.len().saturating_mul(4).max(64);
        if self.lru_order.len() > limit {
            self.lru_order.retain(|(k, stamp)| {
                self.cache
                    .get(k)
                    .is_some_and(|entry| entry.last_used == *stamp)
            });
        }
    }

    fn next_tick(&mut self) -> u64 {
        self.lru_tick = self.lru_tick.saturating_add(1);
        self.lru_tick
    }
}

#[cfg(test)]
mod tests {
    use super::{FallbackRasterizer, TextEngine, TextEngineConfig};
    use crate::{AtlasPixelFormat, TextCacheKey, TextStyle};
    use std::sync::Arc;

    #[test]
    fn pages_referenced_by_current_frame_cannot_be_evicted() {
        let mut config = TextEngineConfig::default();
        config.atlas.width_px = 32;
        config.atlas.height_px = 40;
        config.atlas.max_pages = 1;
        let mut engine = TextEngine::new(config, Arc::new(FallbackRasterizer));
        let style = TextStyle::default();
        let a = TextCacheKey::new("a", &style);
        let b = TextCacheKey::new("b", &style);

        engine.begin_frame();
        assert!(engine.prepare_text("a", &style, &a).is_some());
        assert!(engine.prepare_text("b", &style, &b).is_none());
        assert!(engine.contains_key(&a));
        engine.end_frame();
        assert!(engine.prepare_text("b", &style, &b).is_some());
        assert!(!engine.contains_key(&a));
    }

    #[test]
    fn fallback_rasterizer_inserts_into_atlas() {
        let mut engine = TextEngine::new(TextEngineConfig::default(), Arc::new(FallbackRasterizer));
        let style = TextStyle::default();
        let key = TextCacheKey::new("Hermes", &style);
        let cached = engine
            .prepare_text("Hermes", &style, &key)
            .expect("cached text");
        let page = engine
            .snapshot_dirty_atlas_page(cached.region.page_index)
            .expect("atlas page");

        assert_eq!(cached.region.format, AtlasPixelFormat::Rgba8Premul);
        assert!(cached.region.width > 0);
        assert!(cached.region.height > 0);
        assert!(page.revision > 0);
        assert_eq!(page.uploads.len(), 1);
        assert!(!page.uploads[0].pixels.is_empty());
        assert!(engine
            .snapshot_dirty_atlas_page(cached.region.page_index)
            .is_none());
    }

    #[test]
    fn zero_cache_capacity_keeps_text_entries_disabled() {
        let mut config = TextEngineConfig::default();
        config.cache_capacity = 0;
        let mut engine = TextEngine::new(config, Arc::new(FallbackRasterizer));
        let style = TextStyle::default();
        let key = TextCacheKey::new("uncached", &style);

        assert!(engine.prepare_text("uncached", &style, &key).is_some());
        assert_eq!(engine.stats().cached_text_entries, 0);
        assert!(engine.get_cached(&key).is_none());
        assert!(engine.prepare_text("uncached", &style, &key).is_some());
        assert_eq!(engine.stats().cached_text_entries, 0);
    }

    #[test]
    fn atlas_full_page_evicts_least_recently_used_page() {
        let mut config = TextEngineConfig::default();
        config.atlas.width_px = 128;
        config.atlas.height_px = 64;
        config.atlas.padding_px = 1;
        config.atlas.max_pages = 2;
        let mut engine = TextEngine::new(config, Arc::new(FallbackRasterizer));
        let style = TextStyle::new(28.0);

        let first_key = TextCacheKey::new("D0", &style);
        let first = engine.prepare_text("D0", &style, &first_key).unwrap();
        let page = first.region.page_index;
        let generation = engine.atlas_page_generation(page);
        for idx in 1..16 {
            let text = format!("D{idx}");
            let key = TextCacheKey::new(&text, &style);
            engine.prepare_text(&text, &style, &key).expect("cached");
        }

        let stats = engine.stats();
        assert_eq!(stats.atlas_pages, 2);
        assert!(stats.evicted_atlas_pages > 0);
        assert!(engine.atlas_page_generation(page) > generation);
        assert!(!engine.contains_key(&first_key));
    }

    #[test]
    fn mask_stroke_rg8_packs_two_bytes_per_pixel() {
        use crate::{RasterizedText, TextMeasurement, TextRasterizer};

        struct MaskRasterizer;
        impl TextRasterizer for MaskRasterizer {
            fn rasterize(
                &self,
                _text: &str,
                _style: &TextStyle,
                key: TextCacheKey,
            ) -> Option<RasterizedText> {
                Some(RasterizedText {
                    key,
                    measurement: TextMeasurement::new(4.0, 2.0),
                    format: AtlasPixelFormat::MaskStrokeRg8,
                    width_px: 4,
                    height_px: 2,
                    pixels: Arc::from(vec![200u8, 255u8].repeat(8).into_boxed_slice()),
                })
            }
        }

        let mut engine = TextEngine::new(TextEngineConfig::default(), Arc::new(MaskRasterizer));
        let style = TextStyle::default();
        let key = TextCacheKey::new("mask", &style);
        let cached = engine
            .prepare_text("mask", &style, &key)
            .expect("cached mask");
        let page = engine
            .snapshot_dirty_atlas_page(cached.region.page_index)
            .expect("dirty mask page");

        assert_eq!(cached.region.format, AtlasPixelFormat::MaskStrokeRg8);
        assert_eq!(page.stride, 2);
        assert_eq!(page.uploads.len(), 1);
        assert_eq!(page.uploads[0].pixels.len(), 4 * 2 * 2);
        assert!(engine
            .snapshot_dirty_atlas_page(cached.region.page_index)
            .is_none());
    }

    #[test]
    fn plain_text_shares_cache_key_across_fill_colors_while_emoji_preserves_color() {
        use crate::Rgba8;

        let mut white = TextStyle::new(32.0);
        white.fill = Rgba8::WHITE;
        let mut red = TextStyle::new(32.0);
        red.fill = Rgba8::new(255, 0, 0, 255);

        assert_eq!(
            TextCacheKey::new("哈哈哈233", &white),
            TextCacheKey::new("哈哈哈233", &red)
        );
        assert_ne!(
            TextCacheKey::new("🔥哈哈", &white),
            TextCacheKey::new("🔥哈哈", &red)
        );
    }

    #[test]
    fn lru_eviction_keeps_recently_hit_entries() {
        let mut config = TextEngineConfig::default();
        config.cache_capacity = 2;
        let mut engine = TextEngine::new(config, Arc::new(FallbackRasterizer));
        let style = TextStyle::new(24.0);
        let hot = TextCacheKey::new("哈哈哈", &style);
        let cold = TextCacheKey::new("路过", &style);
        let newer = TextCacheKey::new("新弹幕", &style);

        assert!(engine.prepare_text("哈哈哈", &style, &hot).is_some());
        assert!(engine.prepare_text("路过", &style, &cold).is_some());
        // 命中 hot 刷新其 LRU 位置，随后插入 newer 应淘汰 cold 而保留 hot。
        assert!(engine.get_cached(&hot).is_some());
        assert!(engine.prepare_text("新弹幕", &style, &newer).is_some());

        assert!(engine.contains_key(&hot));
        assert!(engine.contains_key(&newer));
        assert!(!engine.contains_key(&cold));
    }
}

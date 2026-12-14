use super::HermesEngine;
use crate::frame::{GlyphInstance, RenderBatch, RenderPacket};
use crate::model::DanmakuKind;
use hermes_text::{AtlasPageSnapshot, AtlasPixelFormat};

const BATCH_FORMATS: [AtlasPixelFormat; 2] = [
    AtlasPixelFormat::Rgba8Premul,
    AtlasPixelFormat::MaskStrokeRg8,
];

impl HermesEngine {
    #[cfg(test)]
    pub fn render_packet(&mut self) -> RenderPacket {
        let mut packet = RenderPacket::default();
        self.render_packet_into(&mut packet);
        self.commit_presented(&packet.atlas_pages);
        packet
    }

    pub fn render_packet_into(&mut self, packet: &mut RenderPacket) {
        for bucket in &mut self.instance_buckets {
            bucket.clear();
        }
        let (atlas_width_px, atlas_height_px) = self.text_engine.atlas_page_extent();
        let inv_width = 1.0 / atlas_width_px as f32;
        let inv_height = 1.0 / atlas_height_px as f32;

        for item in &self.active {
            let region = item.cached_text.region;
            let raw_x = item.left_px_at_us(self.now_us, self.config.viewport_width_px);
            let x = match item.danmaku.kind {
                DanmakuKind::Top | DanmakuKind::Bottom => raw_x.round(),
                DanmakuKind::ScrollRl | DanmakuKind::ScrollLr => raw_x,
            };
            let width = f32::from(region.width);
            let height = f32::from(region.height);
            let y = (self.config.lane_y(item.lane)
                + ((self.config.track_height_px - height) * 0.5).max(0.0))
            .round();
            let u = f32::from(region.x);
            let v = f32::from(region.y);
            let fill = item.danmaku.style.fill;
            let (format_index, [r, g, b]) = match region.format {
                AtlasPixelFormat::Rgba8Premul => (0, [255, 255, 255]),
                AtlasPixelFormat::MaskStrokeRg8 => (1, [fill.r, fill.g, fill.b]),
            };
            let alpha = (f32::from(fill.a) * self.config.opacity)
                .round()
                .clamp(0.0, 255.0) as u8;
            self.instance_buckets[format_index].push(GlyphInstance {
                pos_min: [x, y],
                pos_max: [x + width, y + height],
                uv_min: [u * inv_width, v * inv_height],
                uv_max: [(u + width) * inv_width, (v + height) * inv_height],
                color_rgba8: [r, g, b, alpha],
                atlas_layer: region.layer,
            });
        }
        packet.instances.clear();
        packet.instances.reserve(self.active.len());
        packet.batches.clear();
        for (format_index, bucket) in self.instance_buckets.iter_mut().enumerate() {
            if bucket.is_empty() {
                continue;
            }
            packet.batches.push(RenderBatch {
                atlas_format: BATCH_FORMATS[format_index],
                start_instance: packet.instances.len() as u32,
                instance_count: bucket.len() as u32,
            });
            packet.instances.append(bucket);
        }
        self.text_engine
            .peek_dirty_atlas_pages(&mut packet.atlas_pages);

        packet.viewport_width_px = self.config.viewport_width_px;
        packet.viewport_height_px = self.config.viewport_height_px;
        #[cfg(test)]
        {
            packet.timestamp_ms = self.now_ms;
            packet.stats = self.stats();
        }
    }

    /// 后端确认画面已为空，无需提交，也不确认任何图集上传。
    pub fn acknowledge_empty_frame(&mut self) {
        if self.active.is_empty() {
            self.topology_dirty = false;
        }
    }

    /// 两阶段提交第 2 步：仅在 GPU 实际呈现成功后清除拓扑脏标记与已上传的图集脏队列。
    pub fn commit_presented(&mut self, pages: &[AtlasPageSnapshot]) {
        self.topology_dirty = false;
        for page in pages {
            self.text_engine
                .commit_atlas_page_upload(page.page_index, page.revision);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Danmaku, EngineConfig};
    use hermes_text::{RasterizedText, TextCacheKey, TextMeasurement, TextRasterizer, TextStyle};
    use std::sync::Arc;

    struct MixedRasterizer;

    impl TextRasterizer for MixedRasterizer {
        fn rasterize(
            &self,
            text: &str,
            _: &TextStyle,
            key: TextCacheKey,
        ) -> Option<RasterizedText> {
            let format = match text {
                "mask-a" | "mask-b" => AtlasPixelFormat::MaskStrokeRg8,
                _ => AtlasPixelFormat::Rgba8Premul,
            };
            Some(RasterizedText {
                key,
                measurement: TextMeasurement::new(20.0, 10.0),
                format,
                width_px: 20,
                height_px: 10,
                pixels: vec![255; 200 * format.bytes_per_pixel() as usize].into(),
            })
        }
    }

    #[test]
    fn batches_group_by_format_and_commit_presented_clears_dirty_state() {
        use AtlasPixelFormat::{MaskStrokeRg8, Rgba8Premul};

        let mut config = EngineConfig::new(960.0, 240.0);
        config.text_worker.worker_threads = 0;
        config.text_worker.atlas.width_px = 32;
        config.text_worker.atlas.height_px = 16;
        config.text_worker.atlas.max_pages = 4;
        let mut engine = HermesEngine::new_with_rasterizer(config, Arc::new(MixedRasterizer));
        for (start, text) in ["mask-a", "rgba-a", "mask-b", "rgba-b", "rgba-a"]
            .into_iter()
            .enumerate()
        {
            engine.enqueue(Danmaku::new(
                text,
                start as u64,
                4_000,
                TextMeasurement::new(20.0, 10.0),
                TextStyle::default(),
            ));
        }
        engine.advance(5);

        let mut packet = RenderPacket::default();
        engine.render_packet_into(&mut packet);
        assert_eq!(packet.instances.len(), 5);
        let batches: Vec<_> = packet
            .batches
            .iter()
            .map(|batch| (batch.atlas_format, batch.start_instance, batch.instance_count))
            .collect();
        assert_eq!(batches, [(Rgba8Premul, 0, 3), (MaskStrokeRg8, 3, 2)]);
        assert_eq!(packet.instances[0].atlas_layer, 0);
        assert_eq!(packet.instances[1].atlas_layer, 1);
        assert_eq!(packet.instances[2].atlas_layer, 0);
        assert_eq!(packet.instances[3].atlas_layer, 0);
        assert_eq!(packet.instances[4].atlas_layer, 1);

        let uploaded_pages: Vec<_> = packet
            .atlas_pages
            .iter()
            .map(|page| page.page_index)
            .collect();
        assert_eq!(uploaded_pages, [0, 1, 2, 3]);
        assert!(packet.atlas_pages.iter().all(|page| page.uploads.len() == 1
            && page.uploads[0].width_px == 20
            && page.uploads[0].height_px == 10));

        // 未调用 commit_presented 前，topology_dirty 与未提交脏页均保留，避免 FrameDeferred 丢帧。
        assert!(engine.needs_redraw());
        let instances = packet.instances.clone();
        let batches = packet.batches.clone();
        engine.render_packet_into(&mut packet);
        assert_eq!(packet.atlas_pages.len(), 4);

        // 提交确认后不再重复上传，静态场景也不再误判脏。
        engine.commit_presented(&packet.atlas_pages);
        engine.render_packet_into(&mut packet);
        assert_eq!(packet.instances, instances);
        assert_eq!(packet.batches, batches);
        assert!(packet.atlas_pages.is_empty());
    }
}

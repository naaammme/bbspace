use super::HermesEngine;
use crate::frame::EngineStats;
#[cfg(test)]
use crate::frame::{FrameDanmaku, FrameSnapshot};

impl HermesEngine {
    #[cfg(test)]
    pub fn snapshot(&self) -> FrameSnapshot {
        let mut active = self
            .active
            .iter()
            .map(|item| FrameDanmaku {
                id: item.danmaku.id,
                text: item.danmaku.text.clone(),
                kind: item.danmaku.kind,
                priority: item.danmaku.priority,
                lane: item.lane,
                x_px: item.left_px_at_us(self.now_us, self.config.viewport_width_px),
                y_px: self.config.lane_y(item.lane),
                width_px: item.danmaku.measurement.width_px,
                height_px: item.danmaku.measurement.height_px,
                style: item.danmaku.style.clone(),
                cache_key: item.danmaku.cache_key.clone(),
            })
            .collect::<Vec<_>>();

        active.sort_by(|left, right| {
            left.lane
                .cmp(&right.lane)
                .then_with(|| left.x_px.total_cmp(&right.x_px))
        });

        FrameSnapshot {
            timestamp_ms: self.now_ms,
            viewport_width_px: self.config.viewport_width_px,
            viewport_height_px: self.config.viewport_height_px,
            active,
            stats: self.stats(),
        }
    }

    pub fn stats(&self) -> EngineStats {
        let text_stats = self.text_engine.stats();
        EngineStats {
            queued: self.pending.len().saturating_sub(self.next_pending),
            active: self.active.len(),
            lane_conflicts: self.lane_conflicts,
            dropped_due_to_capacity: self.dropped_due_to_capacity,
            dropped_due_to_text: self.dropped_due_to_text,
            filtered: self.filtered,
            cached_text_entries: text_stats.cached_text_entries,
            prewarmed_text_bitmaps: self.prewarm.cached_len(),
            prewarm_hits: self.prewarm.hits(),
            evicted_atlas_pages: text_stats.evicted_atlas_pages,
            advance_calls: self.advance_calls,
            activation_budget_deferrals: self.activation_stats.deferred_batches,
            synchronous_rasterizations: self.activation_stats.synchronous_rasterizations,
        }
    }
}

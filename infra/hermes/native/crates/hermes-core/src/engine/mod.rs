use crate::config::EngineConfig;
use crate::filter::DanmakuFilters;
#[cfg(test)]
use crate::frame::FrameSnapshot;
use crate::frame::GlyphInstance;
use crate::model::{ActiveDanmaku, Danmaku, DanmakuKind};
#[cfg(test)]
use hermes_text::FallbackRasterizer;
use hermes_text::{TextEngine, TextRasterizer};
use std::sync::Arc;

use self::prewarm::TextPrewarmer;
#[cfg(test)]
use self::snapshot::EngineMetrics;

// 测试统计及其参数求值都不进入正式构建。
macro_rules! test_stat {
    ($update:expr) => {
        #[cfg(test)]
        {
            $update;
        }
    };
}

mod activation;
mod lane;
mod packet;
mod prewarm;
mod queue;
#[cfg(test)]
mod snapshot;

const MAX_LIVE_ITEMS: usize = 4_096;
const LIVE_PRUNE_INTERVAL_MS: u64 = 1_000;

struct ScheduledDanmaku {
    item: Danmaku,
    live: bool,
}

pub struct HermesEngine {
    config: EngineConfig,
    text_engine: TextEngine,
    prewarm: TextPrewarmer,
    pending: Vec<ScheduledDanmaku>,
    next_pending: usize,
    next_prewarm: usize,
    longest_duration_ms: u64,
    pending_needs_sort: bool,
    active: Vec<ActiveDanmaku>,
    blocked_lanes: Vec<i32>,
    min_active_end_ms: u64,
    now_ms: u64,
    now_us: u64,
    filters: DanmakuFilters,
    live_count: usize,
    next_live_prune_ms: u64,
    topology_dirty: bool,
    instance_buckets: [Vec<GlyphInstance>; 2],
    #[cfg(test)]
    metrics: EngineMetrics,
}

impl HermesEngine {
    #[cfg(test)]
    pub fn new(config: EngineConfig) -> Self {
        Self::new_with_rasterizer(config, Arc::new(FallbackRasterizer))
    }

    pub fn new_with_rasterizer(
        mut config: EngineConfig,
        rasterizer: Arc<dyn TextRasterizer>,
    ) -> Self {
        config.normalize();
        let text_engine = TextEngine::new(
            config.text_worker.to_text_engine_config(),
            Arc::clone(&rasterizer),
        );
        let prewarm = TextPrewarmer::new(rasterizer, &config.text_worker);
        Self {
            text_engine,
            prewarm,
            config,
            pending: Vec::new(),
            next_pending: 0,
            next_prewarm: 0,
            longest_duration_ms: 0,
            pending_needs_sort: false,
            active: Vec::new(),
            blocked_lanes: Vec::new(),
            min_active_end_ms: u64::MAX,
            now_ms: 0,
            now_us: 0,
            filters: DanmakuFilters::default(),
            live_count: 0,
            next_live_prune_ms: 0,
            topology_dirty: false,
            instance_buckets: [Vec::new(), Vec::new()],
            #[cfg(test)]
            metrics: EngineMetrics::default(),
        }
    }

    pub fn config(&self) -> &EngineConfig {
        &self.config
    }

    pub fn update_config(&mut self, mut config: EngineConfig) {
        config.normalize();
        if self.config == config {
            return;
        }
        let text_config_changed = self.config.text_worker != config.text_worker;
        let text_style_changed = self.config.text_style_differs(&config);
        let viewport_only_changed = self.config.viewport_width_px != config.viewport_width_px
            || self.config.viewport_height_px != config.viewport_height_px
            || self.config.track_height_px != config.track_height_px
            || self.config.top_padding_px != config.top_padding_px
            || self.config.bottom_padding_px != config.bottom_padding_px;
        let relayout_needed = text_config_changed
            || text_style_changed
            || self.config.scroll_speed != config.scroll_speed;
        self.config = config;

        if text_config_changed {
            let rasterizer = self.text_engine.rasterizer();
            self.text_engine = TextEngine::new(
                self.config.text_worker.to_text_engine_config(),
                Arc::clone(&rasterizer),
            );
            self.prewarm = TextPrewarmer::new(rasterizer, &self.config.text_worker);
        } else if text_style_changed {
            self.prewarm.clear();
        }
        self.topology_dirty = true;
        if relayout_needed
            && !self.pending.is_empty()
            && (self.now_us > 0 || !self.active.is_empty())
        {
            self.reposition_us(self.now_us);
            return;
        }
        if viewport_only_changed && !self.active.is_empty() {
            let viewport_width = self.config.viewport_width_px;
            self.active.retain_mut(|item| {
                let tracks = self.config.track_count_for_kind(item.danmaku.kind);
                let rows = lane::row_span(&item.danmaku, &self.config).min(tracks);
                if item.lane + rows > tracks {
                    false
                } else {
                    item.speed_px_per_sec = item.danmaku.speed_px_per_sec(viewport_width);
                    true
                }
            });
            self.refresh_min_active_end();
        }
        if text_config_changed || text_style_changed {
            self.prewarm.reset_generation();
            self.next_prewarm = self.next_pending;
            self.prewarm_at(self.now_ms);
        }
    }

    pub fn set_filters(&mut self, filters: DanmakuFilters) {
        if self.filters == filters {
            return;
        }
        let relaxed = filters.relaxed_from(&self.filters);
        self.filters = filters;
        self.prune_filtered_active();
        if relaxed {
            self.rewind_pending(self.now_ms, true);
        } else {
            self.next_prewarm = self.next_pending;
        }
        self.topology_dirty = true;
        self.prewarm_at(self.now_ms);
    }

    pub fn active_count(&self) -> usize {
        self.active.len()
    }

    #[cfg(test)]
    pub fn seek_to(&mut self, timestamp_ms: u64) -> FrameSnapshot {
        self.seek(timestamp_ms);
        self.snapshot()
    }

    #[cfg(test)]
    pub fn seek(&mut self, timestamp_ms: u64) {
        self.seek_us(timestamp_ms.saturating_mul(1_000));
    }

    /// Reposition and activate one batch immediately. Call `advance_us` to drain the rest.
    #[cfg(test)]
    pub fn seek_us(&mut self, timestamp_us: u64) {
        self.reposition_us(timestamp_us);
        self.activate_due(self.now_ms, self.now_ms);
    }

    /// Reset the timeline now and let the next frame spend the activation budget.
    pub fn reposition_us(&mut self, timestamp_us: u64) {
        self.reposition_internal(timestamp_us, true);
    }

    /// Reset the timeline to `timestamp_us` and only activate danmaku starting at or after it.
    pub fn seek_forward_us(&mut self, timestamp_us: u64) {
        self.reposition_internal(timestamp_us, false);
    }

    fn reposition_internal(&mut self, timestamp_us: u64, include_history: bool) {
        let timestamp_ms = timestamp_us / 1_000;
        if self.live_count != 0 {
            self.prune_live(timestamp_ms.max(self.now_ms));
            self.next_live_prune_ms = timestamp_ms.saturating_add(LIVE_PRUNE_INTERVAL_MS);
        }
        self.prewarm.drain_results();
        self.prewarm.reset_generation();
        self.prewarm.prune_for_window(
            timestamp_ms,
            timestamp_ms.saturating_add(self.config.text_worker.prewarm_lookahead_ms),
        );
        self.now_ms = timestamp_ms;
        self.now_us = timestamp_us;
        self.active.clear();
        self.min_active_end_ms = u64::MAX;
        self.rewind_pending(timestamp_ms, include_history);
        self.topology_dirty = true;
        self.enqueue_prewarm(self.now_ms);
    }

    pub fn clear(&mut self) {
        self.prewarm.clear();
        self.pending.clear();
        self.active.clear();
        self.min_active_end_ms = u64::MAX;
        self.next_pending = 0;
        self.next_prewarm = 0;
        self.longest_duration_ms = 0;
        self.pending_needs_sort = false;
        self.now_ms = 0;
        self.now_us = 0;
        test_stat!(self.metrics = EngineMetrics::default());
        self.live_count = 0;
        self.topology_dirty = true;
    }

    #[cfg(test)]
    pub fn drain_prewarm(&mut self) -> usize {
        self.prewarm.drain_results()
    }

    pub fn has_moving_danmaku(&self) -> bool {
        self.active.iter().any(|item| {
            matches!(
                item.danmaku.kind,
                DanmakuKind::ScrollRl | DanmakuKind::ScrollLr
            )
        })
    }

    pub fn needs_redraw(&self) -> bool {
        self.topology_dirty || self.has_moving_danmaku()
    }

    pub fn has_due_activations(&self) -> bool {
        self.next_pending_start()
            .is_some_and(|start| start <= self.now_ms)
    }

    pub fn next_event_timestamp_ms(&self) -> Option<u64> {
        if self.has_moving_danmaku() {
            return Some(self.now_ms);
        }
        let next_queued = self.next_pending_start();
        let next_expire = (!self.active.is_empty()).then_some(self.min_active_end_ms);
        match (next_queued, next_expire) {
            (Some(a), Some(b)) => Some(a.min(b)),
            (Some(a), None) => Some(a),
            (None, Some(b)) => Some(b),
            (None, None) => None,
        }
    }

    #[cfg(test)]
    pub fn update(&mut self, timestamp_ms: u64) -> FrameSnapshot {
        self.advance(timestamp_ms);
        self.snapshot()
    }

    #[cfg(test)]
    pub fn advance(&mut self, timestamp_ms: u64) {
        self.advance_us(timestamp_ms.saturating_mul(1_000));
    }

    pub fn advance_us(&mut self, timestamp_us: u64) {
        self.prewarm.drain_results();
        let effective_now_us = timestamp_us.max(self.now_us);
        let effective_now_ms = effective_now_us / 1_000;
        let mut topology_changed = self.activate_due(self.now_ms, effective_now_ms);
        topology_changed |= self.prune_finished_active(effective_now_ms);
        self.topology_dirty |= topology_changed;
        self.now_ms = effective_now_ms;
        self.now_us = effective_now_us;
        let became_idle =
            topology_changed && self.active.is_empty() && self.next_pending_start().is_none();
        if self.live_count != 0 && (effective_now_ms >= self.next_live_prune_ms || became_idle) {
            self.prune_live(effective_now_ms);
        }
        test_stat!(self.metrics.advance_calls = self.metrics.advance_calls.saturating_add(1));
        self.enqueue_prewarm(self.now_ms);
    }

    fn prune_finished_active(&mut self, timestamp_ms: u64) -> bool {
        if timestamp_ms < self.min_active_end_ms {
            return false;
        }
        let before = self.active.len();
        self.active.retain(|item| !item.finished_at(timestamp_ms));
        let changed = self.active.len() != before;
        if changed {
            self.refresh_min_active_end();
        }
        changed
    }

    fn prune_filtered_active(&mut self) {
        let before = self.active.len();
        self.active.retain(|item| self.filters.allows(&item.danmaku));
        let removed = before - self.active.len();
        if removed != 0 {
            test_stat!(self.metrics.filtered += removed);
            self.refresh_min_active_end();
        }
    }

    fn refresh_min_active_end(&mut self) {
        self.min_active_end_ms = self
            .active
            .iter()
            .map(|item| item.danmaku.timeline.end_time_ms())
            .min()
            .unwrap_or(u64::MAX);
    }

    /// GPU 设备重建后重置图集与活跃引用（保留后台 prewarm 位图缓存以加速恢复）。
    pub fn reset_atlas_cache(&mut self) {
        self.text_engine.clear_cache();
        self.reposition_us(self.now_us);
    }
}

fn effective_duration_ms(config: &EngineConfig, item: &Danmaku) -> u64 {
    match item.kind {
        DanmakuKind::ScrollRl | DanmakuKind::ScrollLr => {
            config.scroll_duration_ms(item.timeline.duration_ms)
        }
        DanmakuKind::Top | DanmakuKind::Bottom => item.timeline.duration_ms,
    }
}

fn effective_end_ms(config: &EngineConfig, item: &Danmaku) -> u64 {
    item.timeline
        .start_time_ms
        .saturating_add(effective_duration_ms(config, item))
}

#[cfg(test)]
mod tests;

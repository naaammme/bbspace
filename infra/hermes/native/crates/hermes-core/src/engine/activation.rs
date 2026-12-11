use super::{effective_duration_ms, lane::assign_lane, HermesEngine};
use crate::model::ActiveDanmaku;

#[derive(Default)]
pub(super) struct ActivationStats {
    pub deferred_batches: u64,
    pub synchronous_rasterizations: u64,
}

enum ActivationResult {
    Activated,
    Consumed,
    Deferred,
}

impl HermesEngine {
    pub(super) fn activate_due(&mut self, previous_ms: u64, now_ms: u64) -> bool {
        let is_due = |start| start <= now_ms;
        if !self.next_pending_start().is_some_and(is_due) {
            return false;
        }

        self.text_engine.begin_frame();
        for item in &self.active {
            if !item.finished_at(now_ms) {
                self.text_engine
                    .touch_atlas_page(item.cached_text.region.page_index);
            }
        }

        let mut changed = false;
        let mut sync_left = self.config.max_synchronous_rasterizations_per_advance;
        let mut processed = 0;
        while processed < self.config.max_candidates_per_advance {
            let Some(entry) = self.pending.get(self.next_pending) else {
                break;
            };
            let start_ms = entry.item.timeline.start_time_ms;
            if start_ms > now_ms {
                break;
            }
            let duration_ms = effective_duration_ms(&self.config, &entry.item);
            let end_time_ms = start_ms.saturating_add(duration_ms);
            if end_time_ms <= now_ms
                || self
                    .active
                    .iter()
                    .any(|active| active.danmaku.id == entry.item.id)
            {
                self.next_pending += 1;
                continue;
            }
            processed += 1;
            let candidate_ms = start_ms.max(previous_ms);
            changed |= self.prune_finished_active(candidate_ms);
            match self.activate_danmaku(candidate_ms, duration_ms, end_time_ms, &mut sync_left) {
                ActivationResult::Deferred => break,
                ActivationResult::Activated => changed = true,
                ActivationResult::Consumed => {}
            }
            self.next_pending += 1;
        }
        self.activation_stats.deferred_batches +=
            u64::from(self.next_pending_start().is_some_and(is_due));
        self.text_engine.end_frame();
        changed
    }

    fn activate_danmaku(
        &mut self,
        candidate_time_ms: u64,
        duration_ms: u64,
        end_time_ms: u64,
        sync_left: &mut usize,
    ) -> ActivationResult {
        let item = &self.pending[self.next_pending].item;
        if !self.filters.allows(item)
            || (self.filters.merge_duplicates
                && self
                    .active
                    .iter()
                    .any(|active| active.danmaku.text == item.text))
        {
            self.filtered += 1;
            return ActivationResult::Consumed;
        }
        if self.active.len() >= self.config.max_active_danmaku {
            self.dropped_due_to_capacity += 1;
            return ActivationResult::Consumed;
        }
        let mut danmaku = item.clone();
        danmaku.timeline.duration_ms = duration_ms;
        if let Some((style, key)) = danmaku.resolve_text(&self.config) {
            danmaku.style = style;
            danmaku.cache_key = key;
        }
        if self.config.text_scale != 1.0 {
            danmaku.measurement.width_px *= self.config.text_scale;
            danmaku.measurement.height_px *= self.config.text_scale;
        }

        let mut pending_raster = None;
        let cached_hit = self.text_engine.get_cached(&danmaku.cache_key);
        let (meas_w, meas_h) = if let Some(cached) = cached_hit {
            (
                cached.measurement.width_px.max(f32::from(cached.region.width)),
                cached.measurement.height_px.max(f32::from(cached.region.height)),
            )
        } else {
            let raster = if let Some(warmed) = self.prewarm.take_cached(&danmaku.cache_key) {
                Some(warmed)
            } else {
                if *sync_left == 0 {
                    self.next_prewarm = self.next_prewarm.min(self.next_pending);
                    return ActivationResult::Deferred;
                }
                *sync_left -= 1;
                self.activation_stats.synchronous_rasterizations += 1;
                self.text_engine
                    .rasterize_only(&danmaku.text, &danmaku.style, &danmaku.cache_key)
            };
            let Some(raster) = raster else {
                self.dropped_due_to_text += 1;
                return ActivationResult::Consumed;
            };
            let size = (
                raster.measurement.width_px.max(f32::from(raster.width_px)),
                raster.measurement.height_px.max(f32::from(raster.height_px)),
            );
            pending_raster = Some(raster);
            size
        };

        danmaku.measurement.width_px = danmaku.measurement.width_px.max(meas_w);
        danmaku.measurement.height_px = danmaku.measurement.height_px.max(meas_h);
        let (lane, has_conflict) = assign_lane(
            &self.active,
            &danmaku,
            candidate_time_ms,
            &self.config,
            &mut self.blocked_lanes,
        );
        if has_conflict && self.config.prevent_overlap && danmaku.priority == 0 {
            self.dropped_due_to_capacity += 1;
            return ActivationResult::Consumed;
        }
        let Some(cached) = cached_hit
            .or_else(|| self.text_engine.install_rasterized(pending_raster.expect("rasterized")))
        else {
            self.dropped_due_to_text += 1;
            return ActivationResult::Consumed;
        };
        self.lane_conflicts += usize::from(has_conflict);
        let spawn_time_ms = danmaku.timeline.start_time_ms;
        self.active.push(ActiveDanmaku::new(
            danmaku,
            lane,
            has_conflict,
            spawn_time_ms,
            self.config.viewport_width_px,
            cached,
        ));
        self.min_active_end_ms = self.min_active_end_ms.min(end_time_ms);
        ActivationResult::Activated
    }
}

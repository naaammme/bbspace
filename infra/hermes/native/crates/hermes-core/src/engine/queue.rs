use super::{
    effective_end_ms, ActivationStats, HermesEngine, ScheduledDanmaku, LIVE_PRUNE_INTERVAL_MS,
    MAX_LIVE_ITEMS,
};
use crate::model::Danmaku;

impl HermesEngine {
    pub(super) fn next_pending_start(&self) -> Option<u64> {
        self.pending
            .get(self.next_pending)
            .map(|entry| entry.item.timeline.start_time_ms)
    }

    pub(super) fn rewind_pending(&mut self, timestamp_ms: u64, include_history: bool) {
        if self.pending_needs_sort {
            self.pending
                .sort_unstable_by_key(|entry| timeline_order(&entry.item));
            self.pending_needs_sort = false;
        }
        if include_history {
            let lookback_ms = self
                .longest_duration_ms
                .max(self.config.scroll_duration_ms(self.longest_duration_ms));
            self.next_pending = self.pending.partition_point(|entry| {
                entry
                    .item
                    .timeline
                    .start_time_ms
                    .saturating_add(lookback_ms)
                    <= timestamp_ms
            });
        } else {
            self.next_pending = self
                .pending
                .partition_point(|entry| entry.item.timeline.start_time_ms < timestamp_ms);
        }
        self.next_prewarm = self.next_pending;
    }

    #[cfg(test)]
    pub fn enqueue(&mut self, danmaku: Danmaku) {
        self.append_batch([danmaku], false);
    }

    pub fn replace_window(&mut self, items: Vec<Danmaku>, preserve_live: bool) {
        self.replace_window_internal(items, preserve_live, false, self.now_us);
    }

    pub fn replace_window_preserving_active(&mut self, items: Vec<Danmaku>, now_us: u64) {
        self.replace_window_internal(items, false, true, now_us.max(self.now_us));
    }

    fn replace_window_internal(
        &mut self,
        items: Vec<Danmaku>,
        preserve_live: bool,
        preserve_active: bool,
        now_us: u64,
    ) {
        if preserve_active {
            self.now_us = now_us;
            self.now_ms = now_us / 1_000;
        }
        self.prewarm.reset_generation();
        self.prewarm.prune_for_window(
            self.now_ms,
            self.now_ms
                .saturating_add(self.config.text_worker.prewarm_lookahead_ms),
        );
        if preserve_live && self.live_count != 0 {
            self.prune_live(self.now_ms);
            self.pending.retain(|entry| entry.live);
        } else {
            self.pending.clear();
            self.live_count = 0;
        }
        if !preserve_active {
            self.active.clear();
            self.min_active_end_ms = u64::MAX;
            self.dropped_due_to_capacity = 0;
            self.dropped_due_to_text = 0;
            self.activation_stats = ActivationStats::default();
            self.filtered = 0;
            self.lane_conflicts = 0;
        }

        self.pending.extend(
            items
                .into_iter()
                .filter(has_text)
                .map(|item| ScheduledDanmaku { item, live: false }),
        );
        self.longest_duration_ms = self
            .pending
            .iter()
            .map(|entry| entry.item.timeline.duration_ms)
            .max()
            .unwrap_or(0);
        self.pending_needs_sort = true;
        // 保留活跃弹幕的平滑切段只衔接当前时刻及之后的新弹幕，避免网络延迟回包时历史回溯引发突发冷光栅化。
        self.rewind_pending(self.now_ms, !preserve_active);
        if !preserve_active {
            self.topology_dirty = true;
        }
        self.prewarm_at(self.now_ms);
    }

    #[cfg(test)]
    pub fn append_window(&mut self, items: Vec<Danmaku>) {
        self.append_batch(items, false);
    }

    pub fn append_live_batch(&mut self, items: impl IntoIterator<Item = Danmaku>) {
        self.append_batch(items, true);
    }

    fn append_batch(&mut self, items: impl IntoIterator<Item = Danmaku>, live: bool) {
        let start_len = self.pending.len();
        let mut last_order = self.pending.last().map(|entry| timeline_order(&entry.item));
        let mut in_order = true;
        for item in items.into_iter().filter(has_text) {
            if live {
                if self.live_count == MAX_LIVE_ITEMS {
                    self.dropped_due_to_capacity += 1;
                    continue;
                }
                if effective_end_ms(&self.config, &item) <= self.now_ms {
                    continue;
                }
                if self.live_count == 0 {
                    self.next_live_prune_ms = self.now_ms.saturating_add(LIVE_PRUNE_INTERVAL_MS);
                }
                self.live_count += 1;
            }
            self.longest_duration_ms = self.longest_duration_ms.max(item.timeline.duration_ms);
            let order = timeline_order(&item);
            in_order &= last_order.is_none_or(|prev| order >= prev);
            last_order = Some(order);
            self.pending.push(ScheduledDanmaku { item, live });
        }
        if self.pending.len() == start_len {
            return;
        }
        if !in_order {
            self.pending[self.next_pending..]
                .sort_unstable_by_key(|entry| timeline_order(&entry.item));
            self.pending_needs_sort |= self.next_pending > 0
                && self.pending.get(self.next_pending).is_some_and(|entry| {
                    timeline_order(&self.pending[self.next_pending - 1].item)
                        > timeline_order(&entry.item)
                });
            self.next_prewarm = self.next_pending;
        }
        self.prewarm_at(self.now_ms);
    }

    pub(super) fn prune_live(&mut self, now_ms: u64) {
        self.next_live_prune_ms = now_ms.saturating_add(LIVE_PRUNE_INTERVAL_MS);
        let (next_pending, next_prewarm) = (self.next_pending, self.next_prewarm);
        let mut index = 0;
        let mut longest_duration_ms = 0;
        self.pending.retain(|entry| {
            let keep = !entry.live || effective_end_ms(&self.config, &entry.item) > now_ms;
            if keep {
                longest_duration_ms = longest_duration_ms.max(entry.item.timeline.duration_ms);
            } else {
                self.live_count -= 1;
                self.next_pending -= usize::from(index < next_pending);
                self.next_prewarm -= usize::from(index < next_prewarm);
            }
            index += 1;
            keep
        });
        self.longest_duration_ms = longest_duration_ms;
    }

    pub fn prewarm_at(&mut self, timestamp_ms: u64) {
        self.prewarm.drain_results();
        self.enqueue_prewarm(timestamp_ms);
    }

    pub(super) fn enqueue_prewarm(&mut self, timestamp_ms: u64) {
        self.next_prewarm = self.next_prewarm.max(self.next_pending);
        self.prewarm.enqueue_window(
            &self.pending,
            &mut self.next_prewarm,
            timestamp_ms.max(self.now_ms),
            &self.config,
            &self.text_engine,
            &self.filters,
        );
    }
}

fn has_text(item: &Danmaku) -> bool {
    !item.text.trim().is_empty()
}

pub(super) fn timeline_order(item: &Danmaku) -> (u64, std::cmp::Reverse<u8>, u64) {
    (
        item.timeline.start_time_ms,
        std::cmp::Reverse(item.priority),
        item.id.0,
    )
}

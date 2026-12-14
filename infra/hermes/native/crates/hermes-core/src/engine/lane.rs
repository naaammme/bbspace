use crate::config::EngineConfig;
use crate::model::{left_px_at_us, ActiveDanmaku, Danmaku, DanmakuKind};

pub(crate) fn assign_lane(
    active: &[ActiveDanmaku],
    candidate: &Danmaku,
    now_ms: u64,
    config: &EngineConfig,
    blocked: &mut Vec<i32>,
) -> (usize, bool) {
    let track_count = config.track_count_for_kind(candidate.kind);
    let candidate_rows = row_span(candidate, config).min(track_count);
    let last_lane = track_count - candidate_rows;
    blocked.clear();
    blocked.resize(last_lane + 2, 0);

    let candidate_end = candidate.timeline.end_time_ms();
    let scroll = (!matches!(candidate.kind, DanmakuKind::Top | DanmakuKind::Bottom)).then(|| {
        let now_us = now_ms.saturating_mul(1_000);
        let speed = candidate.speed_px_per_sec(config.viewport_width_px);
        let left = f64::from(left_px_at_us(
            candidate.kind,
            candidate.timeline.start_time_ms,
            speed,
            candidate.measurement.width_px,
            now_us,
            config.viewport_width_px,
        ));
        let gap = f64::from(config.horizontal_gap_px);
        let dir = if candidate.kind == DanmakuKind::ScrollRl {
            -1.0
        } else {
            1.0
        };
        (
            now_us,
            left,
            dir,
            dir * f64::from(speed),
            gap,
            -f64::from(candidate.measurement.width_px) - gap,
        )
    });

    for previous in active {
        if previous.danmaku.kind != candidate.kind {
            continue;
        }
        let end_ms = previous.danmaku.timeline.end_time_ms().min(candidate_end);
        if end_ms <= now_ms {
            continue;
        }
        if let Some((now_us, candidate_left, dir, candidate_velocity, gap, min_gap_x)) = scroll {
            let relative_x = candidate_left
                - f64::from(previous.left_px_at_us(now_us, config.viewport_width_px));
            let relative_velocity = candidate_velocity - dir * f64::from(previous.speed_px_per_sec);
            let end_x = relative_x + relative_velocity * ((end_ms - now_ms) as f64 / 1_000.0);
            let max_gap_x = f64::from(previous.danmaku.measurement.width_px) + gap;
            if relative_x.max(end_x) <= min_gap_x || relative_x.min(end_x) >= max_gap_x {
                continue;
            }
        }

        let first = previous.lane.saturating_sub(candidate_rows - 1);
        let last = (previous.lane + row_span(&previous.danmaku, config) - 1).min(last_lane);
        if first <= last {
            blocked[first] += 1;
            blocked[last + 1] -= 1;
        }
    }

    let mut collisions = 0;
    let mut minimum_collisions = i32::MAX;
    let mut selected = 0;
    let bottom = candidate.kind == DanmakuKind::Bottom;
    for (lane, change) in blocked[..=last_lane].iter().enumerate() {
        collisions += change;
        if collisions == 0 && !bottom {
            return (lane, false);
        }
        if collisions < minimum_collisions || (bottom && collisions == minimum_collisions) {
            minimum_collisions = collisions;
            selected = lane;
        }
    }
    (selected, minimum_collisions > 0)
}

pub(super) fn row_span(item: &Danmaku, config: &EngineConfig) -> usize {
    ((item.measurement.height_px / config.track_height_px).ceil() as usize).max(1)
}

use super::{HermesEngine, MAX_LIVE_ITEMS};
use crate::config::EngineConfig;
use crate::frame::RenderPacket;
use crate::model::{Danmaku, DanmakuKind};
use hermes_text::{TextMeasurement, TextStyle};

fn sample(text: &str, start_time_ms: u64) -> Danmaku {
    Danmaku::new(
        text,
        start_time_ms,
        4_000,
        TextMeasurement::new(160.0, 40.0),
        TextStyle::default(),
    )
}

#[test]
fn live_history_stays_bounded_across_a_long_stream() {
    let mut config = EngineConfig::new(960.0, 240.0);
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config);
    for tick in 0..3_600 {
        let now = tick * 1_000;
        engine.append_live_batch([sample("live", now)]);
        engine.advance(now);
        assert!(engine.pending.len() <= 4);
        assert_eq!(engine.live_count, engine.pending.len());
    }
    engine.advance(3_605_000);
    assert!(engine.pending.is_empty());
    assert_eq!(engine.live_count, 0);
    assert_eq!(engine.stats().active, 0);
    assert!(engine.seek_to(0).active.is_empty());
}

#[test]
fn paused_live_queue_has_a_hard_limit() {
    let mut config = EngineConfig::new(960.0, 240.0);
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config);
    for _ in 0..MAX_LIVE_ITEMS + 4 {
        engine.append_live_batch([sample("incoming", 1_200)]);
    }
    assert_eq!(engine.stats().queued, MAX_LIVE_ITEMS);
    assert_eq!(engine.stats().dropped_due_to_capacity, 4);

    engine.seek(6_000);
    assert_eq!(engine.stats().queued, 0);
    engine.append_live_batch([sample("fresh", 7_000)]);
    assert_eq!(engine.stats().queued, 1);
}

#[test]
fn live_batch_appends_in_order_skips_expired_and_respects_capacity() {
    let mut config = EngineConfig::new(960.0, 240.0);
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config);
    engine.advance(5_000);

    engine.append_live_batch(vec![
        sample("expired", 500),
        sample("later", 6_000),
        sample("now-a", 5_000),
        sample("now-b", 5_000),
    ]);
    assert_eq!(engine.live_count, 3);
    assert_eq!(engine.stats().queued, 3);

    let at_5000 = engine.update(5_000);
    let texts: Vec<&str> = at_5000.active.iter().map(|item| item.text.as_ref()).collect();
    assert_eq!(texts, ["now-a", "now-b"]);

    let overflow: Vec<Danmaku> = (0..MAX_LIVE_ITEMS)
        .map(|index| sample(&format!("flood-{index}"), 6_500))
        .collect();
    engine.append_live_batch(overflow);
    assert_eq!(engine.live_count, MAX_LIVE_ITEMS);
    assert_eq!(engine.stats().dropped_due_to_capacity, 3);
}

#[test]
fn pruning_live_keeps_window_seek_and_preserves_only_unexpired_live() {
    let mut config = EngineConfig::new(960.0, 240.0);
    config.text_worker.worker_threads = 0;
    config.scroll_speed = 0.5;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![sample("vod", 0)]);
    engine.append_live_batch([
        sample("expired", 0).with_kind(DanmakuKind::Top),
        sample("still visible", 0),
        sample("future", 7_000),
    ]);
    let now = 5_000;
    assert_eq!(engine.update(now).active.len(), 2);
    assert_eq!(engine.stats().queued, 1);
    assert_eq!(engine.live_count, 2);
    assert_eq!(engine.pending.len(), 3);

    let earlier = engine.seek_to(1_000);
    assert!(earlier
        .active
        .iter()
        .any(|item| item.text.as_ref() == "vod"));
    assert!(!earlier
        .active
        .iter()
        .any(|item| item.text.as_ref() == "expired"));
    engine.replace_window(vec![]);
    assert_eq!(engine.live_count, 0);
    assert!(engine.pending.is_empty());
}

#[test]
fn uses_multiple_lanes_for_same_timestamp() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.track_height_px = 40.0;
    config.horizontal_gap_px = 24.0;
    let mut engine = HermesEngine::new(config);

    engine.enqueue(sample("a", 0));
    engine.enqueue(sample("b", 0));

    let snapshot = engine.update(0);
    let lanes = snapshot
        .active
        .iter()
        .map(|item| item.lane)
        .collect::<Vec<_>>();

    assert_eq!(lanes, vec![0, 1]);
}

#[test]
fn preserves_danmaku_when_no_lane_can_avoid_a_collision() {
    let mut config = EngineConfig::new(960.0, 40.0);
    config.track_height_px = 40.0;
    config.horizontal_gap_px = 24.0;
    let mut engine = HermesEngine::new(config);

    engine.enqueue(sample("a", 0));
    engine.enqueue(sample("b", 0));

    let snapshot = engine.update(0);
    assert_eq!(snapshot.active.len(), 2);
    assert_eq!(snapshot.active[0].lane, 0);
    assert_eq!(snapshot.active[1].lane, 0);
    assert_eq!(snapshot.stats.lane_conflicts, 1);

    engine.advance(4_000);
    assert_eq!(engine.stats().lane_conflicts, 0);
}

#[test]
fn replacing_a_window_keeps_advance_count_until_clear() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.max_active_danmaku = 1;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![sample("a", 0), sample("b", 0)]);
    engine.advance(0);
    assert_eq!(engine.stats().dropped_due_to_capacity, 1);

    engine.replace_window(vec![]);
    let stats = engine.stats();
    assert_eq!(stats.dropped_due_to_capacity, 0);
    assert_eq!(stats.advance_calls, 1);

    engine.clear();
    assert_eq!(engine.stats().advance_calls, 0);
}

#[test]
fn bottom_padding_is_normalized_to_the_viewport_on_config_update() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    for (padding, expected) in [(150.0, 120.0), (-30.0, 0.0), (60.0, 60.0), (f32::NAN, 0.0)] {
        let mut config = engine.config().clone();
        config.bottom_padding_px = padding;
        engine.update_config(config);
        assert_eq!(engine.config().bottom_padding_px, expected);
    }
}

#[test]
fn different_danmaku_kinds_use_independent_lane_pools() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.track_height_px = 40.0;
    config.prevent_overlap = true;
    let mut engine = HermesEngine::new(config);
    for i in 0..3 {
        engine.enqueue(sample(&format!("scroll-{i}"), 0));
    }
    engine.enqueue(sample("reverse", 0).with_kind(DanmakuKind::ScrollLr));
    engine.enqueue(sample("top", 0).with_kind(DanmakuKind::Top));
    engine.enqueue(sample("bottom", 0).with_kind(DanmakuKind::Bottom));

    let snapshot = engine.update(0);
    assert_eq!(snapshot.active.len(), 6);
    assert_eq!(snapshot.stats.dropped_due_to_capacity, 0);
    let lane_of = |k| snapshot.active.iter().find(|i| i.kind == k).unwrap().lane;
    assert_eq!((lane_of(DanmakuKind::ScrollLr), lane_of(DanmakuKind::Top), lane_of(DanmakuKind::Bottom)), (0, 0, 2));
}

#[test]
fn bottom_padding_only_limits_scroll_lanes_and_keeps_bottom_anchored() {
    let mut config = EngineConfig::new(960.0, 200.0);
    config.track_height_px = 40.0;
    config.bottom_padding_px = 120.0;
    config.prevent_overlap = true;
    let mut engine = HermesEngine::new(config.clone());
    for i in 0..3 {
        engine.enqueue(sample(&format!("scroll-{i}"), 0));
    }
    engine.enqueue(sample("top", 0).with_kind(DanmakuKind::Top));
    engine.enqueue(sample("bottom", 0).with_kind(DanmakuKind::Bottom));

    let snapshot = engine.update(0);
    let scroll_lanes: Vec<usize> = snapshot.active.iter().filter(|i| i.kind == DanmakuKind::ScrollRl).map(|i| i.lane).collect();
    assert_eq!(scroll_lanes, vec![0, 1]);
    assert_eq!(snapshot.stats.dropped_due_to_capacity, 1);
    assert!(snapshot.active.iter().any(|i| i.kind == DanmakuKind::Top && i.y_px == 0.0));
    assert!(snapshot.active.iter().any(|i| i.kind == DanmakuKind::Bottom && i.lane == 4 && i.y_px == 160.0));

    config.bottom_padding_px = 160.0;
    engine.update_config(config);
    let resized = engine.snapshot();
    assert_eq!(resized.active.iter().filter(|i| i.kind == DanmakuKind::ScrollRl).count(), 1);
    assert!(resized.active.iter().any(|i| i.kind == DanmakuKind::Bottom && i.lane == 4));
}

#[test]
fn filter_and_density_changes_preserve_unaffected_active_danmaku() {
    use crate::DanmakuFilters;

    let mut config = EngineConfig::new(960.0, 160.0);
    config.track_height_px = 40.0;
    let mut engine = HermesEngine::new(config.clone());
    engine.replace_window(vec![
        sample("scroll-a", 0),
        sample("scroll-b", 0),
        sample("top", 0).with_kind(DanmakuKind::Top),
    ]);
    let before = engine.update(500);
    let top_before = before.active.iter().find(|i| i.kind == DanmakuKind::Top).unwrap().clone();

    engine.set_filters(DanmakuFilters::default().block_kind(DanmakuKind::ScrollRl));
    // 关闭滚动弹幕：滚动弹幕立刻消失，顶部弹幕原地保留且无需重新激活。
    assert_eq!(engine.active_count(), 1);
    let after_hide = engine.snapshot();
    assert_eq!(after_hide.active[0].id, top_before.id);
    assert_eq!(after_hide.active[0].lane, top_before.lane);

    // 重新打开滚动弹幕并调整密度：顶部弹幕依然保留，滚动弹幕立即补回。
    engine.set_filters(DanmakuFilters::default());
    assert_eq!(engine.active_count(), 1);
    let after_show = engine.update(600);
    assert_eq!(after_show.active.len(), 3);
    assert!(after_show.active.iter().any(|i| i.id == top_before.id && i.lane == top_before.lane));

    config.max_active_danmaku = 32;
    config.prevent_overlap = true;
    engine.update_config(config);
    assert_eq!(engine.active_count(), 3);
}

#[test]
fn tall_fixed_danmaku_reserves_its_full_height() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.track_height_px = 40.0;
    let mut engine = HermesEngine::new(config);
    let mut tall = sample("tall", 0).with_kind(DanmakuKind::Top);
    tall.measurement.height_px = 70.0;
    engine.enqueue(tall);
    engine.enqueue(sample("short", 0).with_kind(DanmakuKind::Top));

    let snapshot = engine.update(0);

    assert_eq!(
        snapshot
            .active
            .iter()
            .map(|item| item.lane)
            .collect::<Vec<_>>(),
        [0, 2]
    );
}

#[test]
fn tall_danmaku_overflowing_after_viewport_shrink_is_pruned() {
    let mut config = EngineConfig::new(960.0, 160.0);
    config.track_height_px = 40.0;
    let mut engine = HermesEngine::new(config.clone());
    engine.enqueue(sample("lane0", 0));
    engine.enqueue(sample("lane1", 0));
    let mut tall = sample("tall-at-lane2", 0);
    tall.measurement.height_px = 70.0;
    engine.enqueue(tall);

    let before = engine.update(0);
    assert_eq!(before.active.len(), 3);

    config.viewport_height_px = 120.0;
    engine.update_config(config);
    let after = engine.snapshot();
    assert!(!after.active.iter().any(|i| i.text.as_ref() == "tall-at-lane2"));
    assert_eq!(after.active.len(), 2);
}

#[test]
fn filter_changes_rebuild_current_items_and_apply_to_new_live_items() {
    use crate::DanmakuFilters;

    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 144.0));
    engine.replace_window(vec![
        sample("blocked top", 0).with_kind(DanmakuKind::Top),
        sample("keep", 0),
    ]);
    engine.update(500);
    engine.set_filters(
        DanmakuFilters {
            merge_duplicates: true,
            ..DanmakuFilters::default()
        }
        .block_kind(DanmakuKind::Top),
    );
    engine.append_live_batch([sample("keep", 600)]);
    let filtered = engine.update(600);
    assert_eq!(filtered.active.len(), 1);
    assert_eq!(&*filtered.active[0].text, "keep");
    assert_eq!(filtered.stats.filtered, 2);

    engine.set_filters(DanmakuFilters::default());
    assert_eq!(engine.update(600).active.len(), 3);
}

#[test]
fn removes_finished_danmaku() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    engine.enqueue(sample("a", 0));

    let first = engine.update(0);
    assert_eq!(first.active.len(), 1);

    let last = engine.update(4_000);
    assert!(last.active.is_empty());
}

#[test]
fn appending_window_preserves_active_danmaku() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    engine.replace_window(vec![sample("active", 0)]);
    engine.update(1_000);

    engine.append_window(vec![sample("next", 2_000)]);
    let before_next = engine.update(1_500);
    assert_eq!(before_next.active.len(), 1);
    assert_eq!(before_next.active[0].text.as_ref(), "active");

    let after_next = engine.update(2_000);
    assert_eq!(after_next.active.len(), 2);
    assert!(after_next
        .active
        .iter()
        .any(|item| item.text.as_ref() == "next"));
}

#[test]
fn pending_window_is_not_limited_by_active_capacity() {
    let mut config = EngineConfig::new(960.0, 40.0);
    config.max_active_danmaku = 1;
    let mut engine = HermesEngine::new(config);
    let items = (1..=100)
        .map(|second| sample("queued", second * 1_000))
        .collect();

    engine.replace_window(items);

    assert_eq!(engine.stats().queued, 100);
    assert_eq!(engine.stats().dropped_due_to_capacity, 0);
}

#[test]
fn seek_distributes_active_items_across_lanes_without_overlap() {
    let mut config = EngineConfig::new(960.0, 160.0);
    config.track_height_px = 40.0;
    config.horizontal_gap_px = 24.0;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![
        sample("first", 1_000),
        sample("second", 1_050),
        sample("third", 1_100),
    ]);

    let snapshot = engine.seek_to(3_000);
    let lanes = snapshot
        .active
        .iter()
        .map(|item| item.lane)
        .collect::<Vec<_>>();
    assert_eq!(lanes, vec![0, 1, 2]);
}

#[test]
fn text_worker_measures_when_measurement_missing() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    engine.enqueue(Danmaku::new(
        "measure me",
        1_000,
        4_000,
        TextMeasurement::new(0.0, 0.0),
        TextStyle::default(),
    ));

    assert_eq!(engine.stats().cached_text_entries, 0);
    assert!(engine.update(0).active.is_empty());
    assert_eq!(engine.stats().cached_text_entries, 0);

    let snapshot = engine.update(1_000);
    assert_eq!(snapshot.active.len(), 1);
    assert!(snapshot.active[0].width_px > 0.0);
    assert!(snapshot.active[0].height_px > 0.0);
    assert!(snapshot.stats.cached_text_entries > 0);
}

#[test]
fn viewport_update_preserves_text_cache() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    engine.enqueue(Danmaku::new(
        "cached",
        0,
        4_000,
        TextMeasurement::new(0.0, 0.0),
        TextStyle::default(),
    ));
    engine.update(0);
    let cached_entries = engine.stats().cached_text_entries;
    assert!(cached_entries > 0);

    let mut config = engine.config().clone();
    config.viewport_width_px = 1_280.0;
    config.viewport_height_px = 720.0;
    engine.update_config(config);

    assert_eq!(engine.stats().cached_text_entries, cached_entries);
}

#[test]
fn scroll_lr_enters_from_left_edge() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    engine.enqueue(sample("lr", 0).with_kind(crate::model::DanmakuKind::ScrollLr));

    let first = engine.update(0);
    assert_eq!(first.active.len(), 1);
    assert_eq!(first.active[0].x_px, -first.active[0].width_px);

    let later = engine.update(2_000);
    assert!(later.active[0].x_px > first.active[0].x_px);
}

#[test]
fn top_and_bottom_use_fixed_centered_positions() {
    let mut config = EngineConfig::new(960.0, 160.0);
    config.track_height_px = 40.0;
    let mut engine = HermesEngine::new(config);
    engine.enqueue(sample("top", 0).with_kind(crate::model::DanmakuKind::Top));
    engine.enqueue(sample("bottom", 0).with_kind(crate::model::DanmakuKind::Bottom));

    let snapshot = engine.update(0);
    assert_eq!(snapshot.active.len(), 2);

    let top = snapshot
        .active
        .iter()
        .find(|item| item.kind == crate::model::DanmakuKind::Top)
        .unwrap();
    let bottom = snapshot
        .active
        .iter()
        .find(|item| item.kind == crate::model::DanmakuKind::Bottom)
        .unwrap();

    assert_eq!(top.x_px, (960.0 - top.width_px) * 0.5);
    assert_eq!(bottom.x_px, (960.0 - bottom.width_px) * 0.5);
    assert_eq!(top.y_px, 0.0);
    assert_eq!(bottom.y_px, 120.0);
}

#[test]
fn render_packet_builds_single_quad_per_danmaku() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    engine.enqueue(Danmaku::new(
        "packet test",
        0,
        4_000,
        TextMeasurement::new(0.0, 0.0),
        TextStyle::default(),
    ));

    engine.update(0);
    let packet = engine.render_packet();
    assert_eq!(packet.instances.len(), 1);
    assert_eq!(packet.batches.len(), 1);
}

#[test]
fn dense_frames_reuse_render_packet_storage() {
    let mut config = EngineConfig::new(1_920.0, 4_000.0);
    config.track_height_px = 40.0;
    config.max_active_danmaku = 256;
    let mut engine = HermesEngine::new(config);
    for index in 0..100 {
        engine.enqueue(Danmaku::new(
            format!("dense frame {index} 测试"),
            0,
            10_000,
            TextMeasurement::new(0.0, 0.0),
            TextStyle::default(),
        ));
    }
    assert_eq!(engine.update(0).active.len(), 100);

    let mut packet = RenderPacket::default();
    engine.render_packet_into(&mut packet);
    assert_eq!(packet.instances.len(), 100);
    let instance_capacity = packet.instances.capacity();
    let batch_capacity = packet.batches.capacity();
    let page_capacity = packet.atlas_pages.capacity();

    for frame in 1..120 {
        engine.advance(frame * 16);
        engine.render_packet_into(&mut packet);
    }
    assert_eq!(packet.instances.capacity(), instance_capacity);
    assert_eq!(packet.batches.capacity(), batch_capacity);
    assert_eq!(packet.atlas_pages.capacity(), page_capacity);
}

#[test]
fn atlas_reset_repopulates_pages_after_gpu_resources_are_lost() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 120.0));
    engine.enqueue(sample("restore atlas", 0));
    engine.update(0);

    let first = engine.render_packet();
    assert!(!first.atlas_pages[0].uploads.is_empty());
    let unchanged = engine.render_packet();
    assert!(unchanged.atlas_pages.is_empty());

    engine.reset_atlas_cache();
    engine.advance(0);
    let restored = engine.render_packet();
    assert!(!restored.atlas_pages[0].uploads.is_empty());
}

#[test]
fn opacity_updates_a_static_frame_without_rasterizing_or_advancing() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 240.0));
    let mut item = sample("static", 0).with_kind(DanmakuKind::Top);
    item.style.fill.a = 128;
    engine.enqueue(item);
    engine.advance(1);
    let before = engine.render_packet();

    let mut config = engine.config().clone();
    config.opacity = 0.25;
    engine.update_config(config);
    assert!(engine.needs_redraw());
    let after = engine.render_packet();
    assert_eq!(after.timestamp_ms, before.timestamp_ms);
    assert_eq!(after.stats, before.stats);
    assert!(after.atlas_pages.is_empty());
    assert!(!engine.needs_redraw());
    let mut expected = before.instances[0];
    expected.color_rgba8[3] = 32;
    assert_eq!(after.instances, [expected]);
}

#[test]
fn text_scale_and_speed_apply_to_existing_window_without_resubmitting() {
    let mut config = EngineConfig::new(960.0, 240.0);
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config.clone());
    let moving = sample("moving", 0);
    let fixed = sample("fixed", 0).with_kind(DanmakuKind::Top);
    let upcoming = sample("upcoming", 3_000);
    let base_size = moving.style.font_size_px;
    engine.replace_window(vec![moving, fixed, upcoming]);
    engine.advance(1_000);
    let before = engine.snapshot();
    let moving_before = before
        .active
        .iter()
        .find(|item| item.kind == DanmakuKind::ScrollRl)
        .unwrap();

    config.text_scale = 1.5;
    config.scroll_speed = 2.0;
    engine.update_config(config.clone());
    let after = engine.update(1_000);
    let moving_after = after
        .active
        .iter()
        .find(|item| item.kind == DanmakuKind::ScrollRl)
        .unwrap();
    assert_eq!(moving_after.id, moving_before.id);
    assert_eq!(moving_after.style.font_size_px, base_size * 1.5);
    assert!(moving_after.x_px < moving_before.x_px);
    assert_eq!(engine.pending[0].item.style.font_size_px, base_size);
    assert_eq!(engine.pending[0].item.timeline.duration_ms, 4_000);
    assert_eq!(engine.update(2_000).active.len(), 1);

    let upcoming = engine.update(3_100);
    assert_eq!(upcoming.active.len(), 2);
    assert!(upcoming
        .active
        .iter()
        .all(|item| item.style.font_size_px == base_size * 1.5));
    let fixed = upcoming
        .active
        .iter()
        .find(|item| item.kind == DanmakuKind::Top)
        .unwrap();
    assert_eq!(fixed.text.as_ref(), "fixed");

    config.scroll_speed = 0.5;
    engine.update_config(config);
    let sought = engine.seek_to(6_000);
    assert_eq!(sought.active.len(), 2);
    assert!(sought
        .active
        .iter()
        .all(|item| item.kind == DanmakuKind::ScrollRl));
}

#[test]
fn stroke_scale_updates_and_disables_stroke_without_mutating_pending() {
    use hermes_text::{Rgba8, StrokeStyle};

    let mut config = EngineConfig::new(960.0, 240.0);
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config.clone());
    let mut style = TextStyle::new(30.0);
    style.stroke = Some(StrokeStyle::new(2.0, Rgba8::BLACK));
    let item = Danmaku::new("stroked", 0, 4_000, TextMeasurement::new(160.0, 40.0), style);
    engine.replace_window(vec![item]);
    engine.advance(500);

    config.stroke_scale = 2.0;
    engine.update_config(config.clone());
    let thicker = engine.update(500);
    assert_eq!(
        thicker.active[0].style.stroke.map(|s| s.width_px),
        Some(4.0)
    );
    assert_eq!(
        engine.pending[0].item.style.stroke.map(|s| s.width_px),
        Some(2.0)
    );

    config.stroke_scale = 0.0;
    engine.update_config(config);
    let disabled = engine.update(500);
    assert_eq!(disabled.active[0].style.stroke, None);
    assert_eq!(disabled.active[0].cache_key.stroke_width_bits, None);
    assert_eq!(disabled.active[0].cache_key.stroke_rgba, None);
}

#[test]
fn prewarm_worker_warms_lookahead_items_before_activation() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.text_worker.worker_threads = 1;
    config.text_worker.prewarm_lookahead_ms = 5_000;
    config.text_scale = 1.5;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![Danmaku::new(
        "prewarm me",
        1_000,
        4_000,
        TextMeasurement::new(0.0, 0.0),
        TextStyle::default(),
    )]);

    for _ in 0..80 {
        if engine.drain_prewarm() > 0 {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    assert!(engine.stats().prewarmed_text_bitmaps > 0);
    assert_eq!(engine.stats().cached_text_entries, 0);

    let snapshot = engine.update(1_000);
    assert_eq!(snapshot.active.len(), 1);
    assert_eq!(
        snapshot.active[0].style.font_size_px,
        TextStyle::default().font_size_px * 1.5
    );
    assert!(snapshot.stats.prewarm_hits >= 1);
}

#[test]
fn static_danmaku_tracks_redraw_and_next_wake_timestamp() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 160.0));
    assert!(!engine.needs_redraw());
    assert_eq!(engine.next_event_timestamp_ms(), None);

    engine.enqueue(sample("top static", 1_000).with_kind(crate::model::DanmakuKind::Top));
    assert_eq!(engine.next_event_timestamp_ms(), Some(1_000));

    engine.advance(1_000);
    assert!(!engine.has_moving_danmaku());
    assert!(engine.needs_redraw());
    assert_eq!(engine.next_event_timestamp_ms(), Some(5_000));

    let _ = engine.render_packet();
    assert!(!engine.needs_redraw());

    engine.advance(2_000);
    assert!(!engine.needs_redraw());

    engine.advance(5_000);
    assert!(engine.needs_redraw());
    assert!(engine.stats().active == 0);
    assert_eq!(engine.next_event_timestamp_ms(), None);
}

#[test]
fn advance_counter_is_not_a_render_or_presentation_counter() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 240.0));
    engine.advance(0);
    assert_eq!(engine.stats().advance_calls, 1);

    let _ = engine.render_packet();
    engine.seek(10);
    assert_eq!(engine.stats().advance_calls, 1);
}

#[test]
fn burst_defers_in_timeline_order_and_keeps_same_timestamp_priority() {
    let mut config = EngineConfig::default();
    config.text_worker.worker_threads = 0;
    config.max_candidates_per_advance = 2;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![
        sample("low", 1_000),
        sample("high", 1_000).with_priority(2),
        sample("middle", 1_000).with_priority(1),
    ]);

    engine.advance(1_000);
    assert_eq!(
        engine
            .active
            .iter()
            .map(|item| item.danmaku.text.as_ref())
            .collect::<Vec<_>>(),
        ["high", "middle"]
    );
    assert_eq!(engine.stats().activation_budget_deferrals, 1);
    assert!(engine.has_due_activations());

    engine.advance(1_016);
    assert_eq!(engine.active.last().unwrap().danmaku.text.as_ref(), "low");
    assert!(!engine.has_due_activations());
}

#[test]
fn paused_seek_drains_cold_text_in_bounded_batches() {
    let mut config = EngineConfig::default();
    config.text_worker.worker_threads = 0;
    config.max_synchronous_rasterizations_per_advance = 1;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![sample("a", 0), sample("b", 0)]);

    engine.reposition_us(1_000_000);
    assert_eq!(engine.stats().synchronous_rasterizations, 0);
    engine.advance(1_000);
    assert_eq!(engine.stats().synchronous_rasterizations, 1);
    assert_eq!(engine.stats().active, 1);
    assert!(engine.has_due_activations());
    engine.advance(1_000);
    assert_eq!(engine.stats().synchronous_rasterizations, 2);
    assert_eq!(engine.stats().active, 2);
    assert!(!engine.has_due_activations());
}

#[test]
fn settings_relayout_leaves_cold_rasterization_to_the_next_advance() {
    let mut config = EngineConfig::default();
    config.text_worker.worker_threads = 0;
    config.max_synchronous_rasterizations_per_advance = 1;
    let mut engine = HermesEngine::new(config.clone());
    engine.enqueue(sample("cold at the new scale", 0));
    engine.advance(1_000);
    let rasterizations = engine.stats().synchronous_rasterizations;

    config.text_scale = 1.5;
    engine.update_config(config);
    engine.set_filters(crate::DanmakuFilters {
        merge_duplicates: true,
        ..Default::default()
    });
    assert_eq!(engine.stats().synchronous_rasterizations, rasterizations);
    assert!(engine.has_due_activations());

    engine.advance(1_000);
    assert_eq!(
        engine.stats().synchronous_rasterizations,
        rasterizations + 1
    );
    assert_eq!(engine.stats().active, 1);
}

#[test]
fn deferred_text_that_expires_is_not_rasterized() {
    let mut config = EngineConfig::default();
    config.text_worker.worker_threads = 0;
    config.max_synchronous_rasterizations_per_advance = 1;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![sample("a", 0), sample("b", 0)]);

    engine.advance(0);
    engine.advance(4_000);
    assert_eq!(engine.stats().synchronous_rasterizations, 1);
    assert_eq!(engine.stats().active, 0);
    assert!(!engine.has_due_activations());
}

#[test]
fn atlas_pressure_keeps_already_active_danmaku_visible() {
    let mut config = EngineConfig::new(1_920.0, 1_080.0);
    config.text_worker.worker_threads = 0;
    config.text_worker.atlas.width_px = 128;
    config.text_worker.atlas.height_px = 64;
    config.text_worker.atlas.max_pages = 2;
    let mut engine = HermesEngine::new(config);

    for index in 0..16 {
        let mut style = TextStyle::new(28.0);
        style.fill.a = 255;
        engine.enqueue(Danmaku::new(
            format!("Item{index}"),
            index as u64,
            5_000,
            TextMeasurement::new(0.0, 0.0),
            style,
        ));
    }

    engine.advance(30);
    let packet = engine.render_packet();
    assert_eq!(packet.stats.evicted_atlas_pages, 0);
    assert_eq!(packet.stats.dropped_due_to_capacity, 0);
    assert!(packet.stats.dropped_due_to_text > 0);
    assert!(!packet.instances.is_empty());
    assert!(packet
        .instances
        .iter()
        .all(|instance| instance.atlas_layer < 2));
    assert_eq!(packet.instances.len(), packet.stats.active);
    assert_eq!(packet.instances, engine.render_packet().instances);
}

#[test]
fn burst_activation_prunes_staggered_expirations_accurately() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 240.0));
    engine.enqueue(Danmaku::new(
        "short",
        0,
        500,
        TextMeasurement::new(100.0, 40.0),
        TextStyle::default(),
    ));
    engine.enqueue(Danmaku::new(
        "long",
        0,
        2_000,
        TextMeasurement::new(100.0, 40.0),
        TextStyle::default(),
    ));
    for index in 0..4 {
        engine.enqueue(Danmaku::new(
            format!("burst-{index}"),
            1_000,
            1_000,
            TextMeasurement::new(100.0, 40.0),
            TextStyle::default(),
        ));
    }

    assert_eq!(engine.update(0).active.len(), 2);
    let at_1000 = engine.update(1_000);
    assert_eq!(at_1000.active.len(), 5);
    assert!(at_1000
        .active
        .iter()
        .all(|item| item.text.as_ref() != "short"));

    let at_2000 = engine.update(2_000);
    assert!(at_2000.active.is_empty());
}

#[test]
fn mask_stroke_rg8_passes_fill_rgb_to_instance_color() {
    use hermes_text::{AtlasPixelFormat, RasterizedText, Rgba8, TextCacheKey, TextRasterizer};
    use std::sync::Arc;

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
                measurement: TextMeasurement::new(20.0, 10.0),
                format: AtlasPixelFormat::MaskStrokeRg8,
                width_px: 20,
                height_px: 10,
                pixels: Arc::from(vec![255u8; 20 * 10 * 2].into_boxed_slice()),
            })
        }
    }

    let mut engine = HermesEngine::new_with_rasterizer(
        EngineConfig::new(960.0, 240.0),
        Arc::new(MaskRasterizer),
    );
    let mut style = TextStyle::new(32.0);
    style.fill = Rgba8::new(255, 128, 64, 255);
    engine.enqueue(Danmaku::new(
        "colored mask",
        0,
        4_000,
        TextMeasurement::new(0.0, 0.0),
        style,
    ));
    engine.advance(0);
    let packet = engine.render_packet();

    assert_eq!(packet.instances.len(), 1);
    assert_eq!(
        packet.batches[0].atlas_format,
        AtlasPixelFormat::MaskStrokeRg8
    );
    assert_eq!(packet.instances[0].color_rgba8, [255, 128, 64, 255]);
}

#[test]
fn prevent_overlap_drop_does_not_pollute_atlas_or_dirty_uploads() {
    let mut config = EngineConfig::new(960.0, 40.0);
    config.track_height_px = 40.0;
    config.prevent_overlap = true;
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config);
    engine.enqueue(sample("first-visible", 0));
    engine.enqueue(sample("dropped-overlap", 0));

    engine.advance(0);
    assert_eq!(engine.stats().active, 1);
    assert_eq!(engine.stats().dropped_due_to_capacity, 1);
    // 只有真正激活的弹幕写入图集与文本缓存，被防重叠丢弃的弹幕不污染图集。
    assert_eq!(engine.stats().cached_text_entries, 1);
    let packet = engine.render_packet();
    assert_eq!(packet.atlas_pages.len(), 1);
    assert_eq!(packet.atlas_pages[0].uploads.len(), 1);
}

#[test]
fn blank_items_never_enter_window_or_live_queues() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 240.0));
    engine.replace_window(vec![sample(" \t", 0), sample("vod", 100)]);
    engine.append_live_batch([sample("", 0), sample("\u{3000}", 0), sample("live", 50)]);
    assert_eq!(engine.live_count, 1);
    assert_eq!(engine.stats().queued, 2);
    assert_eq!(engine.next_event_timestamp_ms(), Some(50));
}

#[test]
fn empty_seek_stops_requesting_redraw_when_surface_is_already_empty() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 240.0));
    engine.replace_window(vec![sample("later", 5_000)]);
    engine.seek_forward_us(1_000_000);
    engine.advance(1_000);
    let mut packet = RenderPacket::default();
    engine.render_packet_into(&mut packet);
    assert!(packet.instances.is_empty());
    assert!(packet.atlas_pages.is_empty());
    assert!(engine.needs_redraw());

    engine.acknowledge_empty_frame();
    assert!(!engine.needs_redraw());
    assert_eq!(engine.next_event_timestamp_ms(), Some(5_000));
    engine.advance(5_000);
    assert!(engine.needs_redraw());
}

#[test]
fn deferred_present_keeps_topology_dirty_until_commit_presented() {
    let mut engine = HermesEngine::new(EngineConfig::new(960.0, 240.0));
    engine.enqueue(sample("static-top", 0).with_kind(DanmakuKind::Top));
    engine.advance(0);

    let mut packet = RenderPacket::default();
    engine.render_packet_into(&mut packet);
    // 模拟 Vulkan FrameDeferred：尚未 commit_presented 前，静态画面仍需重绘。
    assert!(!engine.has_moving_danmaku());
    assert!(engine.needs_redraw());
    engine.acknowledge_empty_frame();
    assert!(engine.needs_redraw());

    engine.commit_presented(&packet.atlas_pages);
    assert!(!engine.needs_redraw());
}

#[test]
fn backward_seek_prunes_stale_prewarm_entries_from_future_window() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.text_worker.worker_threads = 1;
    config.text_worker.prewarm_lookahead_ms = 5_000;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![sample("early", 12_000), sample("late", 1_802_000)]);
    engine.seek(1_800_000);
    for _ in 0..80 {
        if engine.drain_prewarm() > 0 {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    assert_eq!(engine.stats().prewarmed_text_bitmaps, 1);

    // 回退 Seek 到 00:10 后，30:02 的旧预热条目应立即释放，不再阻塞后续预热。
    engine.seek_forward_us(10_000_000);
    assert_eq!(engine.stats().prewarmed_text_bitmaps, 0);
}

#[test]
fn seamless_window_rollover_keeps_active_items_and_skips_past_new_window_items() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![sample("tail-of-seg1", 358_000)]);
    engine.advance(360_400);
    assert_eq!(engine.active_count(), 1);

    engine.replace_window_preserving_active(
        vec![
            sample("missed-during-fetch", 360_100),
            sample("next-in-seg2", 360_600),
        ],
        360_400_000,
    );
    let during = engine.update(360_600);
    let texts: Vec<&str> = during.active.iter().map(|item| item.text.as_ref()).collect();
    assert!(texts.contains(&"tail-of-seg1"));
    assert!(texts.contains(&"next-in-seg2"));
    assert!(!texts.contains(&"missed-during-fetch"));
    assert_eq!(engine.pending.len(), 2);
}

#[test]
fn seamless_window_rollover_after_idle_uses_playback_clock_cutoff() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config);
    engine.advance(350_000);

    // 渲染线程空闲休眠到 362s 后新段才返回，应跳过 360~362s 的过时弹幕。
    engine.replace_window_preserving_active(
        vec![
            sample("stale-in-seg2", 361_000),
            sample("fresh-in-seg2", 362_500),
        ],
        362_000_000,
    );
    let after = engine.update(362_500);
    let texts: Vec<&str> = after.active.iter().map(|item| item.text.as_ref()).collect();
    assert!(texts.contains(&"fresh-in-seg2"));
    assert!(!texts.contains(&"stale-in-seg2"));
}

#[test]
fn expired_backlog_does_not_consume_activation_budget() {
    let mut config = EngineConfig::new(960.0, 240.0);
    config.text_worker.worker_threads = 0;
    config.max_candidates_per_advance = 2;
    let mut engine = HermesEngine::new(config);
    let mut items: Vec<Danmaku> = (0..50)
        .map(|index| sample(&format!("expired-{index}"), index * 100))
        .collect();
    items.push(sample("live-a", 10_000));
    items.push(sample("live-b", 10_050));
    engine.replace_window(items);

    let snapshot = engine.update(10_100);
    assert_eq!(snapshot.active.len(), 2);
    assert_eq!(snapshot.stats.activation_budget_deferrals, 0);
    assert!(!engine.has_due_activations());
}

#[test]
fn render_packet_snaps_vertical_and_static_horizontal_positions_to_integer_pixels() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.track_height_px = 39.0;
    config.text_worker.worker_threads = 0;
    let mut engine = HermesEngine::new(config);
    engine.enqueue(
        Danmaku::new(
            "top",
            0,
            4_000,
            TextMeasurement::new(0.0, 0.0),
            TextStyle::new(36.0),
        )
        .with_kind(DanmakuKind::Top),
    );
    engine.enqueue(Danmaku::new(
        "scroll",
        0,
        4_000,
        TextMeasurement::new(0.0, 0.0),
        TextStyle::new(36.0),
    ));

    engine.advance(100);
    let packet = engine.render_packet();
    assert_eq!(packet.instances.len(), 2);
    assert_eq!(packet.instances[0].pos_min, [445.0, 2.0]);
    assert_eq!(packet.instances[1].pos_min[1], 2.0);
    assert_ne!(packet.instances[1].pos_min[0].fract(), 0.0);
}

#[test]
fn prewarm_at_warms_upcoming_items_during_idle_gap_and_skips_expired() {
    let mut config = EngineConfig::new(960.0, 120.0);
    config.text_worker.worker_threads = 1;
    config.text_worker.prewarm_lookahead_ms = 4_000;
    let mut engine = HermesEngine::new(config);
    engine.replace_window(vec![sample("expired-gap", 10_000), sample("upcoming-burst", 40_000)]);
    engine.advance(0);
    assert_eq!(engine.stats().prewarmed_text_bitmaps, 0);

    for _ in 0..80 {
        engine.prewarm_at(37_000);
        if engine.stats().prewarmed_text_bitmaps > 0 {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    assert_eq!(engine.stats().prewarmed_text_bitmaps, 1);
    assert_eq!(engine.stats().active, 0);
    assert_eq!(engine.stats().advance_calls, 1);

    let snapshot = engine.update(40_000);
    assert_eq!(snapshot.active.len(), 1);
    assert_eq!(snapshot.active[0].text.as_ref(), "upcoming-burst");
    assert_eq!(snapshot.stats.prewarm_hits, 1);
    assert_eq!(snapshot.stats.synchronous_rasterizations, 0);
}

use crate::config::EngineConfig;
use hermes_text::{CachedText, TextCacheKey, TextMeasurement, TextStyle};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct DanmakuId(pub u64);

static NEXT_DANMAKU_ID: AtomicU64 = AtomicU64::new(1);

impl DanmakuId {
    pub fn new() -> Self {
        Self(NEXT_DANMAKU_ID.fetch_add(1, Ordering::Relaxed))
    }
}

impl Default for DanmakuId {
    fn default() -> Self {
        Self::new()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Timeline {
    pub start_time_ms: u64,
    pub duration_ms: u64,
}

impl Timeline {
    pub fn new(start_time_ms: u64, duration_ms: u64) -> Self {
        Self {
            start_time_ms,
            duration_ms: duration_ms.max(1),
        }
    }

    pub fn end_time_ms(&self) -> u64 {
        self.start_time_ms.saturating_add(self.duration_ms)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DanmakuKind {
    ScrollRl,
    ScrollLr,
    Top,
    Bottom,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Danmaku {
    pub id: DanmakuId,
    pub text: Arc<str>,
    pub timeline: Timeline,
    pub kind: DanmakuKind,
    pub priority: u8,
    pub style: TextStyle,
    pub measurement: TextMeasurement,
    pub cache_key: TextCacheKey,
}

impl Danmaku {
    pub fn new(
        text: impl Into<Arc<str>>,
        start_time_ms: u64,
        duration_ms: u64,
        measurement: TextMeasurement,
        style: TextStyle,
    ) -> Self {
        let text = text.into();
        let cache_key = TextCacheKey::from_arc(Arc::clone(&text), &style);
        Self {
            id: DanmakuId::new(),
            text,
            timeline: Timeline::new(start_time_ms, duration_ms),
            kind: DanmakuKind::ScrollRl,
            priority: 0,
            style,
            measurement,
            cache_key,
        }
    }

    pub fn speed_px_per_sec(&self, viewport_width_px: f32) -> f32 {
        let travel_distance = viewport_width_px + self.measurement.width_px;
        let duration_secs = self.timeline.duration_ms as f32 / 1000.0;
        travel_distance / duration_secs
    }

    pub fn with_kind(mut self, kind: DanmakuKind) -> Self {
        self.kind = kind;
        self
    }

    pub fn with_priority(mut self, priority: u8) -> Self {
        self.priority = priority;
        self
    }

    pub(crate) fn resolve_text(&self, config: &EngineConfig) -> Option<(TextStyle, TextCacheKey)> {
        if !config.has_text_style_override() {
            return None;
        }
        let mut style = self.style.clone();
        style.font_size_px = (style.font_size_px * config.text_scale).max(1.0);
        if config.stroke_scale <= 0.0 {
            style.stroke = None;
        } else if let Some(stroke) = &mut style.stroke {
            stroke.width_px *= config.text_scale * config.stroke_scale;
        }
        let key = TextCacheKey::from_arc(Arc::clone(&self.text), &style);
        Some((style, key))
    }
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct ActiveDanmaku {
    pub danmaku: Danmaku,
    pub lane: usize,
    pub lane_conflict: bool,
    pub spawn_time_ms: u64,
    pub speed_px_per_sec: f32,
    pub cached_text: CachedText,
}

impl ActiveDanmaku {
    pub fn new(
        danmaku: Danmaku,
        lane: usize,
        lane_conflict: bool,
        spawn_time_ms: u64,
        viewport_width_px: f32,
        cached_text: CachedText,
    ) -> Self {
        let speed_px_per_sec = danmaku.speed_px_per_sec(viewport_width_px);
        Self {
            danmaku,
            lane,
            lane_conflict,
            spawn_time_ms,
            speed_px_per_sec,
            cached_text,
        }
    }

    pub fn finished_at(&self, timestamp_ms: u64) -> bool {
        timestamp_ms >= self.danmaku.timeline.end_time_ms()
    }

    pub fn left_px_at_us(&self, timestamp_us: u64, viewport_width_px: f32) -> f32 {
        left_px_at_us(
            self.danmaku.kind,
            self.spawn_time_ms,
            self.speed_px_per_sec,
            self.danmaku.measurement.width_px,
            timestamp_us,
            viewport_width_px,
        )
    }
}

pub(crate) fn left_px_at_us(
    kind: DanmakuKind,
    spawn_time_ms: u64,
    speed_px_per_sec: f32,
    width_px: f32,
    timestamp_us: u64,
    viewport_width_px: f32,
) -> f32 {
    match kind {
        DanmakuKind::ScrollRl => {
            let spawn_us = spawn_time_ms.saturating_mul(1_000);
            let elapsed_secs = timestamp_us.saturating_sub(spawn_us) as f64 / 1_000_000.0;
            (f64::from(viewport_width_px) - f64::from(speed_px_per_sec) * elapsed_secs) as f32
        }
        DanmakuKind::ScrollLr => {
            let spawn_us = spawn_time_ms.saturating_mul(1_000);
            let elapsed_secs = timestamp_us.saturating_sub(spawn_us) as f64 / 1_000_000.0;
            (-f64::from(width_px) + f64::from(speed_px_per_sec) * elapsed_secs) as f32
        }
        DanmakuKind::Top | DanmakuKind::Bottom => (viewport_width_px - width_px).max(0.0) * 0.5,
    }
}

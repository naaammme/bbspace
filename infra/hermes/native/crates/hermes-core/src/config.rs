use crate::model::DanmakuKind;
use hermes_text::{AtlasConfig, TextEngineConfig};

const MAX_VIEWPORT_PX: f32 = 32_768.0;
const MAX_TRACKS: usize = 32_768;
const DEFAULT_MAX_ACTIVE_DANMAKU: usize = 512;
const MAX_ACTIVE_DANMAKU: usize = 1_024;
const MAX_CANDIDATES_PER_ADVANCE: usize = 128;

#[derive(Debug, Clone, PartialEq)]
pub struct TextWorkerConfig {
    pub worker_threads: usize,
    pub prewarm_lookahead_ms: u64,
    pub atlas: AtlasConfig,
    pub cache_capacity: usize,
}

impl Default for TextWorkerConfig {
    fn default() -> Self {
        let text = TextEngineConfig::default();
        Self {
            worker_threads: 2,
            prewarm_lookahead_ms: 4_000,
            atlas: text.atlas,
            cache_capacity: text.cache_capacity,
        }
    }
}

impl TextWorkerConfig {
    pub fn to_text_engine_config(&self) -> TextEngineConfig {
        TextEngineConfig {
            atlas: self.atlas.clone(),
            cache_capacity: self.cache_capacity,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct EngineConfig {
    pub viewport_width_px: f32,
    pub viewport_height_px: f32,
    pub track_height_px: f32,
    pub top_padding_px: f32,
    pub horizontal_gap_px: f32,
    pub bottom_padding_px: f32,
    /// Zero selects the default limit.
    pub max_active_danmaku: usize,
    pub prevent_overlap: bool,
    pub max_candidates_per_advance: usize,
    pub max_synchronous_rasterizations_per_advance: usize,
    pub opacity: f32,
    pub text_scale: f32,
    pub stroke_scale: f32,
    pub scroll_speed: f32,
    pub text_worker: TextWorkerConfig,
}

impl EngineConfig {
    pub fn new(viewport_width_px: f32, viewport_height_px: f32) -> Self {
        let mut config = Self {
            viewport_width_px,
            viewport_height_px,
            track_height_px: 48.0,
            top_padding_px: 0.0,
            horizontal_gap_px: 24.0,
            bottom_padding_px: 0.0,
            max_active_danmaku: DEFAULT_MAX_ACTIVE_DANMAKU,
            prevent_overlap: false,
            max_candidates_per_advance: MAX_CANDIDATES_PER_ADVANCE,
            max_synchronous_rasterizations_per_advance: MAX_CANDIDATES_PER_ADVANCE,
            opacity: 1.0,
            text_scale: 1.0,
            stroke_scale: 1.0,
            scroll_speed: 1.0,
            text_worker: TextWorkerConfig::default(),
        };
        config.normalize();
        config
    }

    pub fn track_count(&self) -> usize {
        self.track_count_with_bottom_padding(self.bottom_padding_px)
    }

    pub fn track_count_for_kind(&self, kind: DanmakuKind) -> usize {
        match kind {
            DanmakuKind::ScrollRl | DanmakuKind::ScrollLr => self.track_count(),
            DanmakuKind::Top | DanmakuKind::Bottom => self.track_count_with_bottom_padding(0.0),
        }
    }

    fn track_count_with_bottom_padding(&self, bottom_padding_px: f32) -> usize {
        let track_height = if self.track_height_px.is_finite() && self.track_height_px > 0.0 {
            self.track_height_px.min(MAX_VIEWPORT_PX)
        } else {
            48.0
        };
        let viewport_height =
            if self.viewport_height_px.is_finite() && self.viewport_height_px > 0.0 {
                self.viewport_height_px.min(MAX_VIEWPORT_PX)
            } else {
                track_height
            };
        let top = finite_nonnegative(self.top_padding_px).min(viewport_height);
        let bottom = finite_nonnegative(bottom_padding_px).min(viewport_height);
        let usable_height = (viewport_height - top - bottom).max(track_height);
        ((usable_height / track_height).floor() as usize).clamp(1, MAX_TRACKS)
    }

    pub fn lane_y(&self, lane: usize) -> f32 {
        self.top_padding_px + lane as f32 * self.track_height_px
    }

    pub(crate) fn has_text_style_override(&self) -> bool {
        self.text_scale != 1.0 || self.stroke_scale != 1.0
    }

    pub(crate) fn text_style_differs(&self, other: &Self) -> bool {
        self.text_scale != other.text_scale || self.stroke_scale != other.stroke_scale
    }

    pub(crate) fn scroll_duration_ms(&self, base_duration_ms: u64) -> u64 {
        if self.scroll_speed == 1.0 {
            return base_duration_ms;
        }
        ((base_duration_ms as f64 / f64::from(self.scroll_speed)) as u64).max(1)
    }

    pub(crate) fn normalize(&mut self) {
        self.viewport_width_px = finite_positive(self.viewport_width_px, 1.0).min(MAX_VIEWPORT_PX);
        self.viewport_height_px =
            finite_positive(self.viewport_height_px, 1.0).min(MAX_VIEWPORT_PX);
        self.track_height_px = finite_positive(self.track_height_px, 48.0).min(MAX_VIEWPORT_PX);
        self.top_padding_px = finite_nonnegative(self.top_padding_px).min(self.viewport_height_px);
        self.bottom_padding_px =
            finite_nonnegative(self.bottom_padding_px).min(self.viewport_height_px);
        self.horizontal_gap_px = finite_nonnegative(self.horizontal_gap_px).min(MAX_VIEWPORT_PX);
        self.opacity = if self.opacity.is_finite() {
            self.opacity.clamp(0.0, 1.0)
        } else {
            1.0
        };
        self.text_scale = finite_positive(self.text_scale, 1.0).clamp(0.1, 10.0);
        self.stroke_scale = if self.stroke_scale.is_finite() {
            self.stroke_scale.clamp(0.0, 10.0)
        } else {
            1.0
        };
        self.scroll_speed = finite_positive(self.scroll_speed, 1.0).clamp(0.01, 100.0);
        self.max_active_danmaku = if self.max_active_danmaku == 0 {
            DEFAULT_MAX_ACTIVE_DANMAKU
        } else {
            self.max_active_danmaku.min(MAX_ACTIVE_DANMAKU)
        };
        self.max_candidates_per_advance = self
            .max_candidates_per_advance
            .clamp(1, MAX_CANDIDATES_PER_ADVANCE);
        self.max_synchronous_rasterizations_per_advance = self
            .max_synchronous_rasterizations_per_advance
            .clamp(1, self.max_candidates_per_advance);
        self.text_worker.atlas.normalize();
    }
}

fn finite_positive(value: f32, fallback: f32) -> f32 {
    if value.is_finite() && value > 0.0 {
        value
    } else {
        fallback
    }
}

fn finite_nonnegative(value: f32) -> f32 {
    if value.is_finite() {
        value.max(0.0)
    } else {
        0.0
    }
}

impl Default for EngineConfig {
    fn default() -> Self {
        Self::new(1920.0, 1080.0)
    }
}

#[cfg(test)]
mod tests {
    use super::{EngineConfig, MAX_ACTIVE_DANMAKU};

    #[test]
    fn normalizes_non_finite_and_non_positive_render_values() {
        let mut config = EngineConfig::new(800.0, 600.0);
        config.track_height_px = 0.0;
        config.opacity = f32::NAN;
        config.text_scale = 0.0;
        config.stroke_scale = f32::NAN;
        config.scroll_speed = f32::INFINITY;
        config.normalize();

        assert_eq!(config.track_height_px, 48.0);
        assert_eq!(config.opacity, 1.0);
        assert_eq!(config.text_scale, 1.0);
        assert_eq!(config.stroke_scale, 1.0);
        assert_eq!(config.scroll_speed, 1.0);
        assert!(config.track_count() > 0);
    }

    #[test]
    fn track_count_stays_bounded_for_invalid_public_fields() {
        let mut config = EngineConfig::new(800.0, 600.0);
        config.viewport_height_px = f32::INFINITY;
        config.track_height_px = 0.0;
        config.top_padding_px = f32::NAN;

        assert_eq!(config.track_count(), 1);
    }

    #[test]
    fn rasterization_limit_cannot_exceed_candidate_limit() {
        let mut config = EngineConfig::new(800.0, 600.0);
        config.max_active_danmaku = usize::MAX;
        config.max_candidates_per_advance = 0;
        config.normalize();

        assert_eq!(config.max_active_danmaku, MAX_ACTIVE_DANMAKU);
        assert_eq!(config.max_candidates_per_advance, 1);
        assert_eq!(config.max_synchronous_rasterizations_per_advance, 1);
    }
}

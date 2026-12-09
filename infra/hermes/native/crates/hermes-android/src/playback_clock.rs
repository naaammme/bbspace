use std::time::{Duration, Instant};

const PHASE_DEADBAND_US: f64 = 20_000.0;
const LARGE_PHASE_US: f64 = 500_000.0;
const SNAP_FORWARD_PHASE_US: f64 = 2_000_000.0;
const MAX_PAUSE_FREEZE_BACK_US: u64 = 100_000;
const NORMAL_SLEW_RATIO: f64 = 0.04;
const CATCHUP_SLEW_RATIO: f64 = 0.125;

pub(crate) struct PlaybackClock {
    anchor: Instant,
    position_us: u64,
    last_frame_us: u64,
    phase_us: f64,
    speed: f64,
    pub(crate) playing: bool,
}

impl PlaybackClock {
    pub(crate) fn new(now: Instant) -> Self {
        Self {
            anchor: now,
            position_us: 0,
            last_frame_us: 0,
            phase_us: 0.0,
            speed: 1.0,
            playing: false,
        }
    }

    pub(crate) fn update(
        &mut self,
        now: Instant,
        media_us: Option<u64>,
        playing: bool,
        speed: f64,
    ) {
        let current = self.position(now);
        self.position_us = if self.playing && playing {
            current
        } else if self.playing
            && current.saturating_sub(self.last_frame_us) > MAX_PAUSE_FREEZE_BACK_US
        {
            // 静默休眠期间未渲染帧，last_frame_us 已过期；优先按媒体进度冻结，避免暂停回退或外推超前锁死。
            let freeze_us = media_us.unwrap_or(current).max(self.last_frame_us);
            self.last_frame_us = freeze_us;
            freeze_us
        } else {
            self.last_frame_us
        };
        self.anchor = now;
        self.phase_us = media_us.map_or(0.0, |us| {
            let diff = us as f64 - self.position_us as f64;
            if diff > SNAP_FORWARD_PHASE_US {
                self.position_us = us;
                self.last_frame_us = us;
                0.0
            } else if diff.abs() <= PHASE_DEADBAND_US {
                0.0
            } else {
                diff
            }
        });
        self.playing = playing;
        self.speed = speed;
    }

    pub(crate) fn seek(&mut self, now: Instant, position_us: u64) {
        self.anchor = now;
        self.position_us = position_us;
        self.last_frame_us = position_us;
        self.phase_us = 0.0;
    }

    pub(crate) fn position(&self, now: Instant) -> u64 {
        if !self.playing {
            return self.position_us.max(self.last_frame_us);
        }
        // 主线程同步时间戳可能略晚于渲染线程的 VSync 采样时刻，向后反推避免前跳与零步长停顿。
        if now < self.anchor {
            let back_us = self.anchor.duration_since(now).as_secs_f64() * self.speed * 1_000_000.0;
            return self
                .position_us
                .saturating_sub(back_us.round() as u64)
                .max(self.last_frame_us);
        }
        let travel_us = now.duration_since(self.anchor).as_secs_f64() * self.speed * 1_000_000.0;
        let slew_ratio = if self.phase_us.abs() > LARGE_PHASE_US {
            CATCHUP_SLEW_RATIO
        } else {
            NORMAL_SLEW_RATIO
        };
        let slew_limit = travel_us * slew_ratio;
        let delta_us = (travel_us + self.phase_us.clamp(-slew_limit, slew_limit))
            .round()
            .max(0.0) as u64;
        self.position_us
            .saturating_add(delta_us)
            .max(self.last_frame_us)
    }

    pub(crate) fn frame(&mut self, now: Instant) -> u64 {
        self.last_frame_us = self.position(now);
        self.last_frame_us
    }

    #[cfg(target_os = "android")]
    pub(crate) fn wait_for(&self, now: Instant, target_ms: u64) -> Duration {
        let distance_us = target_ms
            .saturating_mul(1_000)
            .saturating_sub(self.position(now));
        Duration::from_micros((distance_us as f64 / self.speed).ceil() as u64)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pause_and_resume_preserve_last_frame_even_if_media_clock_moves() {
        let start = Instant::now();
        let mut clock = PlaybackClock::new(start);
        clock.seek(start, 1_000_000);
        clock.update(start, Some(1_000_000), true, 1.0);
        let frame = start + Duration::from_millis(100);
        assert_eq!(clock.frame(frame), 1_100_000);
        clock.update(
            frame + Duration::from_millis(15),
            Some(1_160_000),
            false,
            1.0,
        );
        let resume = frame + Duration::from_secs(2);
        assert_eq!(clock.frame(resume), 1_100_000);
        clock.update(resume, Some(1_160_000), true, 1.0);
        assert_eq!(clock.frame(resume), 1_100_000);
        assert!(clock.frame(resume + Duration::from_millis(16)) <= 1_118_000);
    }

    #[test]
    fn applies_new_speed_at_the_transition_and_only_seek_can_rewind() {
        let start = Instant::now();
        let mut clock = PlaybackClock::new(start);
        clock.update(start, None, true, 1.0);
        let change = start + Duration::from_millis(100);
        clock.update(change, None, true, 2.0);
        assert_eq!(clock.frame(change), 100_000);
        assert_eq!(clock.frame(change + Duration::from_millis(20)), 140_000);
        let seek = change + Duration::from_millis(40);
        clock.seek(seek, 25_000);
        assert_eq!(clock.frame(seek), 25_000);
    }

    #[test]
    fn frame_slightly_before_sync_anchor_keeps_uniform_step() {
        let start = Instant::now();
        let mut clock = PlaybackClock::new(start);
        clock.update(start, Some(0), true, 1.0);
        assert_eq!(clock.frame(start + Duration::from_millis(16)), 16_000);
        // 主线程在 t=36ms 发来同步，而渲染线程随后处理的是 t=32ms 的 VSync 帧。
        clock.update(start + Duration::from_millis(36), Some(36_000), true, 1.0);
        assert_eq!(clock.frame(start + Duration::from_millis(32)), 32_000);
        assert_eq!(clock.frame(start + Duration::from_millis(48)), 48_000);
    }

    #[test]
    fn small_sync_phase_jitter_within_deadband_does_not_perturb_speed() {
        let start = Instant::now();
        let mut clock = PlaybackClock::new(start);
        clock.update(start, Some(0), true, 1.0);
        let sync_at = start + Duration::from_millis(1_000);
        clock.update(sync_at, Some(1_015_000), true, 1.0);
        assert_eq!(clock.frame(sync_at + Duration::from_millis(16)), 1_016_000);
    }

    #[test]
    fn pause_after_idle_gap_does_not_rewind_to_stale_last_frame() {
        let start = Instant::now();
        let mut clock = PlaybackClock::new(start);
        clock.seek(start, 10_000_000);
        clock.update(start, Some(10_000_000), true, 1.0);

        let pause_at = start + Duration::from_secs(20);
        clock.update(pause_at, Some(30_000_000), false, 1.0);
        assert_eq!(clock.position(pause_at), 30_000_000);

        let resume_at = pause_at + Duration::from_secs(5);
        clock.update(resume_at, Some(30_000_000), true, 1.0);
        assert_eq!(clock.frame(resume_at), 30_000_000);
    }

    #[test]
    fn large_forward_media_jump_snaps_instead_of_slow_slew() {
        let start = Instant::now();
        let mut clock = PlaybackClock::new(start);
        clock.update(start, Some(0), true, 1.0);
        let jump_at = start + Duration::from_secs(1);
        clock.update(jump_at, Some(15_000_000), true, 1.0);
        assert_eq!(clock.frame(jump_at), 15_000_000);
    }

    #[test]
    fn pause_after_stall_with_lagging_media_does_not_rewind_last_frame() {
        let start = Instant::now();
        let mut clock = PlaybackClock::new(start);
        clock.seek(start, 10_000_000);
        clock.update(start, Some(10_000_000), true, 1.0);
        let rendered_at = start + Duration::from_millis(100);
        assert_eq!(clock.frame(rendered_at), 10_100_000);

        let pause_at = rendered_at + Duration::from_millis(200);
        clock.update(pause_at, Some(10_050_000), false, 1.0);
        assert_eq!(clock.position(pause_at), 10_100_000);
        assert_eq!(clock.frame(pause_at), 10_100_000);
    }
}

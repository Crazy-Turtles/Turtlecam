//! Conservative qualification for continuous capture, independent of the UI.
#[derive(Debug, Clone, Copy)]
pub struct Stream {
    pub row_bytes: u32,
    pub rows: u32,
    pub fps: u32,
    pub min_frame_ns: Option<u64>,
}
impl Stream {
    pub fn bytes_per_second(self) -> Option<u64> {
        let bytes = u64::from(self.row_bytes)
            .checked_mul(self.rows.into())?
            .checked_mul(self.fps.into())?;
        (bytes > 0).then_some(bytes)
    }
    pub fn fits(self, sustained_write_bps: u64) -> bool {
        let Some(bytes) = self.bytes_per_second() else {
            return false;
        };
        // Allow a 1 us rounding difference on integer frame periods.
        let frame_budget = 1_000_000_000 / u64::from(self.fps) + 1_000;
        self.min_frame_ns
            .is_some_and(|ns| ns > 0 && ns <= frame_budget)
            && u128::from(bytes) * 5 <= u128::from(sustained_write_bps) * 4
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Qualification {
    Advertised,
    Verified,
    Sustained,
}
pub struct Trial {
    pub duration_ms: u64,
    pub frames: u64,
    pub lost: u64,
    pub monotonic: bool,
    pub playable: bool,
    pub max_drift_us: Option<u64>,
    pub bounded_memory: bool,
}
/// Supply trials for one exact device, lens, stream set and storage target.
pub fn qualify(fps: u32, audio: bool, runs: &[Trial]) -> Qualification {
    use Qualification::*;
    if fps == 0 || !runs.iter().any(|r| r.frames > 0 && r.playable) {
        return Advertised;
    }
    if runs.len() < 3 {
        return Verified;
    }
    let pass = runs.iter().rev().take(3).all(|r| {
        let expected = u128::from(r.duration_ms) * u128::from(fps);
        r.duration_ms >= 1_800_000
            && r.lost == 0
            && r.monotonic
            && r.playable
            && r.bounded_memory
            && (u128::from(r.frames) * 1000).abs_diff(expected) <= 1000
            && (!audio
                || r.max_drift_us
                    .is_some_and(|d| u128::from(d) * u128::from(fps) < 1_000_000))
    });
    if pass {
        Sustained
    } else {
        Verified
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn raw12() {
        let mut s = Stream {
            row_bytes: 5760,
            rows: 2160,
            fps: 30,
            min_frame_ns: Some(33_333_334),
        };
        assert_eq!(s.bytes_per_second(), Some(373_248_000));
        assert!(!s.fits(400_000_000));
        assert!(s.fits(500_000_000));
        s.fps = 60;
        assert!(!s.fits(1_000_000_000));
        s.fps = 0;
        assert!(!s.fits(u64::MAX));
    }
    #[test]
    fn unknown_and_overflow() {
        let s = Stream {
            row_bytes: u32::MAX,
            rows: u32::MAX,
            fps: 24,
            min_frame_ns: None,
        };
        assert_eq!(s.bytes_per_second(), None);
        assert!(!s.fits(u64::MAX));
    }
    #[test]
    fn qualification() {
        use Qualification::*;
        let mut runs = Vec::new();
        assert_eq!(qualify(30, true, &runs), Advertised);
        for _ in 0..3 {
            runs.push(Trial {
                duration_ms: 1_800_000,
                frames: 54_000,
                lost: 0,
                monotonic: true,
                playable: true,
                max_drift_us: Some(200),
                bounded_memory: true,
            });
        }
        assert_eq!(qualify(30, true, &runs[..2]), Verified);
        assert_eq!(qualify(30, true, &runs), Sustained);
        runs[2].max_drift_us = Some(33_334);
        assert_eq!(qualify(30, true, &runs), Verified);
        assert_eq!(qualify(30, false, &runs), Sustained);
        runs[2].lost = 1;
        assert_eq!(qualify(30, false, &runs), Verified);
    }
}

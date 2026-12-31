//! TurtleCore recording policy.
pub mod profile;
pub mod transfer;
pub mod raw;

/// Return the next supported preset, wrapping back to the smallest.
pub fn step(presets: &[u32], current: u32, min: u32, max: u32) -> Option<u32> {
    if min == 0 || min > max {
        return None;
    }
    let allowed = presets.iter().copied().filter(|v| (min..=max).contains(v));
    allowed
        .clone()
        .find(|&v| v > current)
        .or_else(|| allowed.into_iter().next())
        .or(Some(min))
}

#[test]
fn presets_respect_hardware() {
    let choices = [50, 100, 200, 400, 800];
    assert_eq!(step(&choices, 200, 100, 400), Some(400));
    assert_eq!(step(&choices, 400, 100, 400), Some(100));
    assert_eq!(step(&choices, 400, 0, 0), None);
}
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub enum Phase {
    Raw,
    #[default]
    Opening,
    Ready,
    Starting,
    Recording,
    Saving,
    Saved,
    Error,
    Denied,
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Command {
    Record = 1,
    Stop = 2,
    Retry = 3,
}
#[derive(Default)]
pub struct Engine {
    pub phase: Phase,
    sequence: u32,
    started_ms: Option<u64>,
}
impl Engine {
    pub fn press(&mut self) -> Option<Command> {
        use Phase::*;
        let (next, action) = match self.phase {
            Ready | Saved => (Starting, Command::Record),
            Recording => (Saving, Command::Stop),
            Error | Denied => (Opening, Command::Retry),
            _ => return None,
        };
        self.phase = next;
        Some(action)
    }
    // Adapter atomically publishes a sequence and phase in one word.
    pub fn observe(&mut self, word: u32, now_ms: u64) {
        let sequence = word >> 8;
        if sequence <= self.sequence {
            return;
        }
        self.sequence = sequence;
        use Phase::*;
        self.phase = match word & 255 {
            0 => Opening,
            1 => Ready,
            2 => Starting,
            3 => Recording,
            4 => Saving,
            5 => Saved,
            7 => Denied,
            8 => Raw,
            _ => Error,
        };
        if self.phase == Recording {
            self.started_ms = Some(now_ms)
        } else if self.phase != Saving {
            self.started_ms = None
        }
    }
    pub fn elapsed(&self, now_ms: u64) -> u64 {
        self.started_ms
            .map_or(0, |t| now_ms.saturating_sub(t) / 1000)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn refused_start_returns_to_ready() {
        let mut engine = Engine::default();
        engine.observe(257, 0);
        assert_eq!(engine.press(), Some(Command::Record));
        assert_eq!(engine.phase, Phase::Starting);
        engine.observe(257, 1);
        assert_eq!(engine.phase, Phase::Starting);
        engine.observe(513, 2);
        assert_eq!(engine.phase, Phase::Ready);
        assert_eq!(engine.press(), Some(Command::Record));
    }

    #[test]
    fn take() {
        let mut e = Engine::default();
        assert_eq!(e.press(), None);
        e.observe(257, 0);
        assert_eq!(e.press(), Some(Command::Record));
        e.observe(257, 10);
        assert_eq!(e.press(), None);
        e.observe(515, 500);
        assert_eq!(e.elapsed(2500), 2);
        assert_eq!(e.press(), Some(Command::Stop));
        assert_eq!(e.press(), None);
        e.observe(773, 3000);
        assert_eq!(e.phase, Phase::Saved);
        assert_eq!(e.elapsed(4000), 0);
    }
    #[test]
    fn interruption() {
        let mut e = Engine::default();
        e.observe(515, 0);
        e.observe(774, 100);
        e.observe(515, 300);
        assert_eq!(e.phase, Phase::Error);
        assert_eq!(e.press(), Some(Command::Retry));
    }
    #[test]
    fn permission() {
        let mut e = Engine::default();
        e.observe(263, 0);
        assert_eq!(e.phase, Phase::Denied);
        assert_eq!(e.press(), Some(Command::Retry));
        assert_eq!(e.press(), None);
    }
}

/// One damped exposure adjustment for an ISP display-luma measurement.
/// The caller supplies ISO or microseconds and enforces the matching limits.
pub fn priority_exposure(value:i32, luma:f32, ev:f32, elapsed_ms:i32) -> i32 {
    if !luma.is_finite() || elapsed_ms <= 0 { return value; }
    let error = (0.42 / luma.max(0.01)).log2() * 2.0 + ev;
    if error.abs() < 0.10 {return value;}
    let limit = (elapsed_ms.min(400) as f32 * 0.002).max(0.01);
    (value as f32 * (error * 0.32).clamp(-limit, limit).exp2()).round() as i32
}

#[test]
fn priority_is_damped() {
    assert_eq!(priority_exposure(400,0.42,0.0,150),400);
    assert_eq!(priority_exposure(400,f32::NAN,0.0,150),400);
    assert!((401..=493).contains(&priority_exposure(400,0.01,0.0,150)));
    assert!(priority_exposure(400,0.9,0.0,150)<400);
    assert!(priority_exposure(400,0.42,1.0,150)>400);
}

/// Incremental high-pass trajectory for gyro stabilization, in radians.
/// Input spans ordered sensor samples in one exposure interval.
pub fn gyro_step(state:&mut [f32;3], samples:&[[f32;4]], smoothing:f32, pan:i32){
 for &[dt,x,y,z] in samples {
   if !(0.0..=0.1).contains(&dt) || ![x,y,z].iter().all(|v|v.is_finite()){
     *state=[0.;3];continue;
   }
   let speed=(x*x+y*y+z*z).sqrt();
   let tau=match pan{
     1=>30.0,
     2=>smoothing*0.25,
     _=>smoothing/(1.0+(speed-0.15).max(0.0)*5.0)
   };
   let decay=(-dt/tau.max(0.01)).exp();
   for (offset,rate) in state.iter_mut().zip([x,y,z]){
     *offset=(*offset*decay+rate*dt).clamp(-0.25,0.25);
   }
 }
}

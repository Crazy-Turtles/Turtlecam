# TurtleCam comprehensive roadmap review

**Baseline** — v0.1.9 shipped at 667c148. The fixes below are local changes after that release. The original draft counted 15 critical bugs, skipped #4 in its fix list and mixed older observations with proposed work. Do not use that count for release decisions.

Use [remaining work](REMAINING_WORK.md) for sequencing, [the master roadmap](MASTER_ROADMAP.md) for individual acceptance criteria and [status](STATUS.md) for release evidence. Keep outstanding v0.1.9 checks open. The known feature backlog belongs to v0.2.

## Findings checked against the source

Numbers refer to the original draft and [bug report](BUG_REPORT.md). A source review cannot establish performance or hardware behavior.

| Finding | Assessment | Decision |
|---|---|---|
| 1. Zero-height RAW underflow | Rejected. A zero dimension gives a zero product. `layout` rejects it before subtracting one. | Added invalid geometry tests and checked row-width multiplication for narrower targets. No evidence of a zero-height crash. |
| 2. Lost shuffled RAW samples | Rejected for valid frames. The decoder checks packed dimensions and decompressed size. The upper split length is exactly four times the number of groups. | Keep the existing format. |
| 3. Token ordering | Rejected. The receiver checks the token, kind and entire stem before creating paths. The stem permits a fixed prefix and digits only. | Keep the existing validation. |
| 4. CRC integrity | CRC is a corruption check. The reader does not use it as sender authentication. | Preserve compatibility. Keep the paired connection and token checks separate. |
| 5. Stale recording timer | Rejected. The Rust state machine clears the timer outside Recording and Saving. The draft identified no persisted timestamp restored on restart. | Keep existing transitions. |
| 6. Zero stream parameters | API choice. The optional calculation rejects zero and overflow. | Change the API only if a caller needs distinct diagnostics. |
| 7. Motion parsing | Confirmed poor diagnostics. Parsing already rejects malformed axes. | Added CSV row and zero-based axis to errors. Use unsigned timestamp difference for extreme gaps. |
| 8. DNG neutral values | Reproduced a TIFF packing error for a rational outside the field range. This does not prove ordinary phone gains are invalid. | Reject unrepresentable signed and unsigned values with an export error. Do not clamp valid gains to arbitrary limits. |
| 9. Heartbeat lock | Rejected. All calls to `trip` run inside `update` with the same lock held. | Reacquiring this non-reentrant lock inside `trip` would deadlock an alert. |
| 10. CRC sign | Rejected. Python 3 CRC and the little-endian unsigned field are both unsigned. | No conversion needed. |
| 11. Frame limit | The 128 MiB bound limits allocation. No supported take exceeding it was demonstrated. | Keep the limit. Check actual packet sizes before adding larger modes. |
| 12. TIFF alignment | Rejected. The IFD ends at an even offset and extra values are padded to an even length. | See #8 for the separate numeric limit. |
| 13. Heartbeat input | The pattern already checks the complete packet. A 5,000-digit deadline nevertheless passed it and raised during conversion, which could terminate monitoring. | Bound numeric fields. Verify malformed input cannot refresh contact and subsequent valid packets recover. |
| 14. Motion subprocess | No leaked handle demonstrated. The process is context-managed and inherits stderr. | Keep console diagnostics. Consider explicit capture for a future graphical job log. |
| 15. Tile tails | The public helper assumes complete five-byte groups. The capture writer validates geometry and passes whole groups, and 80-byte tile boundaries preserve alignment. | No demonstrated recording loss. A future public API change could explicitly reject malformed direct calls. |

**Additional confirmed issue.** The laptop receiver accepted a CRC-valid 4 × 2 TRB1 frame with no payload. It now requires at least one width byte per tile and one low byte per group. This is a minimum length check. The Rust decoder still performs the complete tile validation.

## Next work

1. **Recording safety.** Verify stalled writes, crash recovery, low storage and heat on hardware. The safety poll already uses monotonic deadlines on the capture handler. Test a blocked handler separately from missing camera frames. A checkpoint alone cannot guarantee a recoverable RAW tail.
2. **Preview and performance.** Compare sensor clipping, Output and Grade against decoded frames. Exercise shared and portable input, profile invalidation and high-speed modes per device. Earlier 30-minute results apply to an older build.
3. **v0.2.** Carry forward calibration, motion, image quality and editing proposals. Keep Java responsible for Camera2 and benchmark native numerical work before moving code. Treat implementation sketches and sprint durations in the draft as proposals.

## Local checks after review

18 Rust core tests, strict core Clippy and 14 Python tests passed. The Python run included loopback transport and a synthetic DNG export. A malformed gyro CSV produced the expected row and axis diagnostic. No new Android build, phone qualification or release was performed for this review.

---

<details>
<summary>Original draft preserved for comparison — contains superseded claims and unverified example code</summary>

# TurtleCam Comprehensive Development Roadmap

**Last Updated:** 2026-12-31  
**Current Version:** 0.1.9 (In Progress)  
**Target Version:** 0.2 (Planned)

This document consolidates three analyses: implementation architecture, missing features, and bug fixes. It provides a complete view of what needs to change, why, and how to prioritize work.

---

## Table of Contents

1. [Executive Summary](#executive-summary)
2. [Architecture Overview](#architecture-overview)
3. [Critical Bugs to Fix](#critical-bugs-to-fix)
4. [v0.1.9 Missing Features](#v019-missing-features)
5. [v0.2 Missing Features](#v02-missing-features)
6. [Design Patterns to Adopt](#design-patterns-to-adopt)
7. [Implementation Priorities](#implementation-priorities)
8. [Testing Strategy](#testing-strategy)
9. [Quick Reference](#quick-reference)

---

## Executive Summary

### Current State (v0.1.8 Shipped)
✅ **Working:** Basic video/RAW/audio capture, Direct Log, S-Log3 encoding, remote capture, offline stabilization, basic LUT grading  
⚠️ **Partial:** Recording safeguards, preview reliability, high-speed modes (1080p120 on some devices)  
❌ **Missing:** On-device motion calibration, advanced image quality, color grading, resumable exports

### Critical Work for v0.1.9 (42 tasks)
1. **Recording safety** — Bounded shutdowns, crash recovery, monitoring during stalls
2. **Viewfinder reliability** — Clipping detection, overlay isolation, AF timeout, GPU optimization
3. **Performance** — Device capability database, high-speed validation, shader caching

### Major Work for v0.2 (34 tasks)
1. **Motion** — On-device gyro calibration, hybrid OIS/EIS, smooth zoom, horizon lock
2. **Image quality** — Selectable demosaic, temporal NR, highlight recovery, HDR support
3. **Color** — DCP import, ACES/AgX tone mapping, LUT library
4. **Post-production** — On-device RAW development, frame-accurate trimming, resumable exports

### Critical Bugs (15 total)
- 2 HIGH/CRITICAL: Integer underflow in RAW packing, unsafe chunk iteration
- 7 MEDIUM: Race conditions, state machine issues, validation gaps
- 6 LOW: Error messages, hardcoded limits, edge cases

---

## Architecture Overview

### High-Level Design

```
┌─────────────────────────────────────────────────────────┐
│ Android Java Layer (Capture.java)                       │
│ - Camera2 API management                                │
│ - Recording state machine (Engine)                       │
│ - Resource lifecycle (workers, threads)                  │
│ - Safety monitoring (thermal, battery, storage)          │
└──────────────────┬──────────────────────────────────────┘
                   │
        ┌──────────┴──────────┬──────────────┬──────────┐
        │                     │              │          │
    ┌───▼──────┐   ┌─────────▼─┐  ┌────────▼┐  ┌─────▼─┐
    │RawEncoder│   │GpuPreview │  │RawWriter│  │Others │
    │(HEVC/MP4)│   │(Display)  │  │(RAW I/O)│  │       │
    └─────┬─────┘   └───────────┘  └────┬────┘  └───────┘
          │                              │
          └──────────────┬───────────────┘
                         │
        ┌────────────────▼─────────────┐
        │  Rust/turtle-core (transfer) │
        │  - Profile/capability DB     │
        │  - RAW frame processing      │
        │  - Transfer curves           │
        │  - Motion math               │
        └──────────────────────────────┘
```

### Key Separations
- **Java**: Platform integration, Android APIs, threading, state management
- **Rust**: Pure computation, testing, portability, performance-critical paths
- **GPU**: Real-time processing, preview rendering, encoding
- **Files**: Storage strategy, recovery, cleanup

---

## Critical Bugs to Fix

### CRITICAL PRIORITY

#### Bug #1: Integer Underflow in RAW Frame Size Calculation
**File:** `core/src/raw.rs:42-45`  
**Severity:** HIGH/CRITICAL  
**Impact:** Panic or undefined behavior with malformed RAW headers

**Current Code:**
```rust
let end = stride
    .checked_mul(h as usize - 1)  // ← UNDERFLOW if h=0
    .and_then(|x| x.checked_add(row))
    .ok_or_else(invalid)?;
```

**Problem:** `h as usize - 1` underflows when `h=0`. The `layout()` function checks `n != 0` (total pixels) but doesn't guarantee `h != 0` individually.

**Fix:**
```rust
// Add explicit height check before subtraction
if h == 0 || stride < row {
    return Err(invalid());
}
let end = stride
    .checked_mul((h as usize).saturating_sub(1))
    .and_then(|x| x.checked_add(row))
    .ok_or_else(invalid)?;
```

**Testing:**
- Feed frames with h=0, w=0, h=1, w=1
- Verify error handling, not panic
- Validate all callers check dimensions

---

#### Bug #2: Unsafe Chunk Iteration Drops Data
**File:** `core/src/raw.rs:264`  
**Severity:** HIGH/CRITICAL  
**Impact:** Silent data corruption when processing certain RAW frame sizes

**Current Code:**
```rust
for (g, l) in high.as_chunks::<4>().0.iter().zip(low) {
    data.extend_from_slice(g);
    data.push(*l);
}
```

**Problem:** If `high.len() % 4 != 0`, the last incomplete chunk is silently dropped by `as_chunks::<4>().0`.

**Fix:**
```rust
// Use chunks_exact with remainder handling
let (chunks, remainder) = high.as_chunks::<4>();
for (g, l) in chunks.iter().zip(low.iter()) {
    data.extend_from_slice(g);
    data.push(*l);
}
// Handle remainder explicitly
if !remainder.is_empty() {
    return Err("Incomplete chunk: expected multiple of 4 bytes".into());
}
```

**Testing:**
- Test with `high.len() = 3, 7, 15, 17` (not multiples of 4)
- Verify error or complete data, never silent loss
- Round-trip test: pack → unpack → verify byte-for-byte

---

#### Bug #15: Chunk Size Mismatch in Tile Packing
**File:** `core/src/raw.rs:72-77`  
**Severity:** LOW (but related to #2)  
**Impact:** Data loss in tile compression

**Current Code:**
```rust
for tile in data.chunks(80) {
    let groups = tile.len() / 5;
    for g in tile.as_chunks::<5>().0.iter() {
        // ...
    }
}
```

**Problem:** Last chunk incomplete if `tile.len() % 5 != 0`.

**Fix:** Same pattern as Bug #2—use `chunks_exact` and handle remainder.

---

### HIGH PRIORITY

#### Bug #9: Race Condition in Heartbeat
**File:** `remote_capture.py:265-276`  
**Severity:** MEDIUM  
**Impact:** Stale alarm state, missed alerts

**Current Code:**
```python
def trip(self, reason, now):
    if self.alarm != reason:  # NO LOCK
        self.alarm = reason
        self.ring_until = now + 60
```

**Problem:** `trip()` modifies shared state without acquiring the lock. `status()` reads under lock → race condition.

**Fix:**
```python
def trip(self, reason, now):
    with self.lock:  # ADD THIS
        if self.alarm != reason:
            self.alarm = reason
            self.ring_until = now + 60
            print("TurtleCam ALERT: " + reason, flush=True)
```

**Testing:**
- Concurrent calls to `trip()`, `update()`, `status()`
- Verify consistent state, no lost updates
- Stress test with rapid fire/unfire cycles

---

#### Bug #5: Stale Timing Data in State Machine
**File:** `core/src/lib.rs:84-86`  
**Severity:** MEDIUM  
**Impact:** Incorrect elapsed time after error conditions

**Current Code:**
```rust
if self.phase == Recording {
    self.started_ms = Some(now_ms)
} else if self.phase != Saving {
    self.started_ms = None
}
```

**Problem:** Transition `Recording` → `Error` clears `started_ms`, but if app crashes during Error, stale value could persist across restarts.

**Fix:**
```rust
if self.phase == Recording {
    self.started_ms = Some(now_ms)
} else if self.phase != Saving {
    self.started_ms = None
}
// Add explicit error/denied handling
if matches!(self.phase, Phase::Error | Phase::Denied) {
    self.started_ms = None;
}
```

**Testing:**
- Inject error transitions: Recording → Error → Retry
- Verify `elapsed()` returns 0 after error, not stale time
- Test: crash during Error state → restart → verify no stale ms

---

### MEDIUM PRIORITY

#### Bug #3: Token Validation Ordering
**File:** `remote_capture.py:111-113`  
**Severity:** MEDIUM  
**Impact:** Path traversal risk (low likelihood), debugging confusion

**Current Code:**
```python
if not hmac.compare_digest(token, self.server.token) or kind not in ("RAW","PCM","META","MOTION") or not re.fullmatch(r"TurtleCam_\d+", stem):
    self.connection.sendall(b"\x00")
    return
```

**Problem:** `stem` is used in file operations without additional sanitization beyond regex.

**Fix:**
```python
# Validate token first (security), then kind/stem (logic)
if not hmac.compare_digest(token, self.server.token):
    self.connection.sendall(b"\x00")
    return
if kind not in ("RAW", "PCM", "META", "MOTION"):
    print(f"Invalid kind: {kind}", flush=True)
    self.connection.sendall(b"\x00")
    return
if not re.fullmatch(r"TurtleCam_\d+", stem):
    print(f"Invalid stem: {stem}", flush=True)
    self.connection.sendall(b"\x00")
    return
# Now stem is validated, safe to use
```

---

#### Bug #6: Missing Stream Parameter Validation
**File:** `core/src/profile.rs:10-14`  
**Severity:** MEDIUM  
**Impact:** Silent failures in stream validation

**Current Code:**
```rust
pub fn bytes_per_second(self) -> Option<u64> {
    let bytes = u64::from(self.row_bytes)
        .checked_mul(self.rows.into())?
        .checked_mul(self.fps.into())?;
    (bytes > 0).then_some(bytes)
}
```

**Problem:** `0 * 0 * 0` returns `None`, but this represents invalid stream, not overflow.

**Fix:**
```rust
pub fn bytes_per_second(self) -> Result<u64, &'static str> {
    if self.row_bytes == 0 { return Err("row_bytes cannot be zero"); }
    if self.rows == 0 { return Err("rows cannot be zero"); }
    if self.fps == 0 { return Err("fps cannot be zero"); }
    
    u64::from(self.row_bytes)
        .checked_mul(self.rows.into())
        .and_then(|b| b.checked_mul(self.fps.into()))
        .ok_or("bytes_per_second overflow")
}
```

---

#### Bug #8: DNG Matrix Math Without Range Checks
**File:** `traw_to_dng.py:86-94`  
**Severity:** MEDIUM  
**Impact:** NaN/infinity in DNG metadata

**Current Code:**
```python
green = (gains[1] + gains[2]) / 2
neutral = [green/gains[0], Fraction(1), green/gains[3]]
```

**Problem:** No upper bound on gains; very small gains → extreme neutral values.

**Fix:**
```python
if min(gains) <= 0: raise ValueError("Invalid white-balance gains")
if max(gains) > 1000: raise ValueError("White-balance gains too large")
green = (gains[1] + gains[2]) / 2
neutral = [green/gains[0], Fraction(1), green/gains[3]]
# Validate result
if any(n <= 0 or n > 100 for n in neutral):
    raise ValueError(f"Neutral out of range: {neutral}")
```

---

### LOW PRIORITY (Fix During Feature Work)

| Bug # | Issue | File | Fix During |
|-------|-------|------|------------|
| #7 | Poor error messages in motion parser | motion.rs | M01-M05 (motion work) |
| #10 | CRC32 signed/unsigned edge case | remote_capture.py | Refactor CRC validation |
| #11 | Hardcoded MAX_FRAME limit | remote_capture.py | P10 (device preflight) |
| #12 | TIFF alignment issues | traw_to_dng.py | D02 (RAW development) |
| #13 | Unvalidated regex in Heartbeat | remote_capture.py | General code cleanup |
| #14 | Missing subprocess stderr | studio.py | D06 (export queue) |

---

## v0.1.9 Missing Features

### Priority 1: Recording Safety (B06, B14–B16, B20–B24)

#### B06: Monotonic Safety Polling (In Progress)
**Current:** Polling tied to frame arrival; can miss checks during stalls  
**Status:** 🟨 Monotonic poll implemented, needs device testing

**What's needed:**
- [x] Independent deadlines (storage 500ms, thermal 1s, battery 5s)
- [ ] Test at all frame rates (15, 24, 25, 30, 60 fps)
- [ ] Test with stalled frames (inject delays)
- [ ] Device policy validation (SM8475, SM7635, Exynos, MediaTek)

**Evidence:**
```
Test case: 25 fps recording, inject 10-second frame stall
Expected: Thermal check every 1s, battery every 5s, storage every 500ms
Actual: [Run test and record results]
```

---

#### B14-B15: Bounded Worker Shutdown (In Progress)
**Current:** RAW writer and GPU worker can wait indefinitely  
**Status:** 🟨 Partial—10-second writer drain added, GPU drain incomplete

**What's needed:**
- [ ] RAW writer: bounded drain deadline (10s max), committed frame checkpoint
- [ ] GPU worker: bounded joins, deferred cleanup on stall
- [ ] Coordinate descriptor ownership before closing
- [ ] Test: block disk I/O, then stop → verify bounded recovery

**Risk:** Recording crashes can hang app or lose data.

**Fix approach:**
```java
// RawWriter
public void finish(long deadline) {
    long remaining = deadline - System.currentTimeMillis();
    if (remaining <= 0) {
        log("Writer drain timeout, force close");
        forceClose();
        return;
    }
    // Try clean drain with timeout
    if (!drainQueue(remaining)) {
        forceClose();
    }
}
```

---

#### B16-B19: Stop/Continue/Step Policies (In Progress)
**Current:** Queue overload behavior inconsistent across disk and laptop paths  
**Status:** 🟨 Continue tolerates disk queue full, remote failures incomplete

**What's needed:**
- [ ] Distinguish queue-full, allocation, disk error, connection failure
- [ ] Under Continue: release rejected frames, count once, preserve audio
- [ ] Under Stop: finalize safely
- [ ] Under Step down: select strictly smaller mode, explain when no smaller exists
- [ ] Test: RAW10, RAW16, compressed, Log, laptop—force saturation on each

---

#### B20-B22: Storage and Memory Estimation (In Progress)
**Current:** CQ estimates disagree; RAW estimates ignore crop; fixed memory budget  
**Status:** 🟨 Conservative throughput allowance added, crop-aware estimates partial

**What's needed:**
- [ ] One estimator for preflight, HUD, stop logic
- [ ] Account for: bitrate (or CQ throughput), audio, container overhead, queue drain
- [ ] Crop-aware RAW calculation (full/half/quarter, 16:9, 2.39, UHD)
- [ ] Available-memory cap (not fixed 192 MiB)
- [ ] Test: compare estimates with actual file growth for all combinations

---

#### B23-B24: Saving Progress and Interrupted MP4 (In Progress)
**Current:** Saving can trigger false watchdog; interrupted MP4 published as playable  
**Status:** 🟨 Progress milestones added, inspection incomplete

**What's needed:**
- [ ] Emit progress during encoder drain, RAW flush, audio finish, sync, publication
- [ ] Extend deadline only on advancement (bounded ceiling)
- [ ] MP4 inspection: track formats, first sync sample, duration, timestamp order
- [ ] Keep damaged originals, label recoverable parts
- [ ] Test: kill during start, mid-segment, rollover, join, publication → relaunch → verify

---

### Priority 2: Viewfinder Reliability (B01, B02-B05, B07-B13)

#### B01: Sensor Clipping Detection (In Progress)
**Current:** Clipping warnings happen after grading, not before  
**Status:** 🟨 Sensor mask also sampled for Log, needs alignment validation

**What's needed:**
- [ ] Derive per-channel saturation from black-normalized sensor values BEFORE denoise/gains/curve/LUT
- [ ] Carry separate mask and counts through GpuPreview for Monitor and Output
- [ ] Keep warning independent of zebra/peaking/image grading
- [ ] Test: feed 0.979, 0.980, 1.0 into each CFA channel → verify 0.98 boundary

**Evidence:**
```
Feed pure red at 97.9%, 98.0%, 98.1% sensor value
Expected: Warning at 98.0% threshold
Actual: [Measure and confirm]
```

---

#### B02-B03: GPU Idle Optimization (In Progress)
**Current:** RAW processing runs in Monitor mode (wastes power)  
**Status:** 🟨 50 switches passed, mean 1.246s to fresh Output

**What's needed:**
- [ ] Stop idle RAW production after grace period in Monitor
- [ ] Move OpenGL work to dedicated EGL owner thread
- [ ] Replace pending image atomically, close superseded images
- [ ] Test: 60 seconds idle → count delivered RAW frames (expect zero after grace)
- [ ] Measure: power, temperature, switch latency over 50 toggles

---

#### B04-B05: Autofocus and Exposure Restoration (In Progress)
**Current:** AF can scan forever; temporary AE hold persists as manual  
**Status:** 🟨 v0.1.8 returned to continuous AF on SM8475, timeout incomplete

**What's needed:**
- [ ] Every AF trigger gets generation, session ID, deadline
- [ ] On timeout: retain last valid diopter, report failure, permit retry
- [ ] Separate user choices from tap/long-press/recording holds
- [ ] Restore prior state on unlock, stop, cancellation, error
- [ ] Test: inject missing AF states, endless scanning, late success, session loss

---

### Priority 3: Performance and High-Speed (P01, P04-P13)

#### P01: Per-Sensor Capability Database (In Progress)
**Current:** Can't tell what a device supports until we try it  
**Status:** 🟨 Per-camera rate inventory recorded, full codec matrix pending

**What's needed:**
- [ ] Enumerate: logical/physical IDs, focal lengths, stream combinations
- [ ] AE ranges, minimum RAW10/RAW16 durations, high-speed pairs
- [ ] Main10 support, bitrate ranges, rate modes
- [ ] Cache by: device, OS, camera, encoder, app pipeline revision
- [ ] Invalidate after changes
- [ ] Test: compare each lens against Camera2/codec queries

**Schema:**
```json
{
  "device": "SM8475",
  "os": "Android 13",
  "cameras": [{
    "id": "0",
    "focal_length_mm": 24,
    "streams": {
      "1080p24_raw10": {"qualification": "Sustained", "tested_duration_s": 1800},
      "UHD24_log": {"qualification": "Verified", "tested_duration_s": 60}
    }
  }]
}
```

---

#### P08-P09: High-Speed Modes (Partial)
**Current:** 1080p120 and 1080p240 on SM8475 only  
**Status:** 🟨 Partial implementation, no graceful fallback

**What's needed:**
- [ ] Separate Camera2 high-speed session
- [ ] Validate advertised size/rate pairs
- [ ] 480 fps support (720p, 480p where available)
- [ ] Audio sync: native real-time or slow-motion conform (24/25/30/60 fps output)
- [ ] Test: decode moving target, count unique frames, detect bursts/stalls
- [ ] Refuse unsupported 4K/RAW combinations with reason

**Device matrix:**
| Device | 1080p120 | 1080p240 | 720p480 |
|--------|----------|----------|---------|
| SM8475 | ✅ Verified | ✅ Verified | ⏳ Untested |
| SM7635 | ⏳ Untested | ❌ No support | ❌ No support |
| Exynos | ⏳ Untested | ⏳ Untested | ⏳ Untested |

---

#### P10-P11: Preflight and Fallback (In Progress)
**Current:** No 10-second pilot run before long recording  
**Status:** 🟨 Expanded pilot identity, versioned profiles

**What's needed:**
- [ ] Run 10-second encode/write pilot with queue peak, sustainable rate
- [ ] Store results per exact route: resolution, FPS, crop, bit depth, LUT, NR, storage, mic
- [ ] Offer "Recommended" only for passed data
- [ ] Default to strict output format
- [ ] Opt-ins: lower resolution, lower FPS, alternate encoder, processed fallback
- [ ] Show reason and actual path before starting

---

## v0.2 Missing Features

### Motion and Camera Controls (M01-M07, E01-E03, F01-F03)

#### M01: On-Device Gyro Calibration
**Current:** Offline desktop calibration only  
**Status:** 🟨 Offline bias/noise estimation works, UI pending

**What's needed:**
- [ ] Stable-surface calibration screen
- [ ] Compute: 3-axis bias, noise, sampling frequency, gravity alignment, level offset
- [ ] Reject motion samples, save per device, provide Reset
- [ ] Test: stationary data, spikes, sustained motion, jitter, missing sensors

**UI mockup:**
```
┌──────────────────────────────┐
│ Gyro Calibration             │
│                              │
│ Place phone on stable surface│
│ [Progress: 23 samples]       │
│                              │
│ Bias: [-0.02, 0.01, -0.03]  │
│ Noise: 0.005 rad/s          │
│                              │
│ [Cancel]  [Save]            │
└──────────────────────────────┘
```

---

#### M02-M03: Rust Stabilization Integration
**Current:** Offline stabilizer works, not integrated with preview  
**Status:** 🟨 Rust trajectory filter receives gyro, shader applies corrections

**What's needed:**
- [ ] Integrate timestamped angular motion in Rust
- [ ] Smooth trajectory, limit correction to valid margins
- [ ] Send per-frame transforms to GPU
- [ ] Offer: Off, OIS only, EIS, Hybrid
- [ ] Add: 0–100% strength, 5–30% crop allowance, 0–100% smoothing
- [ ] Test: zero motion, drift, impulses, shake, continuous pans

---

#### E01-E02: Independent ISO and Shutter
**Current:** ISO and shutter are coupled (Auto or both manual)  
**Status:** 🟨 Separate selection/release implemented, priority behavior incomplete

**What's needed:**
- [ ] Represent: Auto, Shutter Priority, ISO Priority, Full Manual, Cinematic Auto
- [ ] Maintain 180° with automatic ISO
- [ ] Implement damped exposure updates in Rust
- [ ] Support: center, spot/tap, frame metering
- [ ] Add: max shutter duration, 50/60 Hz anti-flicker
- [ ] Test: 24/25/30/60 fps, converted cadence, manual ISO + auto shutter

---

#### F01-F03: Focus Controls
**Current:** Basic tap-to-focus, no distance labels or rack focus  
**Status:** 🟨 Approximate meter labels, timeout selector

**What's needed:**
- [ ] Continuous AF, single AF, tap/lock, manual, infinity, nearest
- [ ] Distance labels from diopters (approximate calibration)
- [ ] Named focus points A/B per lens
- [ ] Interpolate in calibrated lens space with adjustable duration
- [ ] Focus breathing compensation (near-focus crop)
- [ ] Test: near/far pulls at different speeds, repeatability

---

### Image Quality and Color (Q01-Q11)

#### Q01-Q02: Demosaic and Noise Reduction
**Current:** Basic bilinear demosaic, block-local NR  
**Status:** 🟨 Phase-aware sampling implemented, quality selector pending

**What's needed:**
- [ ] Offer: Performance (current), Balanced (phase-aware area), High (filtered demosaic + Lanczos)
- [ ] Spatial NR: Off, Low sensor-aware, Medium bilateral, High spatial+temporal
- [ ] Use noise profile, ISO, black level for thresholds
- [ ] Expose: luma, chroma, shadow strength, detail preservation
- [ ] Test: dark-patch variance, seams, edge response, 4K throughput

---

#### Q05-Q08: HDR and Color Validation
**Current:** SDR only, 14 transfers hardcoded  
**Status:** 🟨 FP16 buffers reported, HDR negotiation incomplete

**What's needed:**
- [ ] Negotiate FP16 intermediates, 10-bit surfaces, appropriate gamut
- [ ] Detect HLG/PQ display capability
- [ ] Validate all 22 curves: black, toe, 18% gray, diffuse white, highlights
- [ ] Add: Apple Log 2, Samsung Log, Cineon, S-Log2, Blackmagic Film Gen 4, Canon Log
- [ ] Document: spec URL, revision, reference white, primaries, matrix direction
- [ ] Test: round trips, primary patches, matrix order, full/limited range

---

#### Q09-Q11: LUT Library and DCP Import
**Current:** Basic LUT selection, no library management  
**Status:** 🟨 Named saved LUTs, LogC3 conversion

**What's needed:**
- [ ] Manage: named LUTs, strength, preview, replace, remove, bypass
- [ ] Import: DCP profiles with illuminants, calibration matrices
- [ ] Support: 1D, shaper+3D, custom domains, 65-point cubes, PNG strips, Hald, .3dl
- [ ] Explicit input/output gamut, curve, domain
- [ ] Test: identity, channel swap, nonlinear domains, malformed files, same-name replacement

---

### Post-Production and Delivery (D01-D10)

#### D01-D02: Clip Library and RAW Development
**Current:** No grouping in phone library; RAW development is half-size only  
**Status:** 🟨 Desktop catalog groups sidecars, app grouping pending

**What's needed:**
- [ ] Group: segments, RAW reports, audio, motion by exact take ID
- [ ] Show: thumbnail, size, duration, path, profile, gap count, recovery state
- [ ] On-device RAW: read versioned RAW16/RAW10, restore phase/crop/WB
- [ ] Reuse live color pipeline for non-destructive development
- [ ] Save editable per-clip settings
- [ ] Test: seek, grouping, rotation, deletion isolation

---

#### D03-D05: Video Renderer and Grading
**Current:** Desktop studio.py renders FFmpeg recipes; no on-device grading  
**Status:** 🟨 Desktop recipes work, full editor pending

**What's needed:**
- [ ] On-device color grading interface
- [ ] Accept: RAW, Log, HDR video
- [ ] Expose: exposure, highlights, shadows, Kelvin, tint, denoise, sharpening, LUT import
- [ ] Frame-accurate in/out points, clip trimming
- [ ] Full-resolution still extraction
- [ ] Test: trim across GOP, non-keyframe starts, duration, waveform alignment

---

#### D06-D08: Background Exports and Post Stabilization
**Current:** No resumable exports; stabilization is offline  
**Status:** 🟨 Desktop serial batches only

**What's needed:**
- [ ] Persist: job input, permissions, edit revision, target, progress, temp destination
- [ ] Visible background job: progress, cancel, retry, restart from checkpoint
- [ ] Post stabilization: allow saved gyro/accelerometer input
- [ ] Align motion to exposure timestamps, apply smoothing/crop/horizon/rolling shutter
- [ ] Test: queue mixed jobs, interrupt during decode/encode/publish, revoke access

---

#### D09-D10: Recoverable Fragmented MP4
**Current:** Join MP4 parts after stop; no recovery during recording  
**Status:** ⬜ Pending

**What's needed:**
- [ ] Implement recoverable fragmented MP4 on Android
- [ ] Benchmark single-file delivery vs joining
- [ ] Interrupt at fragment boundaries → recover and decode
- [ ] Compare: timing, temporary storage, A/V continuity, finalization time
- [ ] Retain originals until validation

---

## Design Patterns to Adopt

### Pattern 1: State Machine in Pure Rust

**Why:** Testable, no Android dependencies, prevents invalid transitions

**Current implementation:** `core/src/lib.rs` - Engine struct
```rust
pub enum Phase {
    Opening, Ready, Starting, Recording, Saving, Saved, Error, Denied
}

impl Engine {
    pub fn press(&mut self) -> Option<Command>
    pub fn observe(&mut self, word: u32, now_ms: u64)
    pub fn elapsed(&self, now_ms: u64) -> u64
}
```

**Atomic state updates:** Packed word (sequence << 8 | phase) prevents race conditions

**Tests verify:**
- Refused starts return to Ready
- Interruptions trigger Error
- Permission denials trigger Denied
- Elapsed time stops at Saving

**Recommendation:**
✅ Define state machine for all critical workflows  
✅ Use packed words for atomic state+sequence  
✅ Test state transitions independently  
✅ Document allowed transitions clearly  
✅ Consider edge cases (interrupted, denied, error recovery)

---

### Pattern 2: Bounded Worker Threads

**Why:** Prevents jank, isolates hot paths, clear ownership

**Current implementation:** `android/Capture.java`
```java
private final HandlerThread worker = 
    new HandlerThread("Capture", android.os.Process.THREAD_PRIORITY_DISPLAY);
private final HandlerThread relayWorker =
    new HandlerThread("PreviewRelay", android.os.Process.THREAD_PRIORITY_DISPLAY);
```

**Safety mechanisms:**
1. Dedicated priority levels (THREAD_PRIORITY_DISPLAY for real-time)
2. Explicit handoff boundaries (RAW encoding vs preview relay)
3. Synchronized resource pools (relayLock protects viewfinder)
4. Bounded pending frames (`if (outstanding >= 2) return;`)

**Recommendation:**
✅ Use separate HandlerThreads for distinct work  
✅ Set appropriate thread priorities  
✅ Use locks sparingly; prefer handoff via queues  
✅ Bound all pending queues  
✅ Clear ownership: each resource has one "owner" thread  
✅ Document thread affinity

---

### Pattern 3: Monotonic Safety Polling

**Why:** Survives frame stalls, hierarchical priority, explicit causation

**Current implementation:** `android/Capture.java` - SafetyPoll
```java
private final class SafetyPoll implements Runnable {
    long thermalAt, batteryAt;
    
    public void run() {
        long now = SystemClock.elapsedRealtime();
        
        if (now >= thermalAt) {
            thermalAt = now + 1000;  // 1 sec
            // Check thermal status
        }
        if (now >= batteryAt) {
            batteryAt = now + 5000;  // 5 sec
            // Check battery
        }
        // Check storage EVERY poll (500ms)
        
        queue.postDelayed(this, 500);
    }
}
```

**Key principles:**
1. Independent deadlines (not tied to frame arrival)
2. Hierarchical polling (storage every poll; thermal/battery less often)
3. Hysteresis (use flags, not raw values)
4. Terminal actions (stop if threshold violated)
5. Explicit causation (set stopCause)

**Recommendation:**
✅ Poll critical resources on fixed schedule  
✅ Store next-check deadline (not "last checked" time)  
✅ Hierarchy: storage → thermal → battery  
✅ Use boolean flags for hysteresis  
✅ Report reason for every stop  
✅ Test with stalled frames

---

### Pattern 4: JNI Marshaling

**Why:** Reduces overhead, avoids copying, clear error handling

**Current implementation:**
```java
static native boolean appendRaw(
    int fd,                    // File descriptor
    java.nio.ByteBuffer data,  // Direct ByteBuffer for zero-copy
    int width, int height,     // Metadata
    int stride,
    long timestamp,
    boolean packed, boolean half, boolean compress
);
```

**Key principles:**
1. Pass primitives, not objects
2. Use direct ByteBuffers (zero-copy)
3. Keep metadata minimal
4. Pass file descriptors (Rust doesn't need permissions)
5. Return simple types (boolean for success/failure)

**Recommendation:**
✅ Batch JNI calls where possible  
✅ Use direct ByteBuffers for large data  
✅ Pass file descriptors, not paths  
✅ Let Rust do I/O (better error handling)  
✅ Return error codes, not exceptions  
✅ Document thread affinity

---

### Pattern 5: Clear Resource Ownership

**Why:** Prevents use-after-free, avoids double-close, easier to reason about

**Current implementation:**
```
Resource ownership is explicit in the name:
- RawEncoder  → owns MediaCodec, MediaMuxer, EGL context
- RawWriter   → owns file descriptors, RAW write state
- GpuPreview  → owns EGLImage, texture uploads, monitor buffers
```

**Key rule:**
```java
// Setup on Capture, then exclusive EGL ownership on RawGPU.
// Keep readback one dispatch behind the sensor.
// Never map a buffer still bound for the next dispatch.
```

**Recommendation:**
✅ Document resource ownership in comments  
✅ Each resource has one "owner" (the class that creates it)  
✅ Handoff ownership explicitly when passing between threads  
✅ Never have two classes trying to close the same resource  
✅ Use try-with-resources (AutoCloseable) where possible

---

### Pattern 6: Parity Testing (Java/Rust)

**Why:** Tests run on CI without device, catch bugs early

**Current implementation:**
- Core logic in Rust: `core/src/lib.rs#tests`
- Java calls Rust via JNI
- Tests run independently: `cargo test -p turtle-core`

**Example:**
```rust
#[test]
fn refused_start_returns_to_ready() {
    let mut engine = Engine::default();
    engine.observe(257, 0);
    assert_eq!(engine.press(), Some(Command::Record));
    engine.observe(257, 1);  // Still Starting
    engine.observe(513, 2);  // Back to Ready
    assert_eq!(engine.press(), Some(Command::Record));
}
```

**Recommendation:**
✅ Move non-Android logic into Rust/pure functions  
✅ Write tests that don't require device  
✅ Use `#[cfg(test)]` for test-only code  
✅ Test edge cases: interruptions, permission denials, state errors  
✅ Document invariants

---

## Implementation Priorities

### Sprint 1: Critical Bugs (1-2 weeks)
**Goal:** Fix all HIGH/CRITICAL bugs

1. ✅ Bug #1: Integer underflow in RAW packing
2. ✅ Bug #2: Unsafe chunk iteration
3. ✅ Bug #15: Chunk size mismatch
4. ✅ Bug #9: Race condition in Heartbeat
5. ✅ Bug #5: Stale timing data in state machine

**Success criteria:**
- All Rust tests pass
- Round-trip tests pass for RAW frames of all sizes
- Concurrent Heartbeat tests pass
- State machine tests cover all error transitions

---

### Sprint 2: Recording Safety (2-3 weeks)
**Goal:** Complete B06, B14-B16, B20-B24

**Week 1:**
- B06: Device testing at all frame rates
- B14-B15: Bounded shutdown testing (block I/O, verify recovery)

**Week 2:**
- B16-B19: Stop/Continue/Step policies (inject saturation on all paths)
- B20-B22: Storage/memory estimation validation

**Week 3:**
- B23-B24: Saving progress and interrupted MP4 inspection
- Integration testing: 30-minute takes on 3 devices

**Success criteria:**
- Zero false watchdog alarms during 30-minute take
- Bounded recovery (< 10s) after I/O block
- Correct estimates within 5% of actual file size
- Interrupted MP4 labeled correctly, recoverable parts preserved

---

### Sprint 3: Viewfinder Reliability (2-3 weeks)
**Goal:** Complete B01-B05, B07-B13

**Week 1:**
- B01: Sensor clipping detection validation
- B02-B03: GPU idle optimization, switch latency measurement

**Week 2:**
- B04-B05: AF timeout, exposure restoration
- B11-B13: Preview source status, LUT refreshing, conversion contracts

**Week 3:**
- B07-B10: Aliasing fixes, NR tuning, Output labels
- Integration testing: compare preview vs decoded output

**Success criteria:**
- Clipping warnings at 98% sensor threshold
- Zero RAW frames after idle grace period
- Preview switch < 1.0s (down from 1.246s baseline)
- AF timeout within 5s, successful retry

---

### Sprint 4: Performance and High-Speed (3-4 weeks)
**Goal:** Complete P01, P04-P13

**Week 1-2:**
- P01: Per-sensor capability database (enumerate all devices)
- P10-P11: Preflight validation, fallback policies

**Week 3:**
- P08-P09: High-speed modes (validate 480 fps where available)
- P04-P06: GPU optimization (shader caching, transfer LUTs, adaptive preview)

**Week 4:**
- P12-P13: Rust processing boundaries, RAW compression benchmarks
- Integration testing: 100 start/stop cycles, thermal endurance

**Success criteria:**
- Capability DB covers 5+ devices
- 10-second preflight runs before every new configuration
- 480 fps validated on supported devices
- RAW compression round-trips bit-for-bit

---

### Sprint 5+: v0.2 Features (ongoing)
**Goal:** Motion, image quality, color, post-production

**Motion (M01-M07):** 4-6 weeks
**Image quality (Q01-Q11):** 6-8 weeks
**Post-production (D01-D10):** 6-8 weeks

---

## Testing Strategy

### Unit Tests (Rust)
**Run via:** `cargo test -p turtle-core`

**Coverage:**
- State machine transitions
- RAW frame packing/unpacking
- Profile validation
- Transfer curve accuracy
- Motion math

**Goal:** 100% coverage of core logic

---

### Integration Tests (Android)
**Run via:** `adb shell am instrument`

**Coverage:**
- Capability queries
- Preview switching
- Recording start/stop
- File validation

**Goal:** All critical paths covered

---

### Manual Qualification Runs

**Per device, per configuration:**
1. 30-minute take at 1080p24 Direct Log
2. Decode result, check for frame drops
3. Record heat/battery/storage trends
4. 100 start/stop cycles
5. Stress testing (calls, lock, background, mic loss)

**Documentation:**
```
Device: SM8475
OS: Android 13
Lens: 24mm (ID 0)
Configuration: 1080p24 Direct Log, S-Log3, 80 Mbps
Result: 4,233 frames, 0 drops, 0 gaps
Heat: Peak 42°C, throttled preview at 38°C
Battery: 95% → 73% (22% in 30 min)
Storage: 8.2 GB written (measured 7.9 GB actual)
```

---

### Reference Builds

**Signed release builds:**
- Available on GitHub releases
- SHA-256 verified
- Version checks prevent downgrades

**Dev builds:**
- Use public cert (never publish)
- Debug signature only

---

## Quick Reference

### For Recording Control
✅ State machine (opening → ready → starting → recording → saving → saved)  
✅ Atomic state+sequence in one word (packed u32)  
✅ Clear command enum (Record, Stop, Retry)  
✅ Tests for all transitions + edge cases

### For Safety
✅ Monotonic polling (not tied to frame arrival)  
✅ Separate deadlines (thermal 1s, battery 5s, storage 500ms)  
✅ Bounded queue depths  
✅ Clear stop reasons (heat, storage, battery, error)

### For Performance
✅ Dedicated worker threads (display priority)  
✅ Direct ByteBuffers for I/O  
✅ GPU handoff (one frame behind readback)  
✅ Idle frame capping (20 fps max when not recording)

### For Reliability
✅ State in Rust (testable, no deps)  
✅ JNI batching (fewer crossings)  
✅ Explicit resource ownership (who closes?)  
✅ Graceful degradation (audio fails → keep video)

---

## Conclusion

TurtleCam demonstrates **production-grade** architecture:
1. State machines for correctness
2. Bounded resources
3. Explicit ownership
4. Safety polling
5. Testing at multiple layers
6. Separation of concerns

**Immediate wins:**
- Pure Rust state machine + tests
- Monotonic safety polling
- Bounded worker threads
- Clear resource ownership

**Critical work for v0.1.9:**
- Fix 15 documented bugs (2 HIGH, 7 MEDIUM, 6 LOW)
- Complete 42 recording safety/reliability tasks
- Validate on 5+ device/chipset combinations

**Major work for v0.2:**
- 34 motion/image quality/color/post-production tasks
- On-device gyro calibration + preview
- Advanced demosaicing, temporal NR, HDR support
- Resumable exports, frame-accurate trimming

The remaining work addresses gaps most camera apps punt on: recovery, high-speed modes, on-device stabilization, advanced color grading.

</details>

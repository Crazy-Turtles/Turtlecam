# TurtleCam master roadmap

[0.2.0 device results](V020.md) cover short fragmented recording, forced-stop recovery, HDR dataspace selection and SDR rendering. Unchecked criteria still require work.

0.1.9 [release evidence](STATUS.md) — partial implementation. 98 short cycles on the corrected build. See remaining acceptance criteria below.

0.1.8 evidence — [signed build, autofocus and sustained Direct Log checks](ROADMAP_RUN.md). Device-specific and untested acceptance items remain open.

Baseline [TurtleCam v0.1.7](https://github.com/Crazy-Turtles/Turtlecam/tree/0fcea15282a041fc87d264e46b8a972bdbd7fe37) · Reference [Aether Lens Pro 2c2e4d2](https://github.com/leunami-onyx/aether-lens-pro/tree/2c2e4d2d2d95db74613a81415fa388ce78f356cf)

This backlog covers the 24 findings and feature proposals from the Aether comparison. It supplements [REFERENCE_PLAN.md](REFERENCE_PLAN.md), [FIELD_TEST.md](FIELD_TEST.md) and [STATUS.md](STATUS.md). Version numbers are proposed milestones. The baseline contains working pieces of several items. Each checkbox tracks the remaining change and its verification.

**Start with B06, B14, B15, B23 and B24.** Make failures observable and preserve takes before increasing camera throughput. Then prioritize sensor clipping, fixed-shutter Auto ISO, GPU preview and high speed, stabilized zoom, and Bayer image quality.

## Current working tree

[Endurance build and 30-minute trials](ROADMAP_RUN.md#endurance-build)

All 86 rows have activity, including experiments and partial implementations. No row should be treated as fully qualified by that count. The second local build recorded seven Direct Log files on SM8475 with 4,233 independently decoded frames and no estimated timestamp gaps. The recording options, hardware and duration limits are listed in the run report.

See [latest release-build measurements](ROADMAP_RUN.md#second-local-build) and [previous measurements and limits](ROADMAP_RUN.md). An in-progress row can contain only part of its implementation. Its acceptance criteria still apply.

## How to track work

| Status | Meaning |
|---|---|
| ⬜ Pending | Reproduce the finding or establish the feature baseline. |
| 🟨 In progress | Partial code or partial testing. Read the note and the remaining acceptance criteria. |
| 🟨 Implemented, untested | Link the implementation commit and list tests still needed. |
| 🟦 Testing | Link the test run and identify the device and configuration. |
| ✅ Verified | Attach passing evidence for every acceptance case in the row and applicable release gates. |
| 🟥 Failed or blocked | Record the failure, reason, affected configurations and next action. |

Each line of work has a stable ID. Update individual rows independently. Split multi-option rows into child IDs when results differ. Track unsupported hardware separately with the capability query and refusal reason. A device-specific pass applies only to that configuration.

For each bug, first try the stated reproduction on the baseline. Record whether it reproduces, is conditional, or is disproved. For confirmed defects retain a failing regression case, apply the fix, and rerun it. These are source-review findings, including risks and quality limitations. No new hardware results are implied.

**Evidence template** — ID · status · commit · device/SoC/OS/build fingerprint · logical/physical lens · mode/geometry/FPS/codec/rate control · scene · test procedure · expected and actual result · log, screenshot or decoded sample · remaining gaps. Keep footage, credentials and pairing tokens out of Git.

## Delivery order

[Remaining work by release](REMAINING_WORK.md) groups the open acceptance criteria below. The shipped baseline is v0.1.8. Update the evidence and checkbox under each stable ID here.

| Release | Scope | Exit condition |
|---|---|---|
| v0.1.9 | B01–B24, R01–R05, P01–P13 | Recording safety, monitoring, performance and supported high-speed modes pass applicable gates |
| v0.2 | M01–M07, E01–E03, F01–F03, Q01–Q11, D01–D10 | Motion, exposure, focus, image quality, color, post-production and recovery pass applicable gates |

Apply G01–G10 to both releases. For B07–B10 fix demonstrated defects and document limitations in v0.1.9. Complete the higher-quality algorithms and display paths in v0.2. Use Q06 reference vectors early for P04. Future research is outside this plan.

## 0.1.9 — Bug register

Paths below are relative to `android/` unless qualified. Search for method names as line numbers change. Priorities reflect recording risk and the audit's ordering.

### B01 — Critical · Direct Log sensor clipping

- [ ] 🟨 In progress · Sensor mask also sampled for Log. Check alignment and simultaneous aids.
- **Implementation** — In RawEncoder.develop, derive per-channel saturation from black-normalized sensor values before denoise, gains, reconstruction, curve or LUT. Carry a separate mask and counts through GpuPreview for both views. Keep the warning independent of zebra, peaking and image grading.
- **Acceptance** — Feed 0.979, 0.980 and 1.0 into each CFA channel. Verify the 0.98 boundary, RGB and any-channel percentages, and lamp clipping in S-Log3 with LUT and zebra. Compare encoded pixels with overlays toggled.

### B02 — High · Unnecessary RAW work in Monitor

- [ ] 🟨 In progress · Idle RAW limited to Output. 50 switches passed, mean 1.246 s to fresh Output. Measure power and optimize latency.
- **Implementation** — Trace Capture.configure and renderIdle. Compare ISP-only idle Monitor with a short warm RAW session after repeated switches. Stop idle RAW production after the measured grace period. Preserve recording targets during view changes.
- **Acceptance** — Count delivered RAW frames for 60 seconds per state. Require zero after idle grace in Monitor. Measure power, temperature, switch latency and first recorded timestamp across 50 toggles.

### B03 — High · Camera thread blocked by idle GPU work

- [ ] 🟨 In progress · OutputGPU worker drops busy frames and rejects old generations.
- **Implementation** — Move openIdleRenderer, shader compilation, upload, dispatch and readback to a dedicated EGL owner. Replace the single pending image atomically, close superseded images and pair results by timestamp. Cancel stale generations before camera teardown.
- **Acceptance** — Artificially delay GPU work by 200 ms. Exercise sliders, tap AF, lens switching and Record. Check bounded pending depth, released Images, responsive commands and zero additional recording gaps.

### B04 — High · Autofocus can scan forever

- [ ] 🟨 In progress · v0.1.8 returned to continuous AF after tap and unlock on SM8475. Force timeout and test near/far reacquisition.
- **Implementation** — Give every trigger a generation, session ID and configurable deadline. Cancel obsolete scans. On timeout retain the last valid diopter reading when supported, report failure and permit immediate retry.
- **Acceptance** — Inject missing AF states, endless scanning, a late success from tap A after tap B, and session loss. Verify one terminal state per tap and successful retry in Video, RAW and Log.

### B05 — High · Temporary AE hold persists as manual exposure

- [ ] 🟨 In progress · Temporary hold separated from saved exposure.
- **Implementation** — Separate user choices from tap, long-press and recording holds. Snapshot prior state at hold entry. Replace held values on explicit manual edits. Restore the appropriate state on unlock, stop, cancellation and error.
- **Acceptance** — Start in Auto and manual ISO 400. Long-press, record, change illumination and release each lock in both orders. Confirm Auto resumes or 400 returns. Restart and verify only explicit choices persist.

### B06 — High · Thermal polling depends on frame divisibility

- [ ] 🟨 In progress · Monotonic safety poll independent of frame arrival.
- **Implementation** — Replace nested frame modulo checks in the RAW pump with monotonic deadlines independent of image arrival. Check storage every 500 ms, thermal status every second and battery every five seconds. Respect device headroom polling limits.
- **Acceptance** — With a fake clock cover 15, 24, 25, 30, 60 fps and stalled frames. At 25 fps reproduce the old 12-second intersection. Inject severe heat between frames and require detection by the next one-second poll.

### B07 — Medium · Aliasing at 720p and 1080p

- [ ] 🟨 In progress · Phase-aware bilinear sampling. Area reference pending.
- **Implementation** — Trace rawCell floor sampling. Establish a phase-correct area-filter reference, preserve crop center and map pixel centers consistently. Add Q01 quality choices.
- **Acceptance** — Record zone plates, fabric and diagonal motion at both sizes. Compare false color and alias energy to baseline for four Bayer phases. Verify edges, dimensions and frame time.

### B08 — Medium · Block-local noise reduction

- [ ] 🟨 In progress · Overlapping same-phase filter. Noise profile calibration pending.
- **Implementation** — Replace isolated pairs in pairNR with overlapping same-color neighborhoods and sensor noise estimates. Preserve a bypass and defer temporal modes to Q02–Q03.
- **Acceptance** — Use dark flats, seams, charts and motion at several ISOs. Compare variance and block-boundary discontinuity. Off must reproduce baseline samples. Check 4K drop counts.

### B09 — Medium · Highlight recovery removes legitimate color

- [ ] 🟨 In progress · Preserve valid channels. Q04 adds optional spatial reconstruction. Chart testing pending.
- **Implementation** — Detect clipped channels separately in develop. Preserve valid channels and use confidence-weighted neighborhood ratios for reconstruction. Provide Q04 fallbacks.
- **Acceptance** — Sweep exposure over saturated LEDs, skin and specular reflections. Check hue continuity, neutral whites, finite output and unchanged unclipped patches.

### B10 — Medium · Output inspection loses precision and detail

- [ ] 🟨 In progress · Labeled quarter-size SDR Output. Higher-precision display path outstanding.
- **Implementation** — Document current quarter-width, quarter-height RGBA8 monitor. Add shared higher-precision textures, display negotiation and native detail inspection through P03 and Q05. Show active preview precision.
- **Acceptance** — Use a 1024-code ramp and resolution chart. Measure distinct levels before display, inspect banding on a compatible display, and compare a 1:1 crop against a decoded frame.

### B11 — High · Silent ISP fallback

- [ ] 🟨 In progress · HUD source status added.
- **Implementation** — Publish the source actually presented by GpuPreview, its age and fallback reason. Distinguish Monitor, Output RAW, Output degraded and ISP fallback. Restore RAW status only after a successful fresh upload.
- **Acceptance** — Delay processed frames beyond 500 ms, simulate upload failure and restore. Check source labels, no stuck image and uninterrupted recording.

### B12 — Medium · Replacement LUT leaves stale Output

- [ ] 🟨 In progress · Picker and remote replacement invalidate idle renderer.
- **Implementation** — Route picker, remote import, presets and settings through one immutable processing configuration. Increment its revision even when replacing a LUT in the same slot. Retire old GPU resources after their last use.
- **Acceptance** — Replace identity with a channel swap under the same name through both import paths. Check the next idle output and next baked clip. A failed import must preserve the prior look.

### B13 — High · Conversion LUT receives the wrong source

- [ ] 🟨 In progress · Gate conversion on processed input. Full contracts pending.
- **Implementation** — Declare input and output gamut and transfer for LUTs. Keep normal ISP Monitor, clean recording Output and optional Graded Output. Gate Log-to-709 transforms on compatible input and prevent applying a baked LUT twice.
- **Acceptance** — Run S-Log3 and HLG ramps through bypass, monitoring and baking. Verify single conversion, accurate labels and unchanged file samples for preview-only adjustments.

### B14 — High · RAW writer shutdown can wait forever

- [ ] 🟨 In progress · Ten-second writer drain with deferred resource ownership. Periodic local frame, timestamp and offset checkpoints added. Crash recovery validation pending.
- **Implementation** — Give RawWriter.finish a bounded drain deadline with committed frame count, timestamp and byte offset. Journal progress, cancel stalled I/O safely and retain recoverable data. Coordinate descriptor ownership before closing.
- **Acceptance** — Block disk and laptop acknowledgments, then stop. Require bounded UI recovery, no writes through recycled descriptors and a readable committed prefix after relaunch.

### B15 — High · GPU worker shutdown has unbounded waits

- [ ] 🟨 In progress · Bounded joins and deferred cleanup. Driver stall test pending.
- **Implementation** — Replace final indefinite joins with a total shutdown budget. Signal cancellation, unblock codec waits, isolate remaining resources by session generation and defer destructive cleanup until ownership returns.
- **Acceptance** — Stall GPU fence, codec dequeue and mux drain individually. Confirm deadlines, one failure alert, retained media and a safe subsequent camera open.

### B16 — High · Queue overload ignores Continue

- [ ] 🟨 In progress · Continue tolerates full disk queue. Check remote failures.
- **Implementation** — Return distinct queue-full, allocation, disk and connection failures. Under Continue, release rejected frames, count each once and retain sensor-clock audio. Under Stop or Step down, finalize safely. Treat actual I/O failures as terminal.
- **Acceptance** — Force saturation on RAW10, RAW16, compressed RAW, Log and laptop paths. Check all three policies, timestamps, audio continuity, memory bounds and disk-error wording.

### B17 — High · One drop downgrades the next take

- [ ] 🟨 In progress · Shared sustained-rate threshold for both paths. Defer RAW downgrade until publication, including asynchronous tail drain.
- **Implementation** — Share a measured sustained-overload criterion with the slow-mode warning. Start with more than 0.5% over at least nine seconds and tune from tests. Persist a downgrade only after finalization and announce it.
- **Acceptance** — Test one miss in 1,000, exactly 0.5%, sustained 1%, short takes and a clean recovery. Verify current file geometry stays fixed and warning suppression does not disable protection.

### B18 — Medium · Step down can select a larger output

- [ ] 🟨 In progress · Smaller supported Log candidates only. Explain when no smaller output exists.
- **Implementation** — Resolve half-sensor and native sentinels to actual dimensions. Sort valid candidates by pixel rate and throughput, verify codec support and choose a strictly smaller supported option.
- **Acceptance** — Test half sensors smaller and larger than 1080p, native, UHD, wide and 720p. Require strictly lower cost or a clear no-lower-mode message.

### B19 — Medium · RAW16 step down missing

- [ ] 🟨 In progress · RAW16 full to half. Native fps fallback added. Verify on device.
- **Implementation** — Build RAW16 candidates from supported binning and lower native frame rates. Preserve bit depth, CFA and metadata. Explain when output binning only reduces storage load.
- **Acceptance** — Induce separate sensor and disk bottlenecks. Check next-take format, smaller data rate, valid DNG export and unchanged current file.

### B20 — Medium · CQ storage estimates disagree

- [ ] 🟨 In progress · Conservative measured throughput allowance. Check CQ.
- **Implementation** — Use one estimator for preflight, HUD and stop logic. Combine measured moving throughput, conservative startup bound, audio, container overhead, queue drain and pending joins. Label CQ without a target bitrate.
- **Acceptance** — Switch static and noisy moving scenes at constant quality. Compare estimates with written bytes and assert reserve protection even when output spikes.

### B21 — Medium · RAW estimates ignore crop geometry

- [ ] 🟨 In progress · Crop-aware estimates. Paired laptop space reporting added. Test disconnects and reserve.
- **Implementation** — Use a shared layout calculation for sensor window, aligned crop, binning, stride, packing, headers, sample rate and compression bounds. Separate phone and remote free space.
- **Acceptance** — Cross-check every supported full, half, quarter, 16:9, 2.39 and UHD combination against actual file growth. Verify reserve and minutes after changing settings.

### B22 — Medium · Fixed RAW memory budget

- [ ] 🟨 In progress · Available-memory cap and admission check.
- **Implementation** — Replace the fixed 192 MiB allowance with a device and process budget covering ImageReader, direct buffers, compression, GPU and preview. Recheck on memory pressure and reject unsafe modes before starting.
- **Acceptance** — Simulate low RAM, allocation failure and trim callbacks. Verify bounded peak memory, no leaked images and graceful fallback over repeated starts.

### B23 — Medium · Saving can trigger false watchdog alarms

- [ ] 🟨 In progress · Saving progress extends bounded deadline.
- **Implementation** — Emit actual progress milestones during encoder drain, RAW flush, audio finish, sync and publication. Extend a phase deadline only on advancement. Keep a hard ceiling and report the stalled stage locally and to the laptop.
- **Acceptance** — Simulate a healthy save exceeding 12 seconds, frozen save, dead camera process and disconnected laptop. Require zero false alarms and one configured alert sequence per incident.

### B24 — Medium · Interrupted MP4 may be published as playable

- [ ] 🟨 In progress · Interrupted movie inspection and library damage flag. Decode validation pending.
- **Implementation** — Inspect track formats, first sync sample, duration, timestamp order and decodability before normal publication. Keep damaged originals and identify recoverable parts. Journal recovery and retry idempotently.
- **Acceptance** — Kill during start, mid-segment, rollover, join and final publication. Relaunch twice. Verify each completed segment survives, damaged files are labeled and no duplicate successful take appears.

## 0.1.9 — Recording safeguards and monitoring

### R01 — Power and reserve policy · B06, B20–B23

- [ ] 🟨 In progress · See B06 and B20–B23. Device policy validation outstanding.
- **Implementation** — Add battery level, charging state and thermal forecast to preflight. Define configurable low and critical thresholds with hysteresis. Warn before start, allow a clean low-battery stop and reserve room for drains, audio and finalization.
- **Acceptance** — Inject threshold crossings, charger changes and unavailable readings. Verify a single warning, reason-coded stop, valid file and watchdog flash. Check low storage separately from full storage.

### R02 — Recording state and alerts · B14–B16, B23–B24

- [ ] 🟨 In progress · See B14–B16. Exercise failure alerts.
- **Implementation** — Trace Ready, Starting, Active, Saving, Saved and Retry across Java, GPUI, notification and remote controls. Make Stop idempotent before first frame and during draining. Record the last committed frame and cause on every exit.
- **Acceptance** — Refuse starts, double-tap Record, cancel countdown and interrupt each state. Verify restored controls, retained files, one alert sequence and no stale recording flag.

### R03 — Independent exposure aids · B01, B11, B13

- [ ] 🟨 In progress · See B01 and B13. Verify overlay composition.
- **Implementation** — Expose separate sensor warning, thresholded display zebra, RGB clipping map, per-channel percentages, histogram, peaking color and sensitivity. Allow combination with LUTs and guides. Label ISP-only readings approximate and give Output an explicit clean bypass.
- **Acceptance** — Exercise all pairs plus all aids together on a lamp and color ramp. Check mask alignment after crop, zoom and rotation. Verify no guide, warning or level in recorded pixels.

### R04 — View choices · B02–B03, B10–B13

- [ ] 🟨 In progress · See B02 and B11. Grade cycle implemented for matching Log conversion LUTs. Visual comparison pending.
- **Implementation** — Keep Monitor and Output as the main switch. Add monitoring LUT bypass within Output for graded inspection. Share framing with focus mapping. Keep magnification temporary, show zoom and explain a sensor-aspect fallback.
- **Acceptance** — Compare visible landmarks in idle, recording, a decoded frame and remote preview. Switch views during a take. Test normal colors, transformed output and graded output on both cameras.

### R05 — Compatibility and interruption diagnostics · B23–B24

- [ ] 🟨 In progress · See B24. Device report pending.
- **Implementation** — Store requested and actual settings, active capture path, last error, frame counts by pipeline stage, thermal trend, callback delay and maximum timestamp gap. Provide opt-in export with credentials, images and location excluded.
- **Acceptance** — Inject sensor gaps, late metadata, busy GPU, write errors and interrupted joins. Verify the report locates the first divergence and omits sensitive fields.

## 0.1.9 — Capabilities, high speed and performance

### P01 — Per-sensor capability database · R05

- [ ] 🟨 In progress · Per-camera rate inventory recorded. Full codec matrix pending.
- **Implementation** — Enumerate logical and physical IDs, focal lengths, actual stream combinations, sizes, AE ranges, minimum RAW10/RAW16 durations, high-speed pairs, Main10 support, bitrate ranges and rate modes. Cache by device, OS, camera, encoder and app pipeline revision. Invalidate after changes.
- **Acceptance** — Compare each public lens against Camera2 and codec queries. Test missing durations, contradictory logical and physical ranges, unavailable lenses and OS upgrades. Distinguish advertised, configured, measured and sustained.

### P02 — Three-state preview and worker · B02–B03

- [ ] 🟨 In progress · Idle worker and active session split. Test switching.
- **Implementation** — Implement ISP-only Monitor, ISP plus RAW Output and prioritized capture with optional preview. Separate camera control, replaceable preview work, recording GPU, codec, mux and I/O ownership. Keep stable take surfaces through background changes.
- **Acceptance** — Trace thread IDs, queue age, image ownership and session transition times. Force preview overload and check touch latency, audio and capture continuity. Measure idle battery and temperature against v0.1.7.

### P03 — GPU texture sharing · B10, P02

- [ ] 🟨 In progress · Fenced EGLImage preview handoff with bounded pending frame and copy fallback. SM8475 EGL image confirmed at both 960 × 540 and 480 × 270. Pixel equivalence and other devices outstanding.
- **Implementation** — Replace monitor readback and re-upload with shared EGL textures or compatible AHardwareBuffer images. Use a small fenced ring and skip busy slots. Preserve the portable copy path, pixel self-check and exact rejection reason. Keep encoder sharing independent.
- **Acceptance** — Compare color patches, range, channel order, padded rows and fence timing on Adreno and Mali. Force fallback and context loss. Record upload, input, map, copy, GPU and presentation times.

### P04 — Transfer lookup textures · Q06 reference vectors

- [ ] 🟨 In progress · Rust float lookup tables, fourth-power domain from zero to 16, analytical fallback. Interpolation within one 10-bit code at interval midpoints of all 22 curves on host. GPU accuracy and speed comparisons pending.
- **Implementation** — Generate 4,096- and 16,384-entry float lookup tables from each validated curve in Rust. Define linear domain, negative inputs, toe and over-range handling. Interpolate on GPU and retain analytical evaluation for outliers or slower devices.
- **Acceptance** — Sweep breakpoints, middle gray and highlights. Target maximum error below 0.5 of a 10-bit code against reference. Benchmark identical 1080p and 4K scenes and retain only measured improvements.

### P05 — Shader variant caching · B12

- [ ] 🟨 In progress · Six-entry in-process binary cache keyed by GL identity and complete shader source. Test cache rejection.
- **Implementation** — Key variants by processing path, resolution, transfer, denoise, sharpening, demosaic and GPU/driver identity. Use uniforms for continuously adjustable values. Bound cache size and invalidate on EGL loss, shader change or driver update.
- **Acceptance** — Measure cold versus warm switches, compile count, memory and stale LUT behavior. Swap all presets repeatedly. Force a corrupt cache and confirm source compilation recovers.

### P06 — Adaptive preview and recording priority · P02–P03

- [ ] 🟨 In progress · Preview priority now offers adaptive, full, 15 and 5 fps. Thermal hysteresis implemented. Sustained comparison pending.
- **Implementation** — Expose recording priority and adaptive preview. Use GPU time, queue pressure and thermal trend to move from full preview to reduced resolution, 15 fps, 5–10 fps and minimal monitoring. Publish measured preview FPS and use hysteresis on recovery.
- **Acceptance** — Simulate each tier. Ensure recovery avoids oscillation, latency stays bounded and recorded resolution, cadence and color never change mid-file.

### P07 — Native FPS discovery and selection · P01

- [ ] 🟨 In progress · Discover fixed AE ranges and filter sensor readout. Variable-range qualification pending.
- **Implementation** — Replace the fixed list with per-mode rates. Prefer exact ranges, test narrower variable ranges and measure actual cadence. Distinguish native 25, converted 25, sampled and unsupported rates. Filter RAW by full sensor readout duration and Direct Log by GPU and encoder limits.
- **Acceptance** — Test fixed, variable and missing ranges. Compare 15/24/25/30/48/50/60 when offered. Verify displayed measurement, frame timestamps and no duplicate conversion ticks. Never infer sensor FPS from output size alone.

### P08 — Constrained high-speed Video · P01, P07

- [ ] 🟨 In progress · 1080p120 and 1080p240 captured on SM8475. Further sizes and devices pending.
- **Implementation** — Add a separate Camera2 high-speed session with compatible preview and encoder surfaces and request lists. Validate advertised size/rate pairs, encoder throughput, bitrate and controls. Start with 1080p120, then 1080p240, 720p120/240/480 and supported 480p pairs. Restore regular sessions cleanly.
- **Acceptance** — Qualify every advertised pair on each lens. Decode moving targets to count unique frames, detect bursts, duplicates, stalls and thermal limits. Refuse unsupported 4K or RAW combinations with a reason. Retest normal recording afterward.

### P09 — High-FPS audio and playback · P08

- [ ] 🟨 In progress · Native audio or silent timestamp conform to 24, 25, 30 or 60 fps.
- **Implementation** — Offer native real-time playback with synchronized audio where supported and slow motion conformed to selected 24/25/30/60 fps. Set consistent timestamps and duration, expose speed factor and explicit slow-motion audio behavior.
- **Acceptance** — Check 120→24 gives 5× duration and 240→30 gives 8×. Verify monotonic timestamps, correct audio policy, player seeking, imports and native playback sync.

### P10 — Device-specific preflight · P01, R05

- [ ] 🟨 In progress · Expanded pilot identity and versioned recommended profiles.
- **Implementation** — Run a 10-second encode/write pilot with queue peak and sustainable rate. Store results per exact route including resolution, FPS, crop, bit depth, LUT, NR, storage destination and mic. Offer Recommended for this phone from passed data. Track thermal endurance separately.
- **Acceptance** — Change each route dimension and check stale passes disappear. Simulate short success followed by thermal decline. Verify 10-second passes cannot claim 30-minute qualification.

### P11 — Explicit recording-path fallback · P01, P10

- [ ] 🟨 In progress · Require shared P010, force portable, or Auto. Strict resolution and transfer retained. Alternate format policy pending.
- **Implementation** — Default to strict output format. Offer independent opt-ins for lower resolution, lower FPS, alternate encoder and processed-camera fallback. Try verified shared P010 then portable P010, then permitted lower-cost Direct Log modes, then proven hardware HDR10/HLG or clearly labeled processed 8-bit capture. Show reason and actual path before starting.
- **Acceptance** — Force missing RAW, unsupported CFA, failed Main10, bad pixels, rejected session and zero frames. Verify strict refusal and every permitted branch. Never silently replace a running take or label an ISP file sensor Log.

### P12 — Rust processing boundaries · P01–P06

- [ ] 🟨 In progress · Rust priority exposure controller and offline motion integration added.
- **Implementation** — Move pure crop, timing statistics, capability scoring, curve and matrix generation, motion and exposure math into turtle-core when profiling supports it. Batch JNI data. Keep Camera2, Android permissions, surfaces and MediaCodec in Java, and demosaic on GPU.
- **Acceptance** — Run Java/Rust parity fixtures for each migrated function, measure JNI overhead, thread contention, allocation and end-to-end throughput. Revert slower implementations.

### P13 — RAW compression and export throughput · B14, B22

- [ ] 🟨 In progress · Desktop exporter now uses optimized Rust reader and platform-specific executable name.
- **Implementation** — Profile existing bit packing against same-color predictor tiles on multiple workers. Preserve ordered writes, bounded memory, legacy files and uncompressed fallback. Evaluate Rust DNG packing against both current exporters.
- **Acceptance** — Round-trip RAW10 and RAW16 dark, bright, noisy and motion sequences bit-for-bit. Record compression ratio, MB/s, peak RAM and drops. Keep new formats versioned with readable desktop and phone decoders.

## 0.2 — Computational cinematography

See [v0.2 implementation notes](V020.md) for code changes, limitations and test results since v0.1.9. Existing evidence from earlier builds is historical.

### M01 — Motion clocks and calibration · P12

- [ ] 🟨 In progress · Offline stationary gyro bias and noise estimation with clock rejection. Gyro calibration and reset in Lens. Gravity alignment and sensor clock qualification pending.
- **Implementation** — Map gyro, accelerometer, gravity, camera exposure midpoint and rolling-shutter timing onto one clock. Add a stable-surface calibration screen. Compute three-axis bias, noise, sampling frequency, gravity alignment, level offset and timestamp stability. Reject motion, save per device and provide Reset.
- **Acceptance** — Replay stationary data, isolated spikes, sustained motion, jitter and missing sensors. Verify bias reduction, moving-sample rejection, repeatability, persistence and reset. Check horizontal, vertical and overhead level against a reference.

### M02 — Rust electronic stabilization · M01

- [ ] 🟨 In progress · Rust trajectory filter receives batched gyro samples. Direct Log shader applies corrections. Validate real motion.
- **Implementation** — Integrate timestamped angular motion in Rust. Smooth the reference trajectory, limit correction to valid margins and quantize stable shifts. Send per-frame transforms to the GPU. Feed the same crop to recording and Output. Allow in-memory gyro use with motion logging off.
- **Acceptance** — Replay zero motion, drift, impulses, shake and continuous pans. Require stationary crops to stay fixed, reduced residual shake, no exposed borders and no motion files when logging is off.

### M03 — Stabilization controls · M02

- [ ] 🟨 In progress · Direct Log gyro, strength, crop margin, smoothing and OIS selection. Calibration controls added. Validate on a stable surface.
- **Implementation** — Offer Off, OIS only, EIS and Hybrid with sensor-dependent reasons. Add 0–100% strength, 5–30% crop allowance, 0–100% smoothing, stabilization preview and calibration shortcut. Prevent conflicting HAL stabilization.
- **Acceptance** — Verify sliders affect the recorded transform, zero strength has zero correction, crop limits hold and OIS requests reach supported lenses. Compare disabled sensors, preview toggling and hybrid behavior.

### M04 — Pans and horizon correction · M01–M03

- [ ] 🟨 In progress · Auto, locked and follow time constants plus low and full horizon adjustment. Validate axes.
- **Implementation** — Add Automatic, Locked and Follow pan behavior plus Off, Low and Full horizon correction. Distinguish intentional movement from shake. Keep the visual level independent of baked correction and orientation lock.
- **Acceptance** — Pan at multiple speeds, cross orientation boundaries, tilt slowly, stop abruptly and point overhead. Check horizon error, smooth transitions, fixed file orientation and stable framing.

### M05 — Rolling shutter correction · M01–M03

- [ ] 🟨 In progress · Sensor skew drives row-wise gyro correction when frame timing is present. 1080p24 file decoded with the option enabled. Skew accuracy unmeasured.
- **Implementation** — Estimate row exposure time from sensor skew, timestamp and crop origin. Interpolate gyro rotation per row or mesh band. Combine with stabilization in one GPU sampling pass. Disable with a reason when timing is unreliable.
- **Acceptance** — Film vertical lines during fast pans in both directions. Compare line slope and wobble with correction off/on, test missing skew and benchmark added GPU cost.

### M06 — Continuous Direct Log zoom · M02, P01

- [ ] 🟨 In progress · Direct Log applies phase-aware digital crop in the GPU shader. Raw files unchanged. AF needs validation under motion.
- **Implementation** — Implement even-aligned Bayer crop mathematics in Rust. Combine aspect, native crop, stabilization margin and zoom before demosaic. Share transforms with Monitor, Output, remote view and AF coordinate mapping. Preserve original Bayer samples in RAW files.
- **Acceptance** — Check all CFA layouts, odd crop requests, edge taps, all four orientations and concurrent stabilization. Compare landmark positions before, during and after a take against decoded output.

### M07 — Zoom operation and resolution feedback · M06

- [ ] 🟨 In progress · Log slider, pinch and double tap now use digital zoom up to 4×. Paired zoom 1× to 2× to 1× during FP16 capture. Precise framing and resolution feedback pending.
- **Implementation** — Add logarithmic slider, pinch, supported presets, double-tap reset, speed, A/B endpoints and timed ramps. Throttle updates to one per frame through zoom JNI. Display 1:1 pixel limit and upscaling indicator from actual remaining sensor area.
- **Acceptance** — Check 4096→3840 gives about 1.067× horizontal headroom before other crops. Verify monotonic motion, mid-ramp reversal, no jumps, stable FPS and correct limits with stabilization.

### E01 — Independent ISO and shutter · B05

- [ ] 🟨 In progress · Separate ISO and shutter selection and release. Check priority behavior across views.
- **Implementation** — Represent Auto, Shutter Priority, ISO Priority, Full Manual and Cinematic Auto independently. Convert angle to duration using actual sensor cadence. Maintain fixed 180° with automatic ISO, clamp by exposure range and anti-flicker policy.
- **Acceptance** — Verify 180° at native 25 fps yields 20 ms. Test 24/25/30/60, converted cadence, manual ISO with auto shutter, both manual and return to Auto. Compare requests with capture results.

### E02 — Automatic ISO controller · E01, P12

- [ ] 🟨 In progress · Rust damped exposure updates from sampled ISP luma. Average, center weighted and center spot controls added. Flicker qualification pending.
- **Implementation** — Implement timestamp-based exposure error, settling hysteresis, ISO bounds, transition speed, exposure compensation and highlight emergency handling in Rust. Support center, spot/tap and frame metering. Add maximum shutter duration and Auto/50/60 Hz anti-flicker.
- **Acceptance** — Run dark-to-bright ramps, static scenes, clipped lamps, backlit faces and flickering lights. Measure overshoot, settling time and flicker. Check ISO caps, shutter stability and manual overrides.

### E03 — Lock behavior · B04–B05, E01

- [ ] 🟨 In progress · Priority lock and temporary hold integration. Test all edits and refusals.
- **Implementation** — Keep independent AE, AF and WB holds. Allow tap metering without unintended ISO jumps. Preserve settled exposure from frame one, replace held values on edits, and restore prior state after stop or refusal.
- **Acceptance** — Test all lock combinations in Video, interval, RAW and Log, including fixed-focus and AE-only devices. Inspect first, changed and final frame metadata using test instrumentation.

### F01 — Focus modes and distance · B04

- [ ] 🟨 In progress · Approximate meter labels and focus timeout selector.
- **Implementation** — Offer continuous AF, single AF, tap and lock, manual, infinity and nearest focus. Support mid-take retap and manual handoff. Display meters from diopters with infinity and approximate calibration labels. Add adjustable peaking color and sensitivity.
- **Acceptance** — Test near/far objects and low contrast. Verify timeout recovery, fixed-focus reasons, reported distance and no missing frames around requests.

### F02 — Rack focus · F01

- [ ] 🟨 In progress · Selectable eased pull duration. A/B marks added for focus and zoom. Measure pull repeatability.
- **Implementation** — Store A/B and additional named focus points per lens. Interpolate in calibrated lens space with adjustable duration, speed and easing. Allow reversal, cancel, automation and tapping either endpoint during capture.
- **Acceptance** — Record A→B→A at several durations. Check metadata trajectory, endpoint repeatability, no discontinuity on interruption, and safe cancellation after a lens change.

### F03 — Focus breathing compensation · F02, M06

- [ ] 🟨 In progress · Near-focus crop compensation driven by lens diopters. Automatic per-lens calibration pending.
- **Implementation** — Calibrate field of view across focus distances per lens. Interpolate correction with zoom and EIS margins. Show resulting crop and disable where calibration is unavailable.
- **Acceptance** — Track fixed corner landmarks through a near-to-infinity pull. Measure residual framing change, margin and resolution cost with compensation on/off.

## 0.2 — Image quality and color

### Q01 — Bayer development quality · B07

- [ ] 🟨 In progress · Phase-aware bilinear path. Quality selector and high quality reduction pending.
- **Implementation** — Offer Performance with current sampling, Balanced with phase-aware area averaging, and High with filtered demosaic then bicubic or Lanczos reduction. Handle black/white levels, shading, edges and invalid pixels before color processing.
- **Acceptance** — Use all CFA phases, padded strides, native and cropped frames. Measure aliasing, false color, detail retention and 4K throughput. Compare against a high-precision CPU reference.

### Q02 — Spatial noise controls · B08

- [ ] 🟨 In progress · Overlapping spatial filter. Separate green, red/blue, shadow and edge controls added.
- **Implementation** — Implement Off, Low sensor-aware spatial, Medium bilateral and High spatial plus temporal. Use noise profile, ISO and black level to set thresholds. Expose luma, chroma, shadow strength and detail preservation independently for processed output.
- **Acceptance** — Measure dark-patch variance, flat-field seams, color bleed and edge response. Sweep controls individually, confirm untouched Bayer files and require measured cost before changing defaults.

### Q03 — Temporal noise reduction · Q02, M01

- [ ] 🟨 In progress · Bounded previous Bayer frame, range rejection and resets on gaps, gain, shutter, zoom and pressure. Motion and cut validation pending.
- **Implementation** — Add temporal strength, motion confidence and a bounded frame history. Reject disocclusions and scene changes. Reset on dropped frames, lens, exposure, zoom or orientation discontinuities. Fall back to spatial filtering under pressure.
- **Acceptance** — Test moving faces, hair, foliage, flashes, pans and scene cuts. Compare ghost trails, texture loss, GPU memory, sustained cadence and thermal behavior.

### Q04 — Highlight modes · B09

- [ ] 🟨 In progress · Off, neutral, channel and spatial reconstruction selectable. Chart validation pending.
- **Implementation** — Expose Off, Neutral highlights, Channel reconstruction and Spatial reconstruction. Estimate missing channels from reliable neighbor ratios. Handle fully saturated areas and keep the original sensor warning independent of recovery.
- **Acceptance** — Use single-, dual- and triple-channel clipping, bright skin and colored spotlights. Compare to bracketed references. Check for hue shifts, halos and abrupt transitions.

### Q05 — HDR and precision monitoring · B10, P03

- [ ] 🟨 In progress · FP16 processed monitor buffers and explicit SDR output label. FP16 reported during SM8475 capture. HDR display negotiation and full-resolution inspection pending.
- **Implementation** — Negotiate FP16 intermediates, 10-bit surfaces and appropriate display color spaces. Detect HLG/PQ display capability, transform to the panel gamut and provide a labeled SDR viewing transform. Add full-resolution 1:1 focus inspection.
- **Acceptance** — Compare SDR and HDR test patterns, black/white codes, range and gradient steps on capable and fallback screens. Verify monitoring changes leave encoded signal and tags intact.

### Q06 — Existing curve and gamut validation · B13

- [ ] 🟨 In progress · Rust forward formulas for transfer IDs 0–21. Independent gamut and source comparison outstanding.
- **Implementation** — Inventory every Profile.CURVE, GAMUT, DEFAULT_SPACE, shader branch and Rust label. Save authoritative document URL, revision, reference white, primaries, matrix direction, domain, transfer breakpoints and expected values for each. Build a double-precision reference before optimizing P04.
- **Acceptance** — Test black, toe on both sides, 18% gray, diffuse white, highlights, negative and out-of-range input, inverse round trips and primary patches. Check matrix order, chromatic adaptation, full/limited range, encoded tags, filenames and Resolve interpretation.

### Q07 — Additional transfer and gamut presets · Q06

- [ ] 🟨 In progress · ACEScc added as a clipped 10-bit approximation, AP1 default. Cineon and S-Log2 added. Remaining profiles require verified references.
- **Implementation** — Track Apple Log 2, Samsung Log, Cineon, Sony S-Log2, ACEScc, Blackmagic Film Gen 4 and Canon Log individually. Research each authoritative specification and compatible gamut. Append stable IDs, UI names, defaults, export mappings and reference transforms. Mark undocumented profiles blocked until validated.
- **Acceptance** — For each profile run Q06 vectors, persistence, migration, independent gamut override, actual file decode and grading import. Preserve old numeric settings and distinguish sensor emulation from mathematically defined transforms.

### Q08 — Exposure index and middle gray · E01, Q06

- [ ] 🟨 In progress · Processing EI and middle grey settings scale linear input separately from sensor ISO and exposure offset. Measure with chart.
- **Implementation** — Expose adjustable middle-gray mapping and exposure index distinct from sensor gain and linear log offset. Document where each acts. Preserve unclipped scene-linear values until the intended transfer stage.
- **Acceptance** — Sweep EI and offset with a gray ramp. Verify expected stops, noise behavior, headroom, clipping warnings and consistent values across preview, recording and export.

### Q09 — Sensor calibration and DCP · Q06

- [ ] 🟨 In progress · Persistent per-lens linear RGB correction matrix with validation and reset. Desktop DNG export accepts RGB matrix DCP tags. Android profile import remains open.
- **Implementation** — Store profiles per device and physical lens. Import custom input/output matrices and DCP profiles with explicit support for illuminants, calibration and forward matrices. Reject invalid or unsupported sections with reasons. Offer reset and compare views.
- **Acceptance** — Use synthetic primaries, singular matrices and dual illuminants. With a physical chart measure gray balance and color error under daylight and tungsten. Mark real-world calibration pending without a known target.

### Q10 — Tone mapping · Q06, Q09

- [ ] 🟨 In progress · Desktop studio.py view uses a local OpenColorIO configuration for AgX and ACES 2.0. Android display integration pending.
- **Implementation** — Add separately selectable ACES and AgX viewing/render transforms with documented versions, working primaries, exposure and display target. Separate scene-referred source, monitoring and baked export choices.
- **Acceptance** — Compare reference ramps, high-saturation patches and extreme highlights. Check finite output, neutral grays, lack of double tone mapping and matching preview/export transforms.

### Q11 — LUT library and color contracts · B12–B13, Q06

- [ ] 🟨 In progress · Named saved LUTs, selection and removal plus generated LogC3 conversion. Complete input/output contracts pending.
- **Implementation** — Manage named, persistent LUTs with strength, preview, replace, remove, bypass and explicit input/output gamut, curve and domain. Support 1D, shaper + 3D, custom domains, 65-point cubes, PNG strips, Hald and .3dl. Use high-precision interpolation. Supply generated S-Log3, LogC3 and HLG to Rec.709 conversions.
- **Acceptance** — Test identity, channel swap, nonlinear and non-unit domains, malformed files, cold launch, same-name replacement and monitor-only versus baked output. Compare CPU/GPU interpolation and verify baked output naming and tags.

## 0.2 — Post-production, desktop and recovery

### D01 — Clip library and playback · B24

- [ ] 🟨 In progress · Desktop catalogue groups exact sidecar names and reads duration and gaps. Phone library groups RAW sidecars. Validate naming and orphan recovery.
- **Implementation** — Group segments, RAW reports, audio and optional motion by exact take ID. Show thumbnail, actual size, duration, path, profile, gap count and recovery state. Add scrub, frame stepping, playback, reveal/share and confirmed deletion with explicit sidecar scope.
- **Acceptance** — Import old and new takes, similar names, missing reports and interrupted segments. Check seek, grouping, rotation, deletion isolation and source preservation.

### D02 — On-device RAW development · Q01–Q11

- [ ] 🟨 In progress · On-device RAW frame selection, full-file-resolution development with shading correction, exposure, warmth, persistent recipe and PNG save. Full sequence development pending.
- **Implementation** — Read versioned RAW16 and packed/compressed RAW10 streams, match reports by timestamp, restore phase, crop, black/white, shading, WB and calibration. Reuse the live color pipeline for non-destructive development. Save editable per-clip settings.
- **Acceptance** — Round-trip full, half, quarter and cropped takes through phone and desktop CinemaDNG plus WAV. Compare Bayer samples and metadata exactly. Handle missing rows, corrupt tails and partial export without damaging originals.

### D03 — Video renderer and grading · D01–D02

- [ ] 🟨 In progress · studio.py renders FFmpeg video recipes. Full color-managed editor pending.
- **Implementation** — Accept RAW, Log and HDR video. Decode timestamped frames, choose input gamut/transfer and output space, and expose exposure, highlights, shadows, Kelvin, tint, denoise, sharpening, highlight recovery, LUT import and strength. Preview edits before export.
- **Acceptance** — Compare rendered charts against Q06 and the same live settings. Test rotated, variable-rate, silent and segmented inputs. Verify no double transfer or accidental source overwrite.

### D04 — Editing, trimming and stills · D03

- [ ] 🟨 In progress · Desktop in/out ranges and PNG extraction. Verify timing and audio.
- **Implementation** — Add frame-accurate in/out points, clip trimming, before/after view and full-resolution still extraction. Decode from the prior keyframe and align audio cuts to actual sample time.
- **Acceptance** — Trim across GOP and segment boundaries, including non-keyframe starts. Check first and last frames, still orientation, duration, waveform alignment and seek behavior.

### D05 — Delivery settings · D03–D04

- [ ] 🟨 In progress · Desktop fit, crop, mute, audio gain, AVC, HEVC and Main10 recipes. Check encoder availability.
- **Implementation** — Offer original, 4K, 1440p, 1080p and 720p sizes with explicit crop/fit. Query HEVC Main10, HEVC and H.264 encoders. Support MP4, CinemaDNG sequence, WAV and stills. Offer original audio, mute and gain. Preserve appropriate rotation, color and timebase metadata.
- **Acceptance** — Decode every supported combination on the qualification matrix. Verify true bit depth, resolution, range, audio channels, clipping, trim sync, metadata and clear reasons for unavailable combinations.

### D06 — Background export queue · D05, B14–B15

- [ ] 🟨 In progress · Android foreground queue for sync-frame copies with manual retry. Full transcode queue pending.
- **Implementation** — Persist job input permissions, edit revision, target, progress and temporary destination. Use a visible background job with progress, cancel, retry and safe restart from a verified checkpoint. Check reserve and prioritize active capture.
- **Acceptance** — Queue mixed jobs, interrupt during decode, encode and publish, revoke access and fill storage. Confirm cancellation releases resources, restart avoids duplicates and originals survive.

### D07 — Post stabilization · M01–M06, D03

- [ ] 🟨 In progress · Rust motion solver accepts frame midpoint and skew. Desktop SDR review renderer added. Validate geometry and synchronization.
- **Implementation** — Allow saved gyro, accelerometer and GCSV input. Align motion to exposure timestamps and apply editable smoothing, crop, horizon and rolling shutter correction. Explain missing motion data on clips recorded without it.
- **Acceptance** — Compare known motion against live correction and a Gyroflow import. Verify offset, drift, crop, absent files and unchanged audio length. Respect RAW-only motion logging by default.

### D08 — Desktop companion · D01–D07, P13

- [ ] 🟨 In progress · Desktop catalogue, checked resume, DNG, motion and batch video commands. Mounting pending.
- **Implementation** — Extend traw, traw_to_dng.py and remote_capture.py with a Windows/macOS workflow to browse or mount takes, transfer with resume and checksums, inspect metadata, batch-develop RAW and export CinemaDNG, WAV or graded video. Share Rust processing and versioned edit recipes.
- **Acceptance** — Read legacy and current files, interrupted laptop transfers and large takes on both platforms. Compare phone/desktop frame counts, decoded samples and colors. Confirm failed transfers preserve both copies and pairing secrets stay local.

### D09 — Fragmented MP4 and single-file delivery · B23–B24

- [ ] 🟨 In progress · Desktop fragmented MP4 export and complete-fragment prefix recovery. Recording journal and Android muxer pending.
- **Implementation** — Prototype a journaled initialization segment and keyframe-aligned fragments with continuous video/audio timestamps. Checkpoint durable offsets. Recover through the last complete fragment and finalize one file, with automatic compatible remux when required. Retain current verified join fallback.
- **Acceptance** — Kill during initialization, fragment write, checkpoint, finalization and remux. Test over 4 GiB and 30 minutes. Verify playable prefix, no repeated or missing boundary samples, retained parts until verification and one final library entry.

### D10 — Join efficiency · D09

- [ ] 🟨 In progress · First endurance join verified 43,236 frames across three segments. Read 5.984 s, write 47.889 s, hash 19.391 s, sync below 1 ms. Comparison pending.
- **Implementation** — Profile read, write, hashing, sync and publication separately. Compare the existing bounded digest pipeline with fragment finalization on the same source. Avoid redundant copies where verification and interoperability survive.
- **Acceptance** — Measure wall time, peak temporary space and battery on identical 2 GB and larger inputs. Verify counts, end timestamps, sample hashes and recovery after interruption. Publish matched before/after numbers.

## Release gates — apply to every affected milestone

### G01 — Host and build checks

- [ ] 🟨 In progress · Host suite and both APK builds passed. See ROADMAP_RUN.md. v0.1.8 published. Repeat for each candidate.
- **Implementation** — Run locked core tests, strict Clippy, standalone UI tests, Java ProfileTest and FramingTest, Python discovery, remote control checks, debug build and signed ARM64 release. Verify signing identity, increasing version code and package ID.
- **Acceptance** — Record toolchains, commands, test counts and logs. Treat an empty host UI suite as missing evidence. Install over the previous release with settings and media intact.

### G02 — Cross-device qualification

- [ ] 🟨 In progress · SM8475 Android 15 only. Other device families not run.
- **Implementation** — Run the release APK on SM8475, SM7635, MediaTek and Samsung Exynos devices. Include Adreno and Mali, low-memory and HDR/SDR screens, front/rear, logical and physical lenses. Probe capabilities before each run.
- **Acceptance** — Publish a matrix by device, OS, route and lens with pass, fail, unsupported or unrun. Verify shared and copy paths, pixel layout and fallback reason. Never extrapolate one chipset result to another.

### G03 — Independent frame and timing analysis

- [ ] 🟨 In progress · Seven MP4s decoded with frame timestamps, four with adjacent pixel hashes. Moving clock not used.
- **Implementation** — Use a moving clock or unique-frame chart. Record requested, sensor, submitted, encoded, saved and decoded counts. Trace timestamps, worst gap, duplicate frames, queue peaks and first divergence. Keep intentional sampling separate.
- **Acceptance** — Decode every qualification clip. Check unique-frame cadence, real FPS, file dimensions, duration, rotation, sync frames and segment boundaries. Claim zero loss only for a specified run with matching evidence.

### G04 — Color and RAW correctness

- [ ] 🟨 In progress · 10-bit decode, host DNG checks and 219 phone RAW CRCs with matching timestamps. Color chart and sensor ramp validation outstanding.
- **Implementation** — Generate synthetic CFA charts, flat fields, ramps and padded P010 buffers. Compare CPU references, GPU readbacks and independently decoded files. Inspect HEVC Main10, color tags, transfer, gamut and range with a second tool.
- **Acceptance** — Require every active luma and chroma sample written and no plane spill. Inspect frames 1, 2 and 100, verify overlays absent, RAW round trips exact and measured color error reported separately from chart-free tests.

### G05 — Audio and motion clocks

- [ ] 🟨 In progress · AAC durations compared with video. No clap test or drift measurement.
- **Implementation** — Record visible claps at beginning, middle and end. Compare waveform transients with decoded frames and AAC priming, test mic on/off, stereo, external mic removal, gain, WAV and remote audio. Check motion timebase against sensor events.
- **Acceptance** — Proposed sync target is within one video frame at all three points with no accumulated segment jump. Report offset and drift in milliseconds, separate meter latency and preserve sample counts through drops.

### G06 — Endurance and performance

- [ ] 🟨 In progress · SM8475 4K24 Direct Log completed three 30-minute takes with one cooldown and retry, 129,684 frames. Other modes, 100 cycles and high-rate targets remain open. See ROADMAP_RUN.md for measured durations.
- **Implementation** — Start with 10 seconds per mode, then two consecutive 60-second takes with background recording off/on. Run 10-minute 1080p and 4K tests, 100 start/stop cycles and three 30-minute takes for each claimed sustained mode. Qualify high-speed bursts separately.
- **Acceptance** — Record battery, thermal status, headroom, time to first drop, CPU/GPU time, memory, disk throughput and measured bitrate at supported 120/200/400 Mb/s targets. Decode and apply G03–G05. Label thermal and duration limits.

### G07 — Fault injection and recovery

- [ ] 🟨 In progress · Home during Direct Log, background off, 50/50 finalized. Returned ready. Other interruptions untested.
- **Implementation** — Test Home, locked screen, notification Stop, call, camera contention, rotation during start/record/save, split-screen, folding, low battery, low/full disk, overheating simulation, unplugged mic, process death, force-stop, reboot and laptop loss.
- **Acceptance** — Verify reason, preserved data, orientation, preview recovery, local and laptop alert behavior. Distinguish force-stop of all processes from camera-process death. Check retry and second launch for duplicate files.

### G08 — Controls and visual regression

- [ ] 🟨 In progress · Paired script changed and restored 67 values. Physical UI tests pending.
- **Implementation** — Screenshot every panel and mode in portrait and landscape, both rotations. Tap each control and drag every slider. Confirm matching phone and remote state, accessibility, disabled reasons and persistence. Check tap/hold, volume keys, countdown, haptics and touch lock.
- **Acceptance** — Require readable text, 48 dp targets, no overlap, one record button and an observable state or output change. Retest live AF, ISO, shutter, torch, zoom, WB, clipping and level against actual results.

### G09 — Comparative measurements

- [ ] 🟨 In progress · SM8475 1080p24 shared versus portable P010. One 242-frame run each. Repeats and comparisons to other apps are outstanding.
- **Implementation** — Benchmark one change at a time with matched scene, lens, resolution, FPS, codec, thermal starting point and storage. Compare TurtleCam baseline/candidate and, where available, MotionCam Pro RAW versus RAW and Log versus Log, plus Aether Direct Log.
- **Acceptance** — Repeat runs and report median, worst case, setup differences, actual FPS, drops, first drop, heat, battery and numerical error. Retain optimizations only when benefits survive quality and reliability checks.

### G10 — Regression and release evidence

- [ ] 🟨 In progress · Evidence recorded for this local release candidate. Release gate remains open.
- **Implementation** — Exercise the preserved workflows below. Update README, FEATURES, STATUS, CHANGES, UI_GUIDE and FIELD_TEST where behavior changes. Verify APK, checksum, controller, GitHub updater, offline launch, decline, interrupted download and signature rejection.
- **Acceptance** — Link raw evidence and list every failure, untested configuration and known limitation. Check artifact digests against the signed local files and restore test settings. Publish only when authorized.

## Reference and compatibility checklist

Maintain these existing paths as release fixtures. Use each row with G01–G10 and retain legacy preference IDs and file readers.

| Workflow | Required regression |
|---|---|
| Video, Photo, Burst, Time-lapse | Record and replay ordinary video, single DNG and burst sequences. Check interval cadence, audio policy and immediate Stop. |
| Continuous RAW | Test full, half and quarter, crop, uncompressed and lossless packing, audio, RAW-only CSV, optional motion off by default, shot report matching and camera-to-desktop export. |
| Direct Log | Test every curve, gamut, transfer lock, sensor size and preset, monitor-only and baked LUTs, 25 fps conversion, sensor metadata matching and no CSV for MP4. |
| Lens and camera HUD | Preserve camera selection, zoom, focus, calibrated level, frame guides, grid, false color, zebra, peaking, histogram, desqueeze, tint, Kelvin, edge enhancement, exposure controls and stereo meters. |
| Remote and laptop | Exercise paired control of all supported settings, live lossless preview, local and laptop RAW destinations, sampled rates, disconnect recovery and acknowledged frame counts. |
| Background and alerts | Preserve live foreground preview with background mode enabled. Check screen lock, app switching, notification Stop, dimming, battery settings, separate watchdog process, configurable flash, vibration, notifications and laptop heartbeat. |
| Media and updates | Verify library and sidecars, confirmed deletion, on-device DNG export, automatic segment joining, retry after crash, presets, installation over prior builds and GitHub update approval. |

### Profile inventory for Q06

Create one evidence row per transfer and per gamut. Test all allowed combinations with synthetic vectors and each default pairing with a decoded device clip. Verify disabled combinations show the reason.

- Existing transfers — S-Log3, HLG, PQ 1000, Rec.709, Linear, ARRI LogC3, Apple Log, ACEScct, DaVinci Intermediate, ARRI LogC4, sRGB, Gamma 2.2, Gamma 2.4, V-Log, RED Log3G10, F-Log, F-Log2, Canon Log 2, Canon Log 3, Blackmagic Film Gen 5 and Gamma 2.6.
- Existing gamuts — BT.2020, BT.709, S-Gamut3.Cine, ARRI Wide Gamut 3, ACES AP1, DaVinci Wide Gamut, ARRI Wide Gamut 4, P3-D65, Adobe RGB, S-Gamut3, V-Gamut, REDWideGamutRGB, Cinema Gamut and Blackmagic Wide Gamut.
- Proposed profiles — see Q07. Keep Apple Log distinct from Apple Log 2, ACEScc from ACEScct and Sony S-Gamut3 from S-Gamut3.Cine.

### Where to implement and compare

| Area | TurtleCam | Aether reference at the pinned revision |
|---|---|---|
| Camera and capabilities | android/Capture.java, Controls.java, Profile.java, Probe.java | CameraEngine.kt, CameraCapabilities.kt, LensSettings.kt |
| Image pipeline | android/RawEncoder.java, GpuPreview.java, SharedInput.java, Lut.java, Framing.java | BayerGpuProcessor.kt, BayerCropMath.kt, FrameGeometry.kt, ColorPipeline.kt |
| Timing and storage | android/SurfaceVideo.java, RawWriter.java, SyncAudio.java, JoinService.java, RecordingWatch.java | BayerLogRecorder.kt, TenBitRecorder.kt, RecordingPath.kt |
| Motion and exposure | android/MotionLog.java, core/src, mobile/src/raw_bridge.rs | RustEis.kt, GyroCalibration.kt, AutoIsoController.kt, TapFocusLogic.kt, rust/aether-core/src/lib.rs |
| UI, playback and export | mobile/src/ui, android/ClipDng.java, traw_to_dng.py, remote_capture.py | MonitorOverlayView.kt, RenderActivity.kt, RenderEngine.kt |

[Aether Android sources](https://github.com/leunami-onyx/aether-lens-pro/tree/2c2e4d2d2d95db74613a81415fa388ce78f356cf/app/src/main/java/com/leunami/aetherlens) · [Rust sources](https://github.com/leunami-onyx/aether-lens-pro/tree/2c2e4d2d2d95db74613a81415fa388ce78f356cf/rust/aether-core) · [License](https://github.com/leunami-onyx/aether-lens-pro/blob/2c2e4d2d2d95db74613a81415fa388ce78f356cf/LICENSE)

Use the reference for design comparisons. Preserve applicable copyright and MIT notices when reusing code. Validate profile constants from original technical documents. Aether's results belong to its tested devices and configurations.

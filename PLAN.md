# TurtleCam production plan

See the [source review and prioritized implementation plan](REFERENCE_PLAN.md) for the next recording, calibration, compatibility and replay improvements.

Decision: GPUI Mobile for Android and an independent Rust engine. Initial validation targets ARM64 Android 13+ and the rear main camera. Expand by measured support. RawCine is the assumed third reference alongside MotionCam Pro and Blackmagic Camera. These are workflow targets. Proprietary integrations require separate access.

## Architecture and invariants

- One Rust workspace. Keep policy, state transitions, frame accounting and file recovery testable on desktop. Android owns permissions, activity, surface handles and MediaStore. Use Camera2 NDK or a small Java bridge where Android APIs require it. Keep unsafe ownership in adapters.
- GPUI submits commands and renders immutable snapshots. A serialized controller owns session transitions. Assign generation IDs to asynchronous calls, ignore stale completions and unwind resources in reverse acquisition order. Recording starts only on recorder confirmation. Stop drains encoded output, closes files and confirms publication before showing success.
- Camera callbacks transfer buffer leases and timestamps to bounded queues. Return leases on completion or error. Never hold a camera buffer waiting on UI. Drop stale preview work first. Report capture gaps and terminate cleanly on sustained recorder overload. Keep sensor, audio and presentation clock conversions explicit.
- Prefer independent preview and encoder surfaces. Benchmark shared GPU imports only after validating surface composition. Monitoring LUTs, scopes and guides never affect recorded pixels unless the operator explicitly enables baking.
- Keep advertised, verified and sustained profiles separate by build fingerprint, lens, stream set, format, codec, frame rate and storage target. Invalidate results on OS or pipeline changes.

## Experiments in order

Record device, build, command, raw metrics, observed failures and decision for each run. A host test cannot certify a camera mode.

1. **Toolchain and GPUI**. Pin upstream commit and lock dependencies. Build a minimal ARM64 APK. Check launch, touch, insets, orientation and 20 pause/resume cycles. If the stock host fails isolate upstream failures before forking.
2. **Probe**. Request camera at use time. Enumerate logical and physical lenses, RAW sizes, durations, concurrent outputs, manual ranges, stabilization and encoder profiles. Open a repeating session and compare requested ISO, exposure, focus and FPS with capture results. Exercise denied and revoked permission.
3. **Composition**. Test transparent GPUI above SurfaceView with moving imagery, rotation, aspect fit, tap coordinates and surface loss. Measure latency and memory. If alpha or ordering fails, prototype external texture import with explicit fences. Reject CPU frame uploads for sustained capture.
4. **Standard recording**. Start at SDR AVC 1080p30 where available. Feed a hardware encoder and mux AAC with monotonic timestamps. Inspect decoded duration, orientation, color tags, frame counts and clap sync. Test silent capture, calls, low space and stop during startup.
5. **RAW and GPU**. Benchmark RAW10, RAW12 and RAW_SENSOR separately with stride and black level metadata. Compare Vulkan output with CPU reference charts. Measure import support, bandwidth, queue depth, heat and battery at 24/30/60 where exposed. Fall back to measured lower modes.
6. **Storage and recovery**. Compare internal and removable storage with incompressible data. Interrupt at every chunk boundary, disconnect SSD and simulate short writes. Recover complete frames without changing the source. Benchmark compression ratio versus CPU and heat before choosing a format.

## Delivery phases

### 0. Foundation
Create reproducible build scripts, host tests, Android debug build, diagnostic log and experiment ledger. Verify clean checkout and pin transitive versions. Keep signing keys outside the repository.

### 1. Capture vertical slice
Complete experiments 1–4. Provide live view, record/stop, elapsed time, storage warning, visible errors and playback from MediaStore. Cover restart, lens unavailable, screen lock, process death and repeat takes. Block incompatible changes during recording.

### 2. Professional operation
Add lens selection, shutter angle/speed, ISO, EV, manual focus and timed A/B pulls, temperature/tint, exposure and focus locks, zoom, stabilization, presets and screen lock. Show actual applied values. Add HEVC, bitrate, variable frame rates and 10-bit HLG only after per-mode validation. Add microphone routing, meters, clipping alerts, gain where supported and headphone monitoring. Test USB audio removal.

### 3. Monitoring
Implement frame guides, horizon, desqueeze, magnification, zebras, peaking, histogram, waveform, RGB parade, vectorscope and false color. Parse bounded .cube LUTs. Test synthetic ramps and compare clean recordings with overlays enabled and disabled. Validate external display and clean feed separately.

### 4. RAW workflow
Complete experiments 5–6. Implement bounded pre-roll, burst, stills, time-lapse, continuous RAW, gyro and per-frame metadata. Evaluate existing containers first. If custom chunks are needed publish format, checksums, indexes and recovery reader. Round-trip CinemaDNG through an independent decoder. Include proxies and shot reports.

### 5. Real-time RAW processing
Calibrate black and white points, shading, defects, demosaic, white balance, color matrices, highlight handling and temporal noise reduction. Validate with charts across illuminants. Add documented Log curve, Rec.709 monitoring, wide gamut and HDR transforms. Verify 10-bit encoder input, range and metadata against decoded reference clips. Benchmark gyro stabilization and crop.

### 6. Production workflows
Add media review, metadata, timecode, sidecars, proxy export and shared Rust desktop conversion. Validate multi-device clock drift. Develop authenticated remote control and preview, opt-in resumable cloud sync and desktop GPUI tools independently. Test disconnects, pairing revocation and offline operation. Track feature parity by device and workflow.

### 7. Release qualification
Run formatting, lint, host tests, ABI builds, Android instrumentation and dependency/license review in CI. Check 16 KB page compatibility, privacy disclosures, permission minimization, accessibility, release signing and upgrade paths. No publishing or external uploads during development.

Proposed gates per supported profile: three 30-minute real-device takes, zero unexplained frame loss, monotonic timestamps, end-to-end A/V drift under one frame, bounded memory, no crashes or ANRs, playable files after normal stop and explicit errors on failures. Run 100 short start/stop cycles, thermal throttling, storage exhaustion, unplug and interruption tests. Test multiple GPU families before claiming broad compatibility. Keep failed modes disabled. Stage internal, closed beta and production releases with rollback builds and anonymized opt-in diagnostics.

## Evidence

At planning time the workspace was empty. Android SDK 34–36, NDK 28 and Rust ARM64 target were present. ADB reported no device. No device gate has passed. Track subsequent results in STATUS.md.

# TurtleCam remaining work

Start from [v0.1.8 measurements](ROADMAP_RUN.md). The next release is **v0.1.9**. **v0.2** includes all other known work, including the former image-quality and post-production milestones. Leave v0.3 unassigned until later research.

The [master roadmap](MASTER_ROADMAP.md) holds the individual checkboxes, implementation steps and tests. This file groups them in delivery order. The 86 IDs cover 42 v0.1.9 tasks, 34 v0.2 tasks and 10 checks repeated for both releases. Some tasks need only validation on specific configurations. Others still need code.

## v0.1.9 — Reliable capture and performance

### 1. Protect the take

| IDs | Remaining work | Evidence needed |
|---|---|---|
| B06, B20–B22, R01 | Check battery, heat and storage even during frame stalls. Account for CQ, crop, remote capacity, queue drain and available memory. | Compare estimates with actual bytes. Exercise low power, thermal limits, slow storage and memory pressure. Verify a usable saved take and the configured reserve. |
| B14–B15, B23–B24, R02, R05 | Persist unfinished RAW writes, bound worker shutdown, distinguish slow saving from a hang and quarantine damaged media. Report failure reasons and alert the operator. | Stall a worker, kill during save and join, then relaunch. Decode recovered files, check alerts and confirm no duplicate publication or loss of source segments. |
| B16–B19 | Make Stop, Continue and Step down consistent across disk and laptop paths. Handle RAW16 and the smallest supported size. | Inject one gap, sustained overload and disconnects. Verify drop counts, unchanged current-file format and a strictly cheaper next take or an explanation. |

### 2. Make the viewfinder trustworthy

| IDs | Remaining work | Evidence needed |
|---|---|---|
| B01, B11–B13, R03–R04 | Verify clipping before grading, independent overlays, explicit fallback and refreshed LUTs. Separate normal Monitor, processed Output and graded inspection. | Compare framing and sensor masks against recorded charts with zoom, rotation, zebra, peaking and LUT changes. Confirm aids never enter the file. |
| B02–B03, P02–P03 | Reduce idle work and switching delay. Check shared textures against the copy fallback and discard stale frames. | Repeat 50 switches, compare latency and power with the 1.246 s baseline, check pixel agreement and recording cadence. |
| B04–B05 | Finish AF timeout, unlocked tracking and temporary exposure restoration checks. | Move a hand near and far without tapping. Force failed scans, retap, lock, unlock, stop and reopen. Check manual settings survive. |
| B07–B10 | Correct demonstrated aliasing, spatial seams, highlight color loss and inaccurate Output labels. Establish reference images for v0.2. | Compare 720p and 1080p charts, saturated colors and gradients against reference samples. Record display precision and scale. |

### 3. Qualify speed per device

| IDs | Remaining work | Evidence needed |
|---|---|---|
| P01, P07–P09 | Match lens, sensor timing, session type, encoder and playback rate. Include 120, 240 and 480 fps only where supported. | Decode a moving target, count unique frames, check measured cadence, real-time audio and silent slow-motion duration. Explain unsupported combinations. |
| P04–P06 | Compare transfer lookup precision and speed on GPU, reject stale shader caches and add thermal hysteresis to adaptive preview. | Compare all 22 curves with analytical output, cold and warm starts, frame times, drops and temperature. |
| P10–P13 | Validate preflight recommendations and recording-path fallback. Benchmark Rust processing, lossless RAW and export throughput. | Compare shared and portable input on identical scenes. Preserve chosen size and transfer, verify RAW round trips and invalidate stale device profiles. |

**Release decision.** Run the shared checks below. The three half-hour SM8475 Direct Log runs provide a baseline for one configuration. Repeat on the candidate and investigate the 56.7 ms worst decoded interval, cooldown requirement and achieved bitrate.

## v0.2 — All remaining known features

### 1. Motion and camera controls

| IDs | Remaining work | Evidence needed |
|---|---|---|
| M01–M05 | Add on-device gyro calibration. Validate Rust stabilization, hybrid OIS/EIS, pan response, horizon correction and row timing. | Compare static, walking, panning and rolling-shutter targets with stabilization off and on. Check drift, edge exposure and clock alignment. |
| M06–M07 | Finish smooth Direct Log zoom ramps, crop and resolution feedback, and focus mapping under motion. | Compare preview and decoded framing through 1×–4× and back. Confirm unchanged Bayer files. |
| E01–E03 | Complete independent shutter and ISO priorities, metering modes, flicker handling and lock transitions. | Step between dark and bright scenes under 50/60 Hz lighting. Check held and automatic axes per frame and after reopening. |
| F01–F03 | Validate distance labels, add named focus marks and repeatable timed pulls, calibrate breathing compensation per lens. | Repeat near/far pulls at different speeds. Measure endpoints, framing changes and continuity. |

### 2. Image quality and color

| IDs | Remaining work | Evidence needed |
|---|---|---|
| Q01–Q04 | Finish selectable demosaic and CFA-aware reduction, separate luma/chroma denoising, temporal rejection and highlight reconstruction. | Test detail, motion, cuts, noise and saturated highlights. Compare against v0.1.9 fixtures and verify RAW samples stay unchanged. |
| Q05–Q08 | Complete HDR negotiation, FP16 monitoring and full-resolution inspection. Verify existing curves and gamuts before adding remaining profiles. Calibrate EI and middle gray. | Use independent vectors, ramps, gray and color charts. Compare monitor, decoded values and tags, including SDR fallback and baked LUTs. |
| Q09–Q11 | Add DCP import, on-device tone mapping, graded Output and explicit LUT input/output rules. | Check per-lens persistence, invalid profiles, shaper plus cube, monitor-only and baked exports against reference renders. |

### 3. Post-production and delivery

| IDs | Remaining work | Evidence needed |
|---|---|---|
| D09–D10 | Implement recoverable fragmented MP4 on Android and benchmark single-file delivery against joining. | Interrupt at fragment boundaries, recover and decode. Compare timing, temporary storage, A/V continuity and finalization time. Retain originals until validation. |
| D01–D02 | Group takes and sidecars in the phone library. Extend half-size frame development to full-resolution RAW sequences with shading and saved adjustments. | Reopen and scrub clips, validate DNG geometry, compare desktop and phone renders, verify WAV alignment. |
| D03–D05 | Finish in-app grading, color conversion, frame-accurate trimming, stills and export settings. | Resolve the desktop 1 s trim yielding 1.083 s container duration. Check exact frame boundaries, audio, geometry and color tags. |
| D06–D08 | Add resumable Android background exports, integrate post stabilization and complete desktop RAW processing, mounting and batch workflows. | Cancel, restart and resume jobs, disconnect storage, compare stabilized output and verify cross-platform exports. |

**Release decision.** Repeat the shared checks on the integrated capture and export pipeline. A desktop prototype does not satisfy an Android acceptance test.

## Shared checks for both releases

- **G01–G02** — Run host suites, debug and signed release builds. Record device, lens, OS, chipset and unsupported modes across Snapdragon, Exynos and MediaTek.
- **G03–G05** — Decode every test frame, check timestamps and duplicate images, validate RAW and color charts, measure clap offset, drift and motion clocks.
- **G06–G07** — Run 100 start/stop cycles and three 30-minute takes per target mode. Exercise calls, lock, background, mic loss, storage limits, heat, crashes and recovery. Keep aborted attempts in the report.
- **G08–G09** — Test physical controls, remote controls, orientation and every panel. Verify launch notification prompts after denial. Compare equivalent scenes, formats, heat and frame drops with reference apps.
- **G10** — Attach evidence to each ID in the master roadmap. Record failures, untested cases and hardware limitations separately. Publish only claims supported by the candidate build.

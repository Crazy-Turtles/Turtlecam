# TurtleCam 0.2.0

TurtleCam 0.2.0 for ARM64 Android

- Select **MP4 · Fragmented** for single-file Video and Direct Log recording. On restart, recovery can preserve complete fragments. The unfinished tail may be lost. Segments with automatic join remain the default.
- Choose **FP16 / Auto HDR** in Direct Log and use Output with HLG or PQ without a monitor LUT. Compatible displays can use 10-bit HDR. Check the HUD for fallback.
- In Clips, edit an SDR MP4 and choose **Render SDR grade** for frame trimming, exposure, contrast, saturation, optional LUT and AVC or HEVC export. HDR grading is unsupported.
- Added Direct Log sampling options and optional DCP matrix import for DNG export. DCP look tables are not applied.

On a Xiaomi 22081212UG running Android 15, short fragmented 24 fps clips decoded without estimated missing frames. 4K HLG yielded 246 frames, 4K PQ 241 and 1080p Video 158. A forced stop recovered six fragments containing 144 decodable frames. The HLG clip preceded a display linker fix. The corrected build selected both HDR dataspaces. A synthetic Android grade produced 48 frames in two seconds with neutral chroma and AAC.

These checks cover one device. Display calibration, other chipsets, long takes and a full interruption matrix remain unverified. See V020.md for limits.

[Detailed results](V020.md)

# TurtleCam 0.1.9

Signed ARM64 update. Use the matching remote_capture.py for laptop capacity reporting.

- Fixed a camera session race when starting immediately after switching from Direct Log to RAW.
- Added critical battery protection, adaptive preview thermal hysteresis, RAW write checkpoints, interrupted video sample checks and lower native frame-rate fallback.
- Added graded inspection for matching Direct Log conversion LUTs, sensor and codec rate filtering and reserve-aware storage estimates.

The corrected APK completed 98 short paired recording cycles on Xiaomi 22081212UG (35 Direct Log, 30 RAW and 33 Video). The app reported zero drops in these cycles. Testing stopped at the user's request. No independent decode or sustained recording qualification on this build. Debug and signed builds, 17 core tests, 4 UI tests, 11 Python tests, Java profile and framing checks, and strict core Clippy passed.

This release covers part of the v0.1.9 roadmap. Cross-device and high-speed qualification, interruption and thermal stress, full RAW recovery, and image-quality comparisons remain open. See [remaining work](https://github.com/Crazy-Turtles/Turtlecam/blob/v0.1.9/REMAINING_WORK.md).

## Earlier results

# TurtleCam 0.1.8

The latest [release-build test report](ROADMAP_RUN.md) covers one SM8475 phone. Acceptance remains open in [MASTER_ROADMAP.md](MASTER_ROADMAP.md).

The signed ARM64 APK installed over 0.1.4 on the SM8475. On the first candidate, ISO 400 and 16,666 µs shutter survived a process restart. Switching to Auto cleared both manual values. On the final build I toggled Output through the paired connection and compared idle and recording screenshots. The grid disappeared and the 4K scene boundaries closely matched. Idle color comes from the ISP. This was a visual check, without a decoded-file comparison. ADB tap injection was unavailable.

The final build recorded 4K24 Direct Log (LogC4 / AWG4) for 112.085 seconds, 160 Mb/s target, about 148 Mb/s measured, 2,690 video samples and zero estimated drops. The two parts joined in 17.30 seconds from journal entry to completion. The joiner checked the payload digests, counts and ending timestamps for video and 5,254 AAC samples. MediaStore reported 2,079,555,276 bytes and is_pending=0. No matched baseline was collected for join speed.

15 Rust core tests, 4 standalone UI tests, 9 Python tests, Java profile checks, 5 framing cases and strict core Clippy passed. The phone had no network. Offline update deferral was logged. GitHub latest-release metadata was checked on the laptop. The on-device update download, install prompt and subsequent OS installation were not exercised. Other phones, all crops and all preference combinations remain untested.

# TurtleCam 0.1.4 live controls

On the Snapdragon SM8475, the signed v0.1.3 baseline saved 307 frames at 1080p24 and 303 at 4K24, with zero estimated drops. The live-controls candidate saved 303 and 302 frames in the matching short runs. Shared P010 input was used throughout. Upload time was 2.89 → 2.79 ms/frame at 1080p and 2.76 → 2.71 ms/frame at 4K. Input, map and copy counters were zero. Single runs do not establish a performance improvement.

The live-controls candidate saved 158 ordinary, 118 RAW and 122 Direct Log frames in the final control checks, with zero estimated drops. RAW and Direct Log CSVs show ISO 400, 10 ms shutter, changed focus distances and changed white-balance gains. Monitor commands were paired laptop commands. The focus trigger reached the sensor session, but autofocus did not acquire on the test scene. The ordinary video zoom target switched to 2× and the clip saved. Zoom smoothness was not independently measured.

The 10-minute 1080p24 Direct Log test saved 14,418 frames with zero estimated drops. The shortened 4K24 run saved 743 frames with zero estimated drops over 30.9 seconds. Both files reached encoder finalization. The live-control and endurance tests preceded the addition of countdown, clip thumbnail, recommended preset and the experimental rotating SVG timer. The SM7635 fallback, all-angle rotation, split-screen, fold/unfold, every-panel screenshots and the MotionCam comparison were not run.

# TurtleCam 0.1.3 rotation check

The signed ARM64 release installed over 0.1.2 on the SM7635. Both paired 1080p24 takes reached Saved. Direct Log held landscape, recorded 374 frames with zero gaps and returned to portrait. Ordinary Video held portrait while Android proposed landscape and then portrait. It saved 406 frames with one estimated miss (83.304 ms maximum gap). Automatic rotation resumed in landscape. The camera process stayed alive. These checks used Android display state and recorder telemetry. No independent file decode or background rotation test was run.

# TurtleCam 0.1.2 qualification

## Signed ARM64 release

Version code 5. The installed base APK on the SM7635 matched the release SHA-256 `828bdcda20b0f335eda07e4130971089a7efe78534b621ba73cb4ef8667ae151`. APK v3 signature verification, zipalign -P 16 and both native libraries' 0x4000 LOAD alignment passed. The update installed over an earlier GitHub build without clearing app data.

Debug and optimized release builds compiled. Host checks passed for 15 core tests, strict core Clippy, two Rust UI tests, nine Python tests and Java ProfileTest. Coverage includes legacy and stereo laptop WAV data, missed and stalled heartbeats, 25p shutter and exposure limits, noise defaults, and thermal and storage warning thresholds.

## Second phone, SM7635

Short takes used paired commands, a rear camera, mic on, and a 100 Mb/s target unless stated. Direct Log used S-Log3 and the P010 copy fallback. Counts are sensor and mux telemetry. Ordinary video estimates missing frames from presentation timestamps. A clean short run cannot establish sustained throughput.

| Release test | Saved | Missed | Largest output gap |
| --- | ---: | ---: | ---: |
| 1080p24 Direct Log, Off | 245 | 0 | 41.652 ms |
| 1080p24 Direct Log, Low | 579 | 0 | 41.653 ms |
| 1080p24 Direct Log, High | 317 | 0 | 41.653 ms |
| 2160p15 Direct Log, Low | 255 | 0 | 66.649 ms |
| 2160p24 ordinary Video | 471 | 9 | 83.304 ms |
| 2160p24 ordinary Video, HEVC 80 Mb/s | 427 | 0 | 41.652 ms |
| 2160p30 ordinary Video, HEVC 80 Mb/s | 537 | 0 | 33.324 ms |
| 2160p24 Direct Log, Low, 80 Mb/s | 197 | 45 | 249.912 ms |
| 1080p25 Direct Log, Low | 370 | 0 | 40.000 ms |

The 100 Mb/s ordinary run used AVC. Both 80 Mb/s ordinary runs changed both codec and bitrate, so these results do not isolate either variable. The laptop matched the encoder's 471 frames and 9 estimated misses. The 25 fps mode converted 444 sensor samples at 30 fps into 370 evenly timed output frames. A warning preceded 4K24 Direct Log. A second press began capture and Step down selected 1080p after stop. That take had 41 queue rejections and 4 sensor gaps. **Use ordinary HEVC at 80 Mb/s for 4K on this device or 1080p for Direct Log.**

The three 1080p24 filter runs had no queue rejections. On Low the audio reader saw 1,001,754 differing stereo frames including pre-roll. Ending microphone clock drift was 15 samples at 48 kHz. This measures the clock relationship only. The 25 fps take locked 16.67 ms under the 60 Hz branch. The 50 Hz 20 ms case passed in ProfileTest. Earlier candidates also ran 1080p30 Low (505 saved, zero gaps) and half sensor 24 fps Low (352 saved, zero gaps). Candidate screenshots showed landscape and portrait UI, including L/R meters during recording. Android thermal status was 0 at spot checks.

## Watchdog

A normal stop after 111 muxed frames requested one preview flash. The laptop returned to idle without ringing. In a separate take the paired laptop observed 95 saved frames before an ADB-induced crash. Android recorded the main process failure at 13:42:29.903. The watchdog logged camera process loss at 13:42:30.179 (+276 ms) and accepted the first torch request at 13:42:30.646 (+743 ms). The watchdog logged 45 successful torch-on calls. Android camera service history showed repeated on/off transitions and the final off state. The app returned to Ready on relaunch. The interruption notification was posted and the laptop reported heartbeat loss with ringing active. HyperOS reported cancelled_by_app_ops for vibration.

On the first phone (SM8475) an earlier optimized development-signed build also survived a main-process crash in its watchdog process. A debug SIGSTOP exercise detected a freeze and triggered the laptop alert, but camera ownership blocked torch access. The watchdog cannot guarantee a flash.

No independent clip decode, optical or acoustic measurements, calibrated noise comparison, physical low storage or severe thermal event, or long-duration qualification of this release. The crash test intentionally interrupted a test clip. It does not demonstrate recovery of unfinished media.


# TurtleCam 0.1.1 qualification (historical)

## Host and packaging

Both ARM64 builds compiled. The Rust core passed 15 tests and strict Clippy. Two standalone Rust UI tests, five Python color, transport and export tests, and the Java ProfileTest passed. The Python matrix checks cover neutral preservation and the red column. ProfileTest includes separate Sony filenames and the new transfer defaults.

The GitHub APK passed apksigner v3 verification and zipalign -P 16. Both libraries have 0x4000 LOAD alignment. The phone used an optimized APK signed with the local development key to preserve the installed app's data. Its non-signature payload matched the GitHub APK byte for byte.

## Phone tests on Android 15, Snapdragon SM8475

**Interrupted join, debug build.** The first VBR trial produced only one part and did not exercise joining. The CBR trial used the debug 16 MiB threshold. ADB force-stopped TurtleCam after the first part was written during an 11-part join. After relaunch, command 6304 invoked the same retry action as General Settings. The service removed pending output 1000062453, then journaled 1000062454. It verified 310 video samples and 485 audio samples, reported Video joined and left the journal empty.

**Color chart, debug build.** All 21 GPU P010 neutral-ramp checks passed for black, 18% and unity, including luma rows and chroma neutrality. The subsequent 2048 × 1536 HLG take finalized 241 of 241 expected frames. These tests check signal values and layout, not physical color calibration.

**Foreground Direct Log, optimized build.** Commands came from the paired laptop. All ten runs had zero counted timestamp gaps, duplicates, rejected submissions and missing metadata events. Sensor, submitted and muxed totals agreed. The last trial had one extra acquired image. Its cause is unresolved.

| Transfer and space | Resolution | Muxed frames |
| --- | --- | ---: |
| S-Log3 / Sony S-Gamut3 | 3840 × 2160 | 301 |
| ARRI LogC3 / AWG3 | 3840 × 2160 | 301 |
| V-Log / V-Gamut | 1920 × 1080 | 95 |
| Log3G10 / REDWideGamutRGB | 1920 × 1080 | 96 |
| F-Log / BT.2020 | 1920 × 1080 | 95 |
| F-Log2 / BT.2020 | 1920 × 1080 | 96 |
| Canon Log 2 / Cinema Gamut | 1920 × 1080 | 95 |
| Canon Log 3 / Cinema Gamut | 1920 × 1080 | 94 |
| Film Gen 5 / Blackmagic Wide Gamut | 1920 × 1080 | 94 |
| Gamma 2.6 / P3 D65 | 1920 × 1080 | 93 |

Thermal status was 0 at the final check. Original camera selections were restored. The counts come from capture telemetry. No independent decoding of the ten release clips, visual grading in Resolve, calibrated target measurements, physical sync checks, long takes, repeated Home transitions or cross-device qualification were performed for this version. The interrupted join used the debug segment threshold and was not repeated at production segment size.

[Previous measurements](UI_RESULTS.md) · [Archived pre-0.1.1 ledger](https://github.com/Crazy-Turtles/Turtlecam/blob/ef06fdeb7f3689c4eef5ac7bbb10e2737911a603/STATUS.md)

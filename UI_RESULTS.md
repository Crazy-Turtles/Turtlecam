# TurtleCam UI qualification

The results below cover development builds on one paired Android phone. Use [UI_GUIDE.md](UI_GUIDE.md) for implementation details. The supplied layout and the local tutorial guided the design. Seven separate reference screenshots were unavailable.

| Item | Built | Tested | Result |
|---|---|---|---|
| ARM64 debug and release | Yes | Both packages built and signatures checked | Development key on both. Only debug installed. |
| Core and settings | Yes | Host | 14 core tests, strict Clippy, two standalone Rust UI tests, Java migration and output assertions, five Python checks passed. |
| Panel layout | Yes | Phone | Main screen and 18 panels in each of six modes. See build/hud/overview-0.jpg through overview-5.jpg. The full review preceded final clipping color and Sony shortcut adjustments. The Color panel was captured again in all six modes after these adjustments. |
| Settings | Yes | Paired controls | 58 alternate settings echoed their new values. Manual ISO 200 and 16667 µs were measured. Constant quality unavailable for the sampled ordinary encoder. |
| Record button | Yes | Phone GPUI input | Ten saves per mode across revisions. The first run saved 10 each of Video, Photo, Burst, Time-lapse and RAW. Direct Log saved once then hit a session race. After the fix 10 consecutive Direct Log takes saved. |
| Exposure hold | Yes | 11-second timed checks | Direct Log 273 CSV rows at ISO 1043, 20 ms. Video 257 results at ISO 1058, 20 ms. Time-lapse 256 results at ISO 1027, 20 ms. RAW initially missed a final row. After the fix all 275 rows showed ISO 1379, 25 ms. |
| Controlled dark-to-bright sweep | Yes | Not run | Scene lighting was uncontrolled. The fallback for cameras lacking manual exposure needs another device. |
| Log clipping with monitoring LUT | Yes | Phone | Orange highlight warning visible with LUT on. The debug decoder counted zero warning-color candidates across 12,976,128 and 13,172,736 chroma samples in two saved S-Log3 takes. This is a sampled check. |
| Sustained Direct Log | Yes | Phone | Two longer checks stopped early on frame gaps after 66 and 67 frames. Both files decoded, including the last frame. |
| Physical touch on every control | Yes | Not run | GPUI button tests dispatch down/up at the rendered record location. Debug panel selection and paired setting writes bypass physical touch. File import, pairing and other system dialogs were outside this sweep. |

## Evidence and limits

- See build/takes.log and build/log-retest.log. Phase 5 means the app returned Saved. The ordinary video frame counter can retain the previous sensor take's count, so ordinary frame counts in these logs are excluded. Short saves do not prove continuous cadence or audio sync.
- See build/exposure.log, build/raw-retest.log, build/check-settings.log, build/marker.log and build/quiet-marker-result.log. The video stayed on the phone. Marker tests sampled decoded P010 chroma. They cannot establish exact visual equivalence or chart accuracy.
- The script in phone-tests/ui_run.py records real files. Its safety checks apply to tests on a foreground device. The scripted sweep in phone-tests/check_settings.py changes selected options and restores them. The sweep checks state changes only. A complete effect-by-effect test requires inspecting the saved output and viewfinder for every combination.
- Still open for production qualification are long stress runs, interruptions, physical touch coverage, controlled exposure and color reference tests, and distribution signing.


## Final on-device follow-up

| Item | Built | Tested | Result |
|---|---|---|---|
| Highlight-only display | Yes | Phone | Removed the old blue shadow paint. Color now opens with the Sony preset first. See build/hud/5-color.jpg. |
| Stop and save at 24 fps | Yes | Phone | Saved and decoded 107 frames. The 83.334 ms maximum gap triggered the selected policy. See build/paced-result.log. |
| Continue and warn at 24 fps | Yes | Phone | 278 frames decoded over 12.33 seconds to last PTS, 116.49 Mb/s payload. A 166.689 ms maximum gap fails continuous cadence. Restored Stop and save. |
| Exposure hold and LUT clipping | Yes | Phone | All 278 CSV rows show ISO 1837 and 16,666,667 ns. Peak clipping 1.6%. Zero overlay-color candidates in 54,657,024 sampled chroma positions. See build/continuous.log and build/continuous-result.log. |
| Earlier 15 fps check | Yes | Phone | 119 decoded before a 266.711 ms gap stopped capture. Restored 24 fps. |

The retained files and measured rates do not establish drop-free operation. After a recording stops, a second stop request must be ignored until preview is ready. The current build enters Saving before closing the camera session and discards obsolete preview callbacks. Further hardware qualification should measure sensor delivery, GPU upload, encoder waiting and writing separately.

## HD and 25 fps follow-up

The original 24 fps half-sensor setting stopped three times at 53 frames with a 125 ms sensor gap. Continue and warn was selected on this device. Both 40 ms sensor timing requests returned 30 fps. The revised 25 fps output converts a fixed 30 fps source. The raw CSV retains physical timestamps.

| Mode at 25 fps | Saved frames | Last presentation time | Maximum decoded gap |
|---|---:|---:|---:|
| Direct Log 1080p | 311 | 12.40 s | 40 ms |
| Direct Log 720p | 312 | 12.44 s | 40 ms |
| Direct Log 1080p | 1512 | 60.44 s | 40 ms |
| Video 1080p | 252 | 10.04 s | Not decoded |
| Video 720p | 251 | 10.00 s | Not decoded |

Direct Log counts are on-device decoder results. Video counts are from SurfaceVideo at stop. The one-minute take measured 17.17 Mb/s VBR and held ISO 1155 and 10 ms throughout. See build/hd2.log, build/hd60.log and build/ordinary-hd.log for test runs. These results cover a single scene and device. They do not qualify the original full-load profile.

## Sliders and UHD recording

The paired GPUI input test dragged ISO from 20% to 63% of the track. Requested and measured ISO both read 687 on the test lens with range 50–3200. Auto was restored. Screenshots cover shutter, focus, ISO and Kelvin. The other tracks have not each been dragged on the phone.

At 3840 × 2160 and 25 fps output, ordinary Video muxed 503 frames to a last timestamp of 20.08 s. The first S-Log3 Direct Log test decoded 274 frames to 20.48 s with a 360 ms maximum gap. Sharing the Bayer neighborhood across four output pixels preserved 16,000 sampled interpolation comparisons. The revised 4K run still missed 235 frames, saving 277. Continue and warn allowed both takes to run until stopped. Use ordinary Video for 4K on this device. The debug test restored 1080p Direct Log. See build/slider-uhd.log and build/uhd2.log.

## Release hardware buffer tests

Release Rust code and a non-debuggable manifest were installed over the debug package using the same development signing key. Tests used authenticated paired commands. All rows below used a 3840 × 2160 Main10 output with a 25 fps timeline sampled from 30 fps. The 40 ms maximum is measured at submission, and the finalized counts are from the muxer. Only the test patches were decoded for these release tests.

| Profile | Frames muxed / submitted | Maximum output gap | Evidence |
|---|---:|---:|---|
| S-Log3 before final probe timing adjustment | 1557 / 1557 | 40 ms | build/gpu-minute.log, 62.22 s sensor span, 1557 report rows, audio drift −20 samples |
| S-Log3 final release | 1546 / 1546 | 40 ms | build/gpu-release-minute.log, 61.79 s sensor span, 1546 report rows, audio drift −19 samples |
| HLG after adjustment | 274 / 274 | 40 ms | build/gpu-final-hdr.log, transfer 7, limited range |
| PQ after adjustment | 274 / 274 | 40 ms | build/gpu-final-hdr.log, transfer 6, limited range |

The Qualcomm encoder rejected RGB10 and standard P010 surface buffers. The tiled TP10 framebuffer was incomplete. VENUS P010 worked directly and returned zero code error at the four sampled test positions. The initial HLG trial used the copy fallback and saved 280 frames. After allowing the consumer to acquire the probe image before EOS, both HDR tests used shared hardware buffers. The recording path logs a one-second preview summary, setup and stop results. Per-frame exposure logging is removed. CSV metadata is preserved.

The tests do not establish native 25 fps capture, color calibration, end-to-end lip sync, sustained thermal performance over multiple long takes or zero internal copies inside a vendor codec.

## Release join and background checks, 28 December 2026

SM8475, Adreno 730, development-signed arm64 release. Android reported the package on the user battery exemption list.

| Check | Evidence |
| --- | --- |
| 4K S-Log3 25 fps, 150 Mb/s VBR target | HEVC finalized 2874/2874, max reported gap 40 ms. Two parts became one 2,025,114,729-byte MP4. Join readback matched SHA-256 payloads, 2874 video samples and 5389 AAC packets. Last PTS 114920000 and 114944000 µs. |
| 1080p Direct Log, Home | Frames advanced from 78 to 283, finalized 284/284. |
| 1080p Direct Log, lock/wake | During Android Dozing, frames advanced from 142 to 558. Finalized 1243/1243 with max reported gap 40 ms. Remote stop. |
| Stop indication | Camera2 pulse submitted after visible stops. Physical LED output unobserved. |

No 30-minute joined take, ordinary video join, notification Stop, forced low-space failure, or Exynos/XRING hardware qualification in this run. Android Dozing does not prove that always-on display pixels were off.

## 0.1.0-rc1 · ARM64 Android 15 · SM8475

The installed optimized APK used the existing development certificate to preserve app data. The GitHub candidate uses a separate RSA signing key. Manifest, resources, DEX and both native libraries compared byte-for-byte equal across the two packages. Android apksigner verified v3, zipalign passed with -P 16 and both native libraries reported 0x4000 LOAD alignment.

Rust core 15 passed, strict Clippy passed, standalone UI 2 passed, Python 5 passed and Java ProfileTest passed. Both Android builds compiled. Hardware runs used paired commands, lens 0, Direct Log S-Log3, LUT selection 6, microphone on, 3840 × 2160 at 30 fps, HEVC Main10 with P010 AHardwareBuffer input. The counts come from capture and mux telemetry, not independent file decoding. The 60 second command includes startup.

| Run | Sensor / image / submitted / muxed | Max mux gap | Audio clock drift |
| --- | --- | --- | --- |
| Foreground, 59.19 s sensor span | 1777 / 1777 / 1777 / 1777 | 33.329 ms | −21 samples |
| Home and return A | 344 / 344 / 344 / 344 | 33.329 ms | −38 samples |
| Home and return B | 344 / 344 / 344 / 344 | 33.329 ms | −45 samples |
| 18 returns in one take, before relay isolation | 2156 / 2156 / 2156 / 2156 | 66.658 ms | Three sensor timestamp gaps |

These initial runs preceded the dedicated relay thread. The three gaps appeared first in Camera2 timestamps with continuous frame numbers, no missing metadata and no rejected offers. The muxer carried the same three gaps. Thermal status was 0 at the end of the run. This does not isolate a particular driver or hardware cause.

### Final candidate with dedicated PreviewRelay

| Run | Sensor / image / submitted / muxed | Max mux gap | Audio clock drift |
| --- | --- | --- | --- |
| 20 Home returns, 79.69 s | 2391 / 2392 / 2391 / 2391 | 66.657 ms | +7 samples |
| Foreground, 61.36 s | 1842 / 1842 / 1842 / 1842 | 33.329 ms | −61 samples |

The foreground run had zero detected gaps. The transition run failed the zero-gap gate with one long interval present at the sensor and one extra acquired image without a corresponding submitted frame. No duplicate PTS, rejected submissions or missing-metadata counter events. The extra image is unresolved. Thermal status was 0 after the foreground run. Audio drift measures clock behavior, not perceptual lip sync. The previous and final transition workloads differ and cannot establish a performance improvement.

Not run on this candidate: independent decoding, clap sync, 100 cycles, three 30-minute trials per profile, other phones, Play Console, full interruption suite, phone DNG round-trip, join recovery fault injection and remote bandwidth measurements.

## 0.1.0-rc2 · SM8475 Android 15

Paired command tests on rear lens 0 with microphone, focus hold, auto white balance lock and 40% Direct Log noise reduction. The phone used an optimized release build signed with its existing local key. All non-signature payload files matched the GitHub APK byte for byte. Debug and release builds passed, along with 15 core tests, strict Clippy, two UI tests, five Python checks and Java ProfileTest.

The first 4096 × 3072 trial rejected one GPU submission out of 407 sensor frames. The final build allows four queued full-resolution images within the existing six-image reader limit. The following are the final foreground results at 30 fps. Sensor, acquired, submitted and muxed counts matched in each take.

| Output | Transfer and primaries | Frames | Gaps / duplicates |
| --- | --- | --- | --- |
| 4096 × 3072 | LogC4 / AWG4 | 1843 | 0 / 0 |
| 3840 × 2160 | LogC4 / AWG4 | 486 | 0 / 0 |
| 1920 × 1080 | sRGB / P3 D65 | 211 | 0 / 0 |
| 1920 × 1080 | Gamma 2.2 / Adobe RGB | 198 | 0 / 0 |
| 1920 × 1080 | Gamma 2.4 / BT.709 | 210 | 0 / 0 |

Full sensor request logged focus 10.0 diopters, AWB lock true, noise 40, gamut 6, curve 9. Audio clock drift was −14 samples for this take. Thermal status was 0 after the suite. Original controls were restored. Tests used capture telemetry. Independent decoding, calibrated color and noise measurements, changing-subject lock checks, repeated Home transitions, extended stress tests and other devices were not covered by this run.

# TurtleCam 0.1.8 release checks

The long recordings below used the development release build based on 0fcea15, still reporting 0.1.7 code 10. The final signed 0.1.8 code 11 adds continuous focus recovery and launch notification prompts. See [the roadmap](MASTER_ROADMAP.md) for remaining acceptance tests.

## Final APK

Debug and signed ARM64 release builds passed. Core 17 tests, UI 4, Python 11, Java profile and framing checks, and strict core Clippy passed. Installed the signed update on SM8475. Using the paired controller, preview tap returned from AF mode 1 to 3 after acquisition. Direct Log repeated the transition at 18:18:02.678 and 18:18:04.602. Encoder saved 130/130 with maximum sensor gap 41.661 ms. Second Direct Log take held focus (state 3) then released to state 0 and AF mode 3, saving 132/132. Restored lock on record to its original off state. No controlled near/far hand target. Notifications already granted. Home and relaunch returned to Capture. Denial and settings fallback paths untested.

## How to use the new controls

- In ordinary Video, pick 1080p and open FPS. High-speed pairs depend on the lens and encoder. On the tested phone, choose automatic ISO and shutter, turn off exposure, focus and white balance locks, and leave background recording off. The first start attempt with saved manual exposure correctly refused to record. High speed uses a separate constrained Camera2 session. Do not assume the normal manual controls apply.
- Slow motion playback defaults to real time. Choosing a lower playback FPS stretches the video timestamps and disables audio. Return to real time to record audio again.
- The ISO and shutter Auto buttons release their own axis independently. With a single fixed axis, metering samples the ISP display and adjusts the other axis. Lock on record freezes that adjustment. This path requires a live preview for continued adjustments.
- Focus offers AF timeouts and eased pull durations. Image processing offers neutral, channel and spatial highlight handling. Do not use the quarter-size SDR Output feed to judge 10-bit precision.

## First local build

One connected SM8475 phone running Android 15, rear camera index 0. The installed ARM64 APK passed Android v3 signature verification. Its SHA-256 is `FCB4B6592810FD22E6ECC2F120C52F3ACF5738BD666219540717487357312E65`. Tests used paired commands. They did not simulate physical taps. Test recordings remain on the phone.

| Recording | Saved frames | Duration | Largest adjacent gap | Audio |
|---|---:|---:|---:|---|
| 1080p24 HEVC | 232 | 9.665 s | 41.767 ms | AAC 9.685 s |
| 4096 × 3072 RAW10 | 219 | 9.082 s sensor span | 41.661 ms sensor | WAV present |
| 4K24 HEVC Main10 LogC4 AWG4 | 208 | 8.665 s | 41.767 ms | AAC 8.683 s |
| 1080p120 HEVC | 588 | 4.896 s | 8.434 ms | AAC 4.907 s |
| 1080p240 HEVC conformed to 30 | 1164 | 38.742 s playback | 33.334 ms playback | Silent |
| 1080p24 Direct Log, spatial recovery, low NR, clipping and Output | 266 | 11.081 s | 41.767 ms | AAC 11.093 s |
| 4K24 HEVC Main10 LogC4 AWG4, first minute | 1454 | 60.574 s | 41.767 ms | AAC 60.587 s |
| 4K24 HEVC Main10 LogC4 AWG4, second minute | 1462 | 60.907 s | 41.767 ms | AAC 60.928 s |

FFprobe decoded all 2,192 frames across the first four MP4s. FFmpeg frame hashes showed zero identical adjacent frames. The scene did not include a known moving clock. Matching timestamps and hashes cannot exclude every sensor repeat. The 240 fps sensor capture spanned 4.839 s. The RAW writer reported 219 completed, peak 1 of 4 and no failure. The RAW file occupies 3,444,577,416 bytes. All 219 RAW frame CRCs and timestamps matched the shot report in an independent USB stream check. The final three MP4s decoded at their full frame counts as well, for 5,374 decoded frames in seven files. Pixel hashes were only measured on the initial four. Both one-minute recordings used background off. The battery sensor read 31.3 °C before and 32.6 °C near the end, Android thermal status 0. This does not establish a sustained thermal limit.

The following are excerpts from the phone log.

```text
Disk writer peak=1 capacity=4 completed=219 failed=false
HEVC finalized frames=208 expected=208 queuePeak=1
Ordinary frames=588 durationUs=4888121 maxGapUs=8333 estimatedDrops=0
Ordinary frames=1164 durationUs=4838709 maxGapUs=4166 estimatedDrops=0
HEVC finalized frames=266 expected=266 queuePeak=1
HEVC finalized frames=1462 expected=1462 queuePeak=1
HEVC finalized frames=50 expected=50 queuePeak=1
```

The last line is a separate Home interruption with background off. The file appeared in Downloads, and reopening returned to Ready with the previous exposure values. That file was not decoded.

The 4K file decoded to 10-bit 4:2:0. FFprobe reported BT.709 transfer even though the name specified LogC4. Do not infer the intended grading transform from that tag. No color accuracy claim is made. The phone reported GPU upload 2.573 ms/frame for the short 4K run and 2.742 for the 1080p spatial run. The scenes and settings differ. No speedup comparison is implied.

### Controls and preview

The first remote check failed when the inactive interval returned zero outside the time-lapse options. The checker now skips inactive values and restores coupled settings. Its rerun changed and restored 67 menu values, switched cameras and restored the original camera. It measured ISO 200 and 16,667 µs. The initial manual ISO 917, 10,000 µs and 4800 K were restored. Zoom, motion and destination were rejected in Direct Log. Time-lapse, background, preflight, library and playback were skipped by that script. Playback was exercised separately. Remote readback does not establish a visible effect.

Monitor → Output → Monitor → Output produced source codes 0, 1, 0, 1. After the 266-frame recording, Output reported fresh processed frames again. In a separate 50-switch loop all 25 transitions to Output reached fresh RAW status in 1.078–1.469 s, mean 1.246 s, including command and polling overhead. No screen capture or frame-by-frame visual comparison was made.

Releasing ISO alone produced ISO 1748 at a fixed 10,000 µs. Releasing shutter alone produced 33,333 µs at fixed ISO 400. Releasing both produced ISO 1600 at 17,004 µs. These are preview readbacks under one scene, not a response curve.

### Host checks

- 16 core tests, strict all-target core Clippy, 4 standalone UI tests, Java ProfileTest and 5 FramingTest cases passed.
- Python discovery passed 11 tests including transfer resume, catalogue and DNG checks. Debug and signed release builds succeeded with warnings about unused Rust code and deprecated Android APIs.
- A synthetic 2 s video produced a fragmented H.264 export and PNG. The requested 1 s range yielded 1.083 s container duration. The exported picture track decoded to exactly 24 frames at 24 fps. Container duration remains open. A synthetic 0.2 rad/s gyro sequence with 10 ms skew produced +0.001 and −0.001 rad corrections around the first frame midpoint.

### Not qualified

No cross-device, physical chart, real clap, crash, full-storage, thermal shutdown, locked-screen, emergency interruption, touch-panel, matched competitor or 30-minute qualification was performed. The implementation remains experimental. Empty checkboxes in the roadmap mean the full acceptance criteria have not been met.

## Offline tools

Use Python 3.11+, FFmpeg and FFprobe on PATH, and stable Rust for Bayer or gyro processing. Examples use a new destination on a filesystem supporting hard links. Existing outputs are refused.

```text
python studio.py list Takes
python studio.py copy Takes/shot.traw Archive/shot.traw
python studio.py dng Takes/shot.traw DngSequence
python studio.py motion Takes/shot.csv offsets.txt --seconds 0.4 --still calibration_motion.csv
python studio.py render recipe.json
```

Copy each companion file separately. The motion command reads shot_motion.csv. It writes three XYZ angular offsets in radians per frame for the first, middle and final rows. It does not warp the picture. Use only when sensor timestamps share the gyro timebase. Calibration is optional.

A recipe can contain one job or an array processed in order. Paths are relative to the working directory. Use PNG for a still at the start time. The desktop renderer does not implement calibrated color management or on-device editing.

```json
{"version":1,"source":"clip.mp4","output":"review.mp4","start":1.5,"end":5.5,"codec":"avc","height":1080,"mode":"fit","gain_db":-3,"fragmented":true}
```


## Second local build

This working tree is still under development. New ARM64 release SHA-256 is `B6A279996D14D18ED5021FB72266CA6D3C35F9DE7EC2962B8D6BA86DBC851D6C`. Debug and release APKs built. The release passed v3 verification and installed on the paired SM8475. Host results were 17 core tests, strict core Clippy, 4 UI tests, ProfileTest, 5 framing cases and 11 Python tests. ProfileTest initially lacked the new ACEScc default. Clippy requested constant-size byte chunks. Both passed on rerun.

The following are new files. Earlier measurements above belong to an older APK. Tests used paired commands with microphone on and background off. Test files stayed on the phone. Temporary laptop copies were removed after FFprobe decoding.

| Configuration | Decoded frames | Timestamp span | Worst gap | Estimated missing |
|---|---:|---:|---:|---:|
| 4K24 LogC4, EGL Output, auto input | 260 | 10.790 s | 41.767 ms | 0 |
| 1080p24 LogC4, zoom, gyro, skew, temporal 15%, 4096 lookup, FP16 Output | 310 | 12.873 s | 41.767 ms | 0 |
| 1080p24 LogC4 portable P010 | 242 | 10.040 s | 41.767 ms | 0 |
| 1080p24 LogC4 required shared P010 | 242 | 10.040 s | 41.767 ms | 0 |
| 1080p24 clipped ACEScc AP1, 16384 lookup | 259 | 10.748 s | 41.767 ms | 0 |
| 4K24 LogC4, gyro, skew, temporal 15%, 16384 lookup, FP16 Output, take A | 1457 | 60.657 s | 41.767 ms | 0 |
| Same settings, take B | 1463 | 60.907 s | 41.767 ms | 0 |

The two longer takes used the shared input with background off. Both reported a peak queue of one, thermal status 0 and approximately 11 Mb/s on this scene. Battery temperature was 29.0 °C during take A and 30.6 °C after B. This does not demonstrate the requested 100 Mb/s or establish thermal endurance. Final settings readback confirmed Monitor, 1×, 4K24 LogC4 AWG4, microphone enabled, automatic input path, new processing options off.

All seven files decoded to 10-bit 4:2:0. FFprobe reported BT.709 transfer for log files. Select the intended grading transform using the filename. No color accuracy or audio sync result is inferred. In the zoom run, snapshots reported 1×, 2×, 1× and FP16 throughout. The middle frame at six seconds differed from the two-second frame by 40.10 average gray levels at 96 × 54, versus 34.25 after simulating a 2× crop. This comparison is inconclusive for precise alignment. A static chart, axes check and measured stabilization comparison are still required.

Representative phone logs from the comparison runs follow. Times are milliseconds per frame. Each path was run once. These are stage timings, not a throughput claim.

```text
Preview EGL image 960x540
Workers RawGPU + RawMux input=P010 copy size=1920x1080
GPU ms/frame upload=2.7841380289256197 input=0.7981613966942149 map=0.03342438842975207 copy=1.831002041322314
Workers RawGPU + RawMux input=AHardwareBuffer P010 size=1920x1080
GPU ms/frame upload=2.793559512396694 input=0.0 map=0.0 copy=0.0
```

The host lookup test samples every interval midpoint against the same forward functions. It does not establish agreement with camera vendors. The [ACEScc reference](https://docs.acescentral.com/encodings/acescc/) describes floating-point grading values. TurtleCam clips negative and over-range values for 10-bit MP4. This is a lossy approximation.

### New workflows and limits

- Choose Direct Log and Lens for gyro EIS, crop margin, smoothness, pan behavior, horizon and rolling shutter correction. Use Output to inspect the actual processed feed. ISP Monitor only approximates the crop. The stabilization path uses small-angle corrections. Gyro bias, front-camera axes, horizon direction and behavior under intentional movement are unqualified.
- Color offers table size, processing EI, middle grey and temporal filtering. Exposure scale is multiplied by EI/800 and grey/18. These choices affect scene processing, not sensor gain.
- Preview offers optional FP16 intermediates. The display remains SDR. Encoder input can use automatic fallback, forced portable or required shared mode.
- A RAW clip with matching CSV can open Develop frame from its CinemaDNG dialog. This uses one RGB pixel per Bayer cell, gains and the per-frame matrix. It is not a full-resolution or lens-shading-corrected render. PNG export, LUT library, matrix editor and shaper-plus-cube import have not been exercised on hardware.
- `python studio.py view path/to/config.ocio AgX view.cube` or substitute `"ACES 2.0"`. Requires PyOpenColorIO and a local configuration providing Linear Rec.709, the sRGB display and the selected view, such as the [Blender configuration](https://github.com/blender/blender/blob/main/release/datafiles/colormanagement/config.ocio). Use with linear BT.709 input only. The resulting display transform is for SDR review. This optional integration is untested.
- No claims for the new APK about other phones, controlled scene quality, long endurance, interruptions, storage exhaustion or previous test results beyond the rows recorded here.

## Endurance build

Signed ARM64 SHA-256 `0225EADE8CEEBC29652D1CF8D42C2C89E2C8031E55F2E7CB788CE3C742980674`. The RAW step-down change now applies at publication. Host checks passed for 17 core tests, strict Clippy, 4 UI tests, Java profile policy and framing, and 11 Python tests. Both APK variants built. The release APK was installed on the SM8475.

Direct Log 3840 × 2160 at 24 fps, LogC4 / AWG4, 100 Mb/s requested, mic on, ISO 917, 10 ms shutter, foreground Monitor, standard processing. Each run targets at least 1,800 seconds of sensor time. The controller samples every 15 seconds and stops its own test at 41.5 °C battery temperature, severe OS thermal status or less than 12 GiB free. These are test guardrails, not device specifications. The test phone is connected over USB.

The first take joined three segments during the second recording. The joined file contains 43,236 HEVC frames and 84,434 AAC packets. Track durations were 1801.239 s and 1801.259 s. Matching durations do not establish clap synchronization.

| Attempt | Sensor span | Submitted and finalized | Peak battery °C | Peak thermal status | Result |
|---|---:|---:|---:|---:|---|
| A | 1801.209 s | 43,236 | 39.5 | 0 | Completed |
| B | 1800.542 s | 43,220 | 40.9 | 0 | Completed |
| C | 121.025 s | 2,906 | 41.7 | 0 | Controller stopped and saved |
| C retry | 1800.875 s | 43,228 | 41.0 | 0 | Completed after cooldown |

The three complete takes totaled 129,684 frames. Each reported zero dropped frames, peak encoder queue one and maximum sensor gap 41.661 ms. The controller stopped C because of its own battery-temperature guardrail. Android did not report thermal throttling. The phone cooled from 42.1 °C after stopping to 36.7 °C before retry. These results support three separate half-hour takes with a cooling break, not continuous 90-minute operation.

Independent decode of A and B returned all 43,236 and 43,220 frames. Worst decoded intervals were 56.723 and 53.400 ms, both longer than the maximum sensor interval. The cadence checker estimated no missing frames. Investigate timestamp jitter at segment joins before claiming uniform cadence. B joined into 6,689,908,596 bytes. Video and AAC durations were 1800.578 and 1800.597 seconds. Neither run demonstrated sustained 100 Mb/s.

C retry decoded 43,228/43,228 at 3840×2160, 10-bit HEVC, median 41.656 ms and worst 52.322 ms, estimated missing 0. Video duration 1800.908 s, AAC 1800.917 s. Similar track lengths do not measure lip sync. The container reports BT.709 transfer for the LogC4 recording, so select the intended log profile manually in grading software.

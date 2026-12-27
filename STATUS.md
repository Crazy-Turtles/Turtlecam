# TurtleCam qualification ledger

[Release GPU and hardware-buffer measurements](UI_RESULTS.md#release-hardware-buffer-tests) supersede earlier debug 4K throughput numbers on this device.

See the [current controls](UI_GUIDE.md) and [UI qualification](UI_RESULTS.md). Earlier measurements describe the builds tested at the time.

Read [the current results](PART_C.md) first. The numbered runs below cover older builds.

The evidence below covers earlier revisions. Current changes require fresh qualification against FIELD_TEST.md. The earlier synchronous-writer description predates RawWriter and ShotReport.

**Experimental debug build. No supported production profiles yet.** The detailed [plan](PLAN.md) precedes implementation. See [README](README.md) for reproduction.

## Evidence

### Laptop capture, focus and DNG export

- USB laptop RAW10 at 1024 × 768 and 24 fps produced 1,466 verified frames in 61.033 s with a maximum interval of 41.661 ms. The laptop received matching WAV audio, 1,466 shot rows and 19,580 motion samples.
- Full-sensor laptop RAW10 at a deliberately sampled 2 fps produced 29 verified 4096 × 3072 frames with matching WAV and CSV. The USB link measured about 36.6 MB/s. Full-sensor cinema-rate RAW over that link exceeds its measured bandwidth.
- The offscreen foreground-service take delivered 2,861 verified frames over 119.150 s, including over a minute with the Activity behind the home screen. The phone display remained awake in that test. The notification and screen-lock path still need a locked-display test.
- A controlled connection failure retained exactly eight verified frames. Per-frame acknowledgments made the phone and laptop counts agree. A subsequent normal run delivered 505 verified frames at approximately 24 fps.
- The laptop changed and restored 39 settings, switched both public cameras, applied ISO 200 and 16,667 µs shutter, uploaded an identity LUT and fetched a preview image. Camera2 acquired focus at the remote point and reported lock and unlock. Physical touchscreen gesture validation remains separate.
- The desktop exporter matched each Bayer frame with its sensor timestamp in the shot report. An independent LibRaw decode of three exported DNG files recovered identical Bayer values and developed all three to 16-bit RGB.
- The latest phone GPU check covered every visible P010 luma and chroma sample for S-Log3, HLG, PQ, Rec.709 and linear.
- The Xiaomi then recorded and decoded 193 frames each in PQ, Rec.709 and linear HEVC at 2048 × 1536 and 24 fps. Each saved track retained its expected transfer tag. The measured audio end difference was 2.111 ms in each short take.
- The ordinary video rollover test used a 16 MiB debug segment limit. The Xiaomi published six nonempty numbered MP4 segments in an approximately 10-second take and returned to the ready state. The normal 2 GiB limit and cross-segment playback continuity still need longer tests.

### Compression and review fixes

The entire 52.3 GB test file was decoded and checked on the phone after recording. All 4,322 compressed frames passed CRC and timestamp checks. The final installed debug APK SHA-256 is `4493B40721452ECB46745C604C9E17177DCFBFF36A5CDBD65465AC4E16CE7974`. Its startup passed on the Xiaomi. Thirteen Rust tests and strict turtle-core Clippy passed. The test cache was cleared after verification.

The full-resolution parallel TRB1 trial on the Xiaomi requested 24 fps and saved 4,322 frames during 180.016713 s. Maximum sensor interval was 41.660938 ms, writer queue peak 3, WAV clock offset change −22 samples. The file measured 52,335,992,280 bytes compared with approximately 68 GB for packed TR10 (23% reduction). This scene completed the three-minute test with no observed frame gap. Earlier serial LZ4 and bit-packing experiments stalled or filled queues. A 15 fps packed fallback retained 2,255 verified frames over 150.246 s, stopping early due to disk queue saturation.

The review identified invalid luma indexing in the P010 shader. The corrected compute shader uses stride/2 uint words per row. Full-frame synthetic luma and chroma checks passed on the phone for S-Log3 and HLG. Subsequent short phone tests decoded 194 frames per mode with 41.661 ms maximum gap. Earlier HEVC timing results remain valid for cadence but do not validate picture content. Previous affected clips should be reshot.

Preservation paths now retain nonempty interrupted files, report encoder frame-count mismatches after muxer finalization, and scan app-owned pending TurtleCam entries on launch. Pending recovery publishes retained bytes but cannot reconstruct a missing MP4 moov atom. Per-frame CSV includes additional sensor calibration and orientation fields. The release script accepts an explicit signing key and produces a non-debuggable package when invoked with Release. A signed production package has not been tested.

After exact sensor-timestamp matching and input image stride validation were added, HLG and S-Log3 each decoded 193 frames at approximately 24 fps with maximum gap 41.661 ms and audio end difference 2.111 ms. These are short tests. The latest installed build adds bitrate preflight validation and a live estimated dropped-frame counter.

Remaining critical work includes physical chart calibration, P010 plane validation across devices, lens shading and highlight reconstruction, long MP4 segment qualification and fault injection for MediaStore recovery. Ordinary video uses MediaRecorder with segment rollover. The RAW foreground service has passed background capture tests, with actual display lock still to verify. See FEATURES.md and PLAN.md for broader parity and release gates.


### Audio and sustained capture revision

Installed ARM64 debug APK SHA-256 `58223AD3CB39928D0D6A73CE22BC65B0627B34DC7B9214F98F000D7A87FDE07C`. Eleven Rust tests and formatting checks passed. Test cache cleared after verification. The last two measurements below used this exact APK.

[Feature audit](FEATURES.md) · [Test instructions](FIELD_TEST.md)

Physical Xiaomi 22081212UG, Android 15, rear camera 0, sensor timestamp source REALTIME. All timed runs requested 24 fps and used private cache. These are measurements across development revisions. The tests omit the public MediaStore publication and CSV path, and they allow frame gaps so the run can measure them.

| Experiment | Observation | Decision |
| --- | --- | --- |
| Preview matrix | Sensor and display both 90°. The original texture matrix swapped X and Y. The corrected UV axes are (1,0) and (0,-1) in a 2169 × 1220 viewport | Confirm physical tilt and saved orientation by hand |
| Synthetic AAC impulse, 48 kHz mono | Android AAC-LC on this device delayed the impulse by 2048 samples. Omitting two priming packets moved the decoded peak back to its input index | Compensation is restricted to c2.android.aac.encoder |
| Neutral input through the GPU | Linear 0, 0.18 and 1 produced S-Log3 codes 95, 420, 610 and HLG limited codes 64, 653, 940 | Signal math passed. No physical colour chart available |
| HLG + AAC at 80 Mb/s target | 4323 frames over 180.058 s, maximum gap 41.661 ms. All decoded. Audio began at zero, decoded to 8,645,632 mono samples and ended 17.311 ms after the video. Clock offset changed by −19 samples | File timing passed within an AAC packet. Physical clap test outstanding |
| Full packed RAW10 + WAV, synchronous | 2826 verified frames in 119.817 s. Maximum gap 333.287 ms. Audio clock drift 23 samples | Failed cadence |
| Full packed RAW10 + WAV, bounded writer | 2260 verified frames, maximum gap 41.661 ms. Writer reached 12 queued buffers and stopped at 94.112 s | Failed duration. Kept bounded writer to protect completed frames |
| Periodic storage flushing | Queue filled at 31.37 s with an 83.32 ms gap | Removed this variant |
| Half packed RAW10 + WAV | 361 verified frames at 2048 × 1536 over 14.998 s. Maximum gap 41.661 ms. Peak queue depth 1 | Short functional test passed |
| Half packed RAW10 + WAV, extended | 2881 verified frames over 120.025 s. Peak queue depth 3 of 12. WAV clock drift −44 samples. Maximum interval 83.322 ms | Duration and file integrity passed. Cadence failed. The default stop policy would end the take at this interval |
| S-Log3 + AAC, 120 Mb/s request | 194 decoded Main 10 frames at 2048 × 1536. Maximum gap 41.661 ms. Audio started at zero and ended 3.133 ms after video. File size 34,933,037 bytes over 8.0822 seconds | VBR target accepted. Average file rate including audio and container was 34.58 Mb/s. Sustained >100 Mb/s was not demonstrated |

Full-resolution packed RAW10 at 24 fps is **not qualified** for sustained capture. The original silent one-minute result below did not predict sustained performance with audio. The tests deliberately avoided copying private test footage off the device.

### Sustained RAW and 10-bit pilot

Physical Xiaomi 22081212UG, Android 15, rear camera 0, Adreno 730. All runs used the active preview stream plus RAW, a 24 fps request, app-private cache and no audio. The tests verified media on-device and the temporary clips were removed. The earlier pilot APK SHA-256 was `BD64860EB1C8AB150A5D84B0044A39678BE48CD3E1ACC609E17A5ACF823AA186`.

| Path | Resolution | Sensor span | Frames | Largest interval | Check |
| --- | --- | ---: | ---: | ---: | --- |
| Packed RAW10 | 4096 × 3072 | 60.031 s | 1442 | 44.994 ms | All frame CRCs, timestamps and dimensions passed |
| RAW to HLG | 2048 × 1536 | 60.036 s | 1442 | 44.994 ms | All frames decoded to P010, limited BT.2020 HLG |
| RAW to S-Log3 | 2048 × 1536 | 60.033 s | 1442 | 44.994 ms | All frames decoded to P010, full BT.2020 generic SDR tag |

The RAW10 run used an earlier build of the same writer. Its 22,680,733,488-byte file was read in full. Both silent HEVC runs used the earlier pilot build with an 80 Mb/s target. The encoded profiles were Main 10. The colour transform uses the latest camera metadata and has not been validated against a calibrated chart. See [field notes](FIELD_TEST.md) for limitations and workflow.

RAW-only sessions failed after 58 frames with device error 4 on both sensor containers. Adding the live preview fixed this on the tested packed path. Native 16-bit container sustained capture remains unqualified. The RGB10 surface path was rejected by the encoder. The replacement uses an ES 3.1 compute shader and P010 byte buffers. Codec negotiation still needs cross-device coverage.

The timed tests bypassed MediaStore publication, touch controls and the new shot report writer. They did not exercise microphone sync, prolonged thermal saturation, lens changes, interruption recovery or near-full storage. The production gate remains open. Ten Rust tests passed. A synthetic TR10 sample was also exported and checked byte for byte.


### Camera UI and settings revision

The ARM64 debug build is installed on 22081212UG. The Adreno 730 initialized and the app reached camera ready. Camera2 reported 341 preview frames at 1920×1080 during the initial UI smoke test. The final time-lapse patch was installed and camera startup checked again. No physical video or RAW was recorded during this revision. Earlier physical capture results below belong to a previous build.

Android 15 emulator checks covered grouped settings scrolling, false color, thirds grid, recording lock and unlock, RGB parade, persistence and silent time-lapse. The corrected 1 s interval produced nine frames in approximately nine seconds, 0.3 s of playback at 30 fps. An earlier normal video test had a 132 ms gap in increasing packet DTS and FFmpeg null-output timestamp warnings. Investigate before claiming sustained recording. Nine host tests and host Clippy passed. Both debug APK signatures verified.

### Feature coverage

Reference workflows from [Blackmagic Camera](https://www.blackmagicdesign.com/products/blackmagiccamera/techspecs/W-APP-01), [RawCine](https://play.google.com/store/apps/details?id=com.rawcine) and [MotionCam Pro](https://play.google.com/store/apps/details?id=com.motioncam.pro). Implementation does not imply device qualification.

| Area | Implemented | Still open |
|---|---|---|
| Exposure and lens | ISO, speed or angle display, EV, white balance presets, zoom, focus distance, torch, stabilization requests | Kelvin and tint, priority modes, lens switching, focus pulls, gyro stabilization |
| Video | AVC, optional HEVC, resolution, rate and bitrate selection, silent time-lapse, orientation, lock, storage estimate and reserve | Device verification of 4K and HEVC combinations, high speed, AV1, 10-bit HDR and Log, external storage, pre-roll |
| Monitor | False color, monochrome, peaking, zebras, guides, grid, magnification, desqueeze, sampled histogram, waveform, RGB parade and vectorscope | Scope calibration, LUT import, live RAW processing, horizon, external output and wireless monitoring |
| Audio | Mic toggle, AAC bitrate, 48 kHz request and relative peak meter | Source selection, gain, headphones, calibrated levels and long sync tests |
| RAW | Single frame or capped burst, DNG attempt, CRC reader and prefix recovery | Continuous lossless video, sensor metadata, CinemaDNG sequence export, real-time RAW-to-Log, custom ISP, desktop grading |
| Workflow | Persistent settings, MediaStore, probe and timers | Playback library, named presets, shot reports, timecode, proxies, multicamera, remote control and cloud sync |

Keep debug builds away from critical footage. The app has no release signing or complete production qualification. Frame rate and bitrate fields are requests. Camera/encoder combinations may fail on configuration. See PLAN.md for release gates.

### Physical phone 22081212UG, Android 15, Adreno 730

Two short rear-camera trials completed with the ARM64 debug APK. Camera2 reported ISO 50–3200, RAW10 and RAW_SENSOR at 4096×3072. Capture results confirmed ISO 200 and 16,667 µs. GPU initialized and clean, zebra and peaking commands cycled during both takes. No visual inspection or independent GPU latency measurement. The device disallowed ADB touch injection, so the debug-only test used a one-shot app-private hardware-check file and the same camera commands as GPUI.

| Metric | First trial | Second trial |
|---|---:|---:|
| 1080p AVC samples | 442 | 441 |
| Video duration | 14.731 s | 14.690 s |
| AAC 48 kHz duration | 14.667 s | 14.677 s |
| Maximum video presentation gap | unmeasured | 33.334 ms |
| 10 RAW frames, first to last | 299.958 ms | 300.478 ms |
| Largest RAW interval | 33.329 ms | 33.849 ms |
| TR01 bytes | 251658480 | 251658480 |
| DNG published | yes | yes |

The second take had a 100 ms gap in extractor order but regular presentation spacing. The first take's display spacing was not checked. MediaExtractor inspected tracks on device. No footage transferred, decoded or independently CRC checked. DNG readability, sync, user touch, thermal endurance and sustained RAW remain open. Local diagnostics in build/phone-probe.json, build/phone-check.log and build/phone-check2.log. Earlier emulator results below are historical.

### GPU preview update

Reviewed [PhotonCamera LutRenderer](https://github.com/bjzhou/PhotonCamera/blob/3e1b17c8e8c2991732a9a321f10211fe214f4fd3/app/src/main/java/com/hinnka/mycamera/lut/LutRenderer.kt) for its external texture architecture. TurtleCam uses independent Java and GLSL code without imported assets. A future LUT pass could follow the same approach.

The new OpenGL ES preview replaces direct camera display. On the host GPU emulator, observed upright clean preview and green peaking during recording. FFmpeg decoded the 18.94 s H.264/AAC take. Home and resume returned to camera ready. An activity recreation during display configuration change triggered GPUI's main thread assertion. Added smallestScreenSize, keyboard and navigation handling following the upstream manifest. Other activity recreation paths, zebra calibration, real phone latency, battery and sustained performance remain unverified.

### Earlier baseline

- Final x86_64 build returned to camera ready after all 20 Home and resume cycles in the same process, with no error phase or fatal exception in the filtered log. Record and stop then produced a decodable 111-frame 30 fps clip with 3.700 s video and 3.691 s audio. The disposable emulator was closed.

- Windows host, stable Rust, NDK 28, platform 35. GPUI Mobile a6d4262a4d2b5cb75faf609b9e325e4df08f78c4 with GPUI 0.3.0. Debug APK v3 signatures verified for ARM64 and x86_64. Nine Rust tests pass and host Clippy passes with warnings denied.
- Android 15 x86_64 disposable emulator, virtual rear camera, ADB-granted permissions. Software Vulkan crashed inside the emulator during shader compilation. The host Radeon GPU backend rendered GPUI successfully. The SurfaceView is above a separate GPUI control strip. Transparent full-screen overlays remain untested.
- The probe reports RAW and read sensor settings, no manual sensor support. ISO and shutter controls stayed hidden as designed. Physical validation of requested versus applied settings remains open.
- MP4 record, stop and MediaStore publication verified with virtual audio. FFmpeg decoded 1280×960 H.264 and AAC. First build defaulted to 8 kHz AAC. After requesting 48 kHz, one clip had a 44 ms end-time difference. The post-RAW clip had 376 frames over 12.552 s, a 4 ms video start offset, 12.523 s AAC and -180° display matrix. Stream lengths alone cannot establish A/V synchronization. Virtual preview appeared inverted. File rotation affects metadata only.
- RAW_SENSOR returned 90 frames at 1280×960 with 62.5 ms spacing (16 fps) despite a reported minimum duration of 33.33 ms. The Windows reader verified all 90 timestamps and CRCs in a 221,186,160-byte file. A copy truncated six bytes into frame two returned a failure and yielded one independently verified recoverable frame.
- DNG export failed on the emulator because Android's DngCreator required missing BaselineExposure metadata. RAW remained accessible. No successful DNG export has been observed.

## Release blockers

1. Verify permission UX, preview orientation, sensor calibration, full manual ranges, storage limits and physical A/V timing before advertising any profile. Test driver fallback explicitly.
2. Current media adapter uses Java Camera2 and MediaRecorder. Rust owns UI commands, state gating, qualification logic and RAW serialization. Continuous RAW uses a bounded writer queue and separate metadata report.
3. No sustained or release gates passed. Complete remaining experiments and delivery phases in PLAN.md including recovery after process death, continuous RAW, custom GPU processing, monitoring, professional audio, color validation and distribution checks.
4. Debug packages only. Do not distribute or use for irreplaceable footage. No external publication, cloud upload or production signing performed.

# TurtleCam engineering plan from four Android camera projects

This is a source review and proposed work. The baseline is the local working tree, including live preview during background recording and the LiveMic meter. The reference apps were not built or benchmarked. All reference links below pin the source reviewed. Keep GPUI, Camera2, MediaCodec and the Rust core. Use the reference designs as experiments and implement independently.

## Decisions and evidence

| Reference code | What to take from it | TurtleCam today |
|---|---|---|
| [FadCam · GLRecordingPipeline.java](https://github.com/anonfaded/FadCam/blob/81975d2b1c1d7e375b65de39f7e6b78a6aadcbc6/app/src/main/java/com/fadcam/opengl/GLRecordingPipeline.java#L3772-L3812) and [FadCam · RecordingService.java](https://github.com/anonfaded/FadCam/blob/81975d2b1c1d7e375b65de39f7e6b78a6aadcbc6/app/src/main/java/com/fadcam/services/RecordingService.java) | A renderer queue handles preview attachment separately from recording. Identical surfaces are ignored and recording drives rendering from new frames. | Capture.previewFrame already forwards a bounded stream and GpuPreview skips redundant work. A return from Home can still coincide with missed sensor frames. CaptureService holds an activity reference and the activity owns camera shutdown. |
| [TenBitRec · CompatibilityScanner.kt](https://github.com/pilerks1/TenBitRec/blob/2b5b8e112e4f79ec4f6d1ee099843315f2383158/app/src/main/java/com/pilerks1/tenbitrec/data/compatibility/CompatibilityScanner.kt#L95-L145) and [TenBitRec · FixedFrameRates.kt](https://github.com/pilerks1/TenBitRec/blob/2b5b8e112e4f79ec4f6d1ee099843315f2383158/app/src/main/java/com/pilerks1/tenbitrec/camera/camera2/FixedFrameRates.kt) | Evaluate combinations of codec, resolution, color, stabilization and fps. Keep unknown results distinct. A query is weaker evidence than recording a take. | Controls, Profile and the pilot already filter settings and probe specific paths. The ordinary pilot key omits the physical lens and device build. A single supported label cannot describe converted 25 fps, preview resolution and actual file resolution. |
| [TenBitRec · CameraRequestCompiler.kt](https://github.com/pilerks1/TenBitRec/blob/2b5b8e112e4f79ec4f6d1ee099843315f2383158/app/src/main/java/com/pilerks1/tenbitrec/camera/camera2/CameraRequestCompiler.kt) and [TenBitRec · ExposureHandoff.kt](https://github.com/pilerks1/TenBitRec/blob/2b5b8e112e4f79ec4f6d1ee099843315f2383158/app/src/main/java/com/pilerks1/tenbitrec/camera/camerax/ExposureHandoff.kt) | Compile controls together and compare exposure requests against returned metadata during transitions. | Capture.applyExposure, Controls and the GPUI settings catalog contain overlapping constraints. Existing AE hold and tap focus should remain. |
| [motioncam-newlife · RawBufferStreamer.cpp](https://github.com/Stanislav-Povolotsky/motioncam-newlife/blob/93b529b554a09e8bc366b19711aee3905cb5346a/libMotionCam/libMotionCam/source/RawBufferStreamer.cpp#L39-L95) and [motioncam-newlife · RawContainerImpl.cpp](https://github.com/Stanislav-Povolotsky/motioncam-newlife/blob/93b529b554a09e8bc366b19711aee3905cb5346a/libMotionCam/libMotionCam/source/RawContainerImpl.cpp#L317-L367) | Separate parallel processing from storage, persist frame offsets and rebuild a missing index by scanning records. | RawWriter already has two compression workers and ordered I/O. TRB1 already packs tiles. The next gains to measure are queue stalls, compression on noisy scenes and reliable random access. |
| [PhotonCamera · CrawVideoCalibration.java](https://github.com/eszdman/PhotonCamera/blob/c8d7dd03b979de4465ae7abf2ca934bd7bd25bd1/app/src/main/java/com/particlesdevs/photoncamera/processing/postpipeline/CrawVideoCalibration.java) and [PhotonCamera · NoiseModeler.java](https://github.com/eszdman/PhotonCamera/blob/c8d7dd03b979de4465ae7abf2ca934bd7bd25bd1/app/src/main/java/com/particlesdevs/photoncamera/processing/render/NoiseModeler.java) | Convert calibration into the stored sample domain, account for binning and use per-frame noise data. | ShotReport stores dynamic metadata, but ClipDng uses static white level while traw_to_dng.py prefers dynamic levels. Check the effect on actual devices before assuming every RAW10 file is wrong. |
| [PhotonCamera · GyroAlignment.java](https://github.com/eszdman/PhotonCamera/blob/c8d7dd03b979de4465ae7abf2ca934bd7bd25bd1/app/src/main/java/com/particlesdevs/photoncamera/processing/GyroAlignment.java#L50-L118) and [PhotonCamera · HotPixelStore.java](https://github.com/eszdman/PhotonCamera/blob/c8d7dd03b979de4465ae7abf2ca934bd7bd25bd1/app/src/main/java/com/particlesdevs/photoncamera/settings/HotPixelStore.java) | Model relative camera rotation, OIS and sensor-specific defects during replay. | MotionLog and GCSV already exist. Use the measurements to develop footage without changing archived Bayer samples. |
| [FadCam · RemoteStreamManager.java](https://github.com/anonfaded/FadCam/blob/81975d2b1c1d7e375b65de39f7e6b78a6aadcbc6/app/src/full/java/com/fadcam/streaming/RemoteStreamManager.java#L1725-L1742) | Control monitoring quality and frame rate independently. | GpuPreview reads back a fixed 640 × 360 RGBA image. Remote RAW transport is a separate recording path and must keep its own delivery guarantees. |

## P0 · Protect recording and exported footage

### 1. Find the missed-frame boundary before more tuning

- Add a bounded in-memory trace to Capture, RawEncoder, GpuPreview and SyncAudio. Store camera frame number, sensor timestamp, image acquisition, metadata match, queue wait and depth, GPU completion, codec PTS, mux write and preview surface generation. Flush summaries and exceptional windows after stop. Keep the per-frame log off.
- In core/src/profile.rs distinguish deliberate 30→25 conversion, missing sensor timestamps, lost metadata, queue rejection, codec loss and duplicate PTS. Match frames by identity. A successful encoder count can coexist with upstream loss. Two prior 342-frame takes had maximum gaps of 66.7 and 33.3 ms respectively.
- Repeat on the same rear lens at 4K30 Direct Log with mic and LUT, with and without Home, lock, rotation and screenshot capture. Record thermal level and clock drift. Compare with standard Video and 1080p. Change one variable per run.
- Gate: identify the first failing stage for every gap. Require zero unexplained gaps in 20 leave/return cycles before claiming seamless switching. Retain the current warning and stop policy on failure.

### 2. Make the preview disposable

- Extract a session owner from android/Capture.java in stages. First move surface ownership and camera callbacks, then recorder, mic and stop handling. CaptureService owns the active background session. The activity binds controls and a replaceable preview surface. Keep foreground start, notification Stop and explicit permission checks.
- Queue attach/detach on one renderer thread, coalesce stale surface generations, and release old writers after outstanding buffers return. Start with the existing PRIVATE relay. Compare against keeping a warm GL context across pause. Drop monitor work before recorder work. Keep the simpler path if the trace shows the bottleneck elsewhere.
- Exercise activity recreation, two rapid returns, power lock, notification Stop while hidden, denied notifications and camera disconnect. Verify orientation, focus coordinates, LUT, audio and first fresh preview frame. Target under 500 ms after a usable surface exists. No extra recording session, orphaned wake lock or frozen last image.

### 3. Make both DNG exporters agree

- Add fixtures to test_sensor_export.py and a matching phone export check for TR01, TR10 and TRB1. Include static and dynamic black/white, a 12-bit sensor reporting levels for unshifted RAW10, crop parity, half/quarter modes, all CFA layouts and missing shading maps.
- Specify sample depth, scale and black-channel ordering explicitly. Validate dynamic data and fall back to static values with a warning. Convert only when the stored domain differs. Check both ClipDng.java and traw_to_dng.py against common expected tags and pixel arrays. Preserve existing file readers and original samples.
- Gate: byte-identical unpacked mosaic, matching decoded levels, color matrices, orientation and shading coordinates in both exports. Use dark and flat-field frames for level checks. Absolute color accuracy requires a physical reference target.

## P1 · Make capability and recovery explicit

### 4. Add a per-lens compatibility report

- Create a versioned Rust profile keyed by device build, camera and physical route, app pipeline version, RAW input, crop, output dimensions, codec name, bit depth, transfer, rate control, requested and source fps, stabilization, mic and storage destination.
- Populate inexpensive Camera2 and encoder queries first. Offer a cancellable scan of selected combinations using existing preflight and Main10 chart checks. Save requested, negotiated and decoded results separately. Show advertised, measured, failed or unknown, with reasons and last test date. Invalidate after firmware or pipeline changes.
- Display actual dimensions in GPUI and the remote panel. The front-camera clap clip was 1296 × 976. Keep that valid mode. Explain conversions such as 25 fps from 30. Offer P010 copy, lower resolution or ordinary AVC explicitly when necessary. Never silently change Log into SDR.
- Gate: compare the report with decoded files on front and rear cameras. Repeat on Snapdragon, Exynos, MediaTek and XRING hardware as available. Mark untested devices unknown.

### 5. Compile and verify control changes

- Make one immutable request description for preview and capture. Apply manual exposure, bias, locks, focus, WB and frame duration with one precedence rule. GPUI and remote controls consume the same availability reasons. Preserve saved keys.
- Match the first five results of a new session to the settled preview. Report requested versus measured values when the HAL clamps them. Test AE→manual→AE, focus hold, Kelvin, lens changes and 25 fps. Reject impossible shutter times before recording. Verify that controls return to their prior state after stop.

### 6. Recover interrupted takes and joins

- Keep TR01/TR10/TRB1 readable. Add a rebuildable sidecar index with sequence, offset, length, timestamp, metadata reference and checksum. Match sidecars by timestamp. Recover complete frames from a truncated tail into a new output. Report missing metadata instead of inventing calibration.
- Extend JoinService with a durable take manifest recording segment URIs, time origins and join state. Resume interrupted joins on explicit recovery. Verify payloads, per-track timestamps and AAC continuity at every boundary before cleanup. Never delete sources on failed verification.
- Gate: inject truncation, corrupt lengths, unavailable storage, process kill during finalization and reboot during join. Test over 4 GiB and a 30-minute take. Verify idempotent retry, exact surviving frame counts and no duplicate publication.

## P2 · Optimize only against measurements

1. **Lossless RAW.** Benchmark current TRB1 against same-color delta prediction with adaptive tile widths, an uncompressed escape and 1/2/4 workers. Measure compression ratio, p95/p99 encode and write times, memory, heat and drops on dark, noisy, bright and moving scenes. Preserve output order. Require bit-exact round trips and sustained throughput above input rate. Introduce a new version only if gains justify updating phone, desktop and laptop readers together.
2. **Remote monitoring.** Keep lossless preview selectable. Add a separate low-bandwidth monitor with independent size and fps, bounded latest-frame delivery and optional hardware encoding. Separate control latency from monitor traffic. Test laptop disconnect, slow clients and reconnection while recording. A remote RAW interruption must preserve the partial take and warn immediately.
3. **RAW replay.** Record noise profile, OIS samples when available and deduplicated shading maps. Build desktop dark-frame calibration and hot-pixel correction first. Key maps by physical sensor, resolution, crop and temperature range. Add gyro-assisted burst alignment, motion rejection and optional temporal denoise in replay. Compare moving edges and fine texture with single-frame output. Do not put experimental filters in the capture path.
4. **Sync regression.** Retain the independent LiveMic meter. Measure clap onset against visible contact at start, middle and end across segment boundaries and Home transitions. Track display latency separately from recorded offset. The previous 14-clap clip does not justify a fixed 200 ms correction.

## Release evidence

For every candidate record the exact revision, device, route, settings, actual encoded format, queue peaks, frame gaps, metering delay, audio drift, temperature and storage headroom. Run core tests, strict Clippy, GPUI tests, Python export and transport fixtures and both Android builds. Then run 100 short cycles and three 30-minute takes per advertised sustained profile. Decode each take, inspect boundaries and publish failures alongside passes in UI_RESULTS.md. These are proposed gates. No new hardware qualification was performed for this review.

## Reference boundaries

The inspected root licenses are GPLv3 for [motioncam-newlife · LICENSE](https://github.com/Stanislav-Povolotsky/motioncam-newlife/blob/93b529b554a09e8bc366b19711aee3905cb5346a/LICENSE), [FadCam · LICENSE](https://github.com/anonfaded/FadCam/blob/81975d2b1c1d7e375b65de39f7e6b78a6aadcbc6/LICENSE) and [PhotonCamera · LICENSE](https://github.com/eszdman/PhotonCamera/blob/c8d7dd03b979de4465ae7abf2ca934bd7bd25bd1/LICENSE), and MPL 2.0 for [TenBitRec · LICENSE](https://github.com/pilerks1/TenBitRec/blob/2b5b8e112e4f79ec4f6d1ee099843315f2383158/LICENSE). Use these as design references. Review individual file and dependency terms before importing any implementation, asset or model.

## 0.1.0-rc1 implementation record

See UI_RESULTS.md for the release candidate measurements. Earlier design notes above describe the starting point.

- P0 now includes bounded sensor, acquisition, submission and mux counters, maximum offer time, timestamp gaps, a warm preview context, direct-buffer Rust Bayer metering and DNG calibration changes. Outstanding work includes full session ownership outside the activity, per-frame identity reconciliation across asynchronous stages, audio and surface timelines, and cross-reader calibration fixtures.
- P1 adds firmware and lens specific preflight keys, a capture profile view, initial manual exposure comparisons, a verified-frame index command and a persistent multipart join retry queue. A full profile scanner, unified immutable control model, interruption matrix and indexed metadata checksums remain open.
- P2 adds a selectable low-bandwidth RGBA stream and noise and OIS report columns when reported by the HAL. Existing TRB1 remains unchanged. Delta compression benchmarks, hardware monitor encoding, map deduplication, calibrated replay and the cross-segment sync suite remain open.
- This candidate has no sustained-profile designation. Do not infer platform-wide qualification from one phone.

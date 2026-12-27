A1 implemented, untested. Processed RGB monitor tap, bounded buffer handoff and RAW scopes (RawEncoder, Capture, GpuPreview). Part C must check latency, overlays and cadence.

[Release GPU and hardware-buffer measurements](UI_RESULTS.md#release-hardware-buffer-tests) supersede earlier debug 4K throughput numbers on this device.
A2 implemented, untested. Half-float LUT data and display conversions, baked output range, tags and report (Lut, RawEncoder, GpuPreview, Capture, ShotReport, mobile). Part C must check identity LUT, named output tags, gradients.
A3 implemented, untested. Added four transfer branches, gamut selection and linear stops. Matrix derivation and source traceability incomplete (RawEncoder.java, Capture.java, lib.rs). Part C must check vendor vectors, menu and tags.
A4 implemented, untested. Added shading map sampling and experimental highlight blending. Kelvin, DNG map and proper luma filter outstanding (RawEncoder.java, Capture.java, lib.rs). Part C must check flat-field, clipped patches, Bayer identity and sharpening.
A5 implemented, untested. Per-camera tenth-step zoom and RAW 1x request. Physical lens session probing outstanding (Capture.java). Part C must check startup lens, saved zoom, focus and framing.
A6 implemented, untested. RAW10 vertical centre crops pass scaled dimensions to existing dynamic readers. UHD restricted to 3840-wide input. DNG origin adjustment outstanding (Capture.java, RawWriter.java, lib.rs). Part C must check phase, DNG, receiver and stride per scale.
A7 implemented, untested. Measured ordinary muxed Mb/s across rollovers. MediaRecorder replacement and rate control still outstanding (Capture.java). Part C must check compare stat size with duration and 120/200/400 targets.
A8 implemented, untested. Added local RAW benchmark and RAW10 gap step-down after save. Ordinary preflight and thermal headroom outstanding (Capture.java, Controls.java, lib.rs). Part C must check duration, cache, failure recovery and file consistency.
A9 implemented, untested. Added offscreen paths for encoded and regular takes, notification prompt, ordered disarm intent and dual Stop routing (Capture.java, CaptureService.java). Part C must check fast failures, denied permission, notification stop and screen lock per mode.
A10 implemented, untested. Added MediaStore take browser, related filenames, MP4 viewer and confirmed individual deletion. On-device CinemaDNG and per-clip gap counts outstanding (Capture.java, lib.rs). Part C must check both collections, player, cancel and sidecar selection.
A11 implemented, untested. Added sparse Bayer intensity distribution and RGB white clipping readout at take start. Continuous scopes outstanding (Capture.java). Part C must check compare with full histograms on four CFA phases.
A12 implemented, untested. Added named local presets, motion-on initial choice and local RAW interval selection. Custom reserve and GCSV outstanding (Capture.java, Controls.java, lib.rs). Part C must check preset restore, elapsed times, audio and first launch.
B1 implemented, untested. Drain all available matched frames per image or metadata event. Pending metadata at stop remains a risk (Capture.java). Part C must check callback permutations and final timestamps.
B2 implemented, untested. Added keyframe-aligned Main10 rollover with shared audio clock. AAC packets spanning a cut need measurement (RawEncoder.java, Capture.java, SyncAudio.java). Part C must check packet continuity, playback and recovery after allocation errors.
B3 implemented, untested. Adjusted benchmark path, rollover scope and remote key range. A-item exceptions remain release blockers (Capture.java, RemoteLink.java, remote_capture.py). Part C must check real settings in pilot and remote option round trips.
B4 implemented, untested. Updated qualification scope, feature limits, monitor notes and field procedure. Historical results retain original dates (FEATURES.md, STATUS.md, README.md, FIELD_TEST.md). Part C must check consistency against current test evidence.
1 implemented, untested. Clear unpack row length and use direct gain data (RawEncoder). Part C must check padded mosaics and the following gain map.
2 implemented, untested. Capture reports producer, uploaded, drawn and saved frames. GpuPreview expires the monitor at 500 ms, resets between takes, checks GL errors and blanks the offscreen path. The GPUI status names the reason. Part C must compare back-to-back take counters.
3a implemented, untested. Physical member routing with preview retry (Capture). Part C must check supported session combinations and calibration.
3b implemented, untested. Manual temperature and tint on capable sensors (Controls, Capture). Part C must check chart response and AWB restore.
3c implemented, untested. Bayer map samples and crop origin in CSV and DNG gain opcodes (ShotReport, traw_to_dng.py). Part C must check phase and exported corner gains.
3d implemented, untested. MediaCodec surface output, rate control and keyframe rolling (SurfaceVideo, Capture, SyncAudio). Part C must check interval timing, audio, measured rates and 2 GiB rollover.
3e implemented, untested. Local pilot measurements, thermal headroom and storage estimate (Capture). Part C must check mode-specific results and safe abort.
3f implemented, untested. Local RAW plus matching CSV to uncompressed DNG sequence (ClipDng, raw_bridge.rs). Part C must check CRC, metadata, Bayer values, sequence timing and interruption.
3g implemented, untested. Per-stem estimated missed frames for local RAW and HEVC takes with a CSV running count (Capture, ShotReport). Part C must compare timestamps with the library.
3h implemented, untested. Repeated Bayer intensity samples and clipping while capturing (Capture). Part C must compare against decoded data.
3i implemented, untested. Local keep-free entry in MiB (Capture). Part C must check effective reserve, cancellation and restart.
3j implemented, untested. Local GCSV gyro stream alongside motion CSV (MotionLog). Part C must check import, orientation and timebase.

## Recording recovery and viewfinder
1. Capture.java republishes Ready with the refusal reason and echoes ignored starts. Implemented, untested. Check thermal, format, clock and reserve refusals.
2. Capture.java drops unmatched stale images, purges old results and avoids duplicate gap counts. Implemented, untested. Check delayed metadata.
3. Capture.java keys the physical result by its own timestamp. Implemented, untested. Check physical cameras.
4. SurfaceVideo.java uses the initial audio attachment before segment reattachment. Implemented, untested. Check AAC trim.
5. Capture.java starts recording before repeating requests. Implemented, untested. Check claps and recorder startup failures.
6. Capture.java restores preview on an empty RAW cancel. Implemented, untested. Check rapid stop.
7. Capture.java and mobile/src/lib.rs prefer supported RAW10 for new settings and estimate payload MB/s before capture. Implemented, untested. Check saved choices.
8. Capture.java logs a worker stack and offers retry after eight seconds of Starting or Saving. Implemented, untested. Check stalled callbacks.
9. mobile/src/lib.rs and Capture.java add mode shortcuts and a Sony profile. Implemented, untested. Check strip, gamut and output filename.
10. Controls, Capture, RemoteLink, SurfaceVideo, RawEncoder, GpuPreview and mobile UI expose capture locks, clipping warnings, keyframe interval, 160 Mb/s and sensor-centered Direct Log sizes including 3840 × 1616. Implemented, untested. Check 10-bit negotiation, crop framing and motion under sustained load.
11. GpuPreview fits the active image aspect ratio, including processed preview and camera fallback. Implemented, untested. Check rotation, framing, LUT and remote.

## Landscape camera revision

See [UI guide](UI_GUIDE.md) and [phone results](UI_RESULTS.md). Added persisted modes, separate transfer and gamut, per-mode panels, exposure hold, independent clipping, rate capability checks, RAW tail metadata waiting and session stop guards. Direct Log still has intermittent frame gaps on the test phone.

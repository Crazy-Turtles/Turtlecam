# TurtleCam changes

## 0.2.0

Single-file fragmented MP4 and restart recovery, HDR Output, SDR grade exports, sampling options and DCP matrices. [Device checks and limits](V020.md).

## 0.2.0-preview.1

See [features and test limits](V020.md). The stable update channel remains on v0.1.9.

## 0.1.9

Signed ARM64 update. Use the matching remote_capture.py for laptop capacity reporting.

- Fixed a camera session race when starting immediately after switching from Direct Log to RAW.
- Added critical battery protection, adaptive preview thermal hysteresis, RAW write checkpoints, interrupted video sample checks and lower native frame-rate fallback.
- Added graded inspection for matching Direct Log conversion LUTs, sensor and codec rate filtering and reserve-aware storage estimates.

The corrected APK completed 98 short paired recording cycles on Xiaomi 22081212UG (35 Direct Log, 30 RAW and 33 Video). The app reported zero drops in these cycles. Testing stopped at the user's request. No independent decode or sustained recording qualification on this build. Debug and signed builds, 17 core tests, 4 UI tests, 11 Python tests, Java profile and framing checks, and strict core Clippy passed.

This release covers part of the v0.1.9 roadmap. Cross-device and high-speed qualification, interruption and thermal stress, full RAW recovery, and image-quality comparisons remain open. See [remaining work](https://github.com/Crazy-Turtles/Turtlecam/blob/v0.1.9/REMAINING_WORK.md).


## 0.1.8

Unlocked Auto returns to continuous AF after a tap, failed sweep or timeout where supported. Android 13+ checks notification access on launch and offers notification settings if Android suppresses the request. Other changes include camera request and GPU scheduling, RAW shutdown, reserve checks, high-speed Video, playback timing, independent manual axes, focus timing, highlight modes and desktop tools. See [measurements](ROADMAP_RUN.md).

## 0.1.5

- Match the idle viewfinder and focus coordinates to the selected sensor crop. Add Output / Monitor on the phone and paired controller.
- Restore manual exposure, focus, torch, background recording, inversion and output preview on launch.
- Overlap SHA-256 verification with MP4 packet processing using a bounded pool. Keep the second read and all publication checks.
- Download newer stable GitHub APKs in release builds and prompt for installation after digest and signing checks.

## 0.1.4

- Update exposure, focus, white balance and monitoring on the live capture request. Preserve the active sensor session in RAW and Direct Log.
- Add continuous ordinary-video zoom, capture countdown, a recent MP4 thumbnail and a preset from a passing preflight.
- Preserve the activity orientation lock. Add a rotating timer experiment for physical orientation changes during takes.
- Group capture settings and report battery, heat, storage time and profile-specific dropped-frame risk.

## 0.1.3

- Hold the activity and viewfinder orientation during startup, capture and saving. Restore sensor rotation when the session returns to idle or exits with an error.

## 0.1.2

- Added the recording watchdog in a separate Android process, per-event flash patterns, interruption alerts and paired laptop heartbeat monitoring.
- Added sensor-driven rotation, colored L/R meters, 48 kHz stereo with mono fallback and ordinary video microphone gain. Updated the laptop WAV receiver and Android audio duration check.
- Moved Direct Log noise reduction ahead of color processing. Off, Low and High replace the percentage slider. Detail and exposure offset default to zero. Direct Log gets an independent bitrate preference and starts at 80 Mb/s or higher.
- Added shutter preference when locking automatic exposure, pre-take warnings and a next-take resolution fallback. Optimized cropped uploads and GPU queue handling. Large P010 fallback transfers can overlap the next frame.
- See [measurements and limitations](STATUS.md) before choosing 4K Direct Log.

## 0.1.1

- Added Sony S-Gamut3 separately from S-Gamut3.Cine, plus Panasonic V-Gamut, REDWideGamutRGB, Canon Cinema Gamut and Blackmagic Wide Gamut. Saved IDs remain stable.
- Added Panasonic V-Log, RED Log3G10, Fujifilm F-Log and F-Log2, Canon Log 2 and 3, Blackmagic Film Gen 5 and Gamma 2.6. Clarified the existing ARRI LogC3 EI 800 label on phone and laptop.
- The S-Log3 display conversion now inverts the selected gamut matrix. Unbaked Direct Log filenames include transfer and primaries. See [Resolve setup](COLOR.md).
- Retry interrupted joins checks destination ownership and pending state. It removes the previous pending join before rebuilding and stops if cleanup fails. Published output and source parts are protected during recovery.
- Updated installation, recording, recovery and release documentation. See [0.1.1 measurements and limits](STATUS.md).

## 0.1.0 RC2

Added full-sensor Direct Log on compatible devices, a noise reduction slider and more color profiles. Grouped focus and white balance holds in General Settings.

## 0.1.0 RC1

Added Rust Bayer metering, capture traces, a dedicated preview relay, a lower-bandwidth monitor and journaled MP4 join retries.

[Earlier development notes](https://github.com/Crazy-Turtles/Turtlecam/blob/ef06fdeb7f3689c4eef5ac7bbb10e2737911a603/CHANGES.md) · [Earlier phone tests](UI_RESULTS.md)

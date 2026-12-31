# TurtleCam

**Stable 0.1.9** · [0.2 preview and limitations](V020.md) · [Preview download](https://github.com/Crazy-Turtles/Turtlecam/releases/tag/v0.2.0-preview.1)

[Remaining work by release](REMAINING_WORK.md) · [Detailed implementation and acceptance tests](MASTER_ROADMAP.md)

See [release controls and device results](ROADMAP_RUN.md) for the experimental high-speed Video, slow motion, exposure and desktop features.

Select **Auto** in Focus and leave focus lock and lock on record off for continuous tracking on compatible lenses. A tap temporarily focuses at that point. On Android 13 or later the app asks for notification access at launch if missing. If the system stops prompting, choose **Open settings** to allow recording alerts.

<img src="cam_logo.jpeg" width="112" alt="TurtleCam">

**[Download the signed APK](https://github.com/Crazy-Turtles/Turtlecam/releases/download/v0.1.9/TurtleCam-0.1.9-arm64-v8a.apk)** · [Release notes and SHA-256](https://github.com/Crazy-Turtles/Turtlecam/releases/tag/v0.1.9) · [Test results](STATUS.md)

TurtleCam records ordinary video, Bayer RAW and 10-bit HEVC developed from the sensor on Android. Camera2 runs capture, Rust handles RAW processing and GPUI draws the controls.

## Install

Use an ARM64 phone with Android 13 or later. Open the APK, allow installation from your browser or file manager if prompted, then grant camera access. Allow the microphone for sound and notifications for background Stop. The GitHub builds use the same signing certificate. A development build with a different signature cannot update in place. Preserve media and private data before changing channels.

From 0.1.5, release builds check the latest stable GitHub release on launch. A newer ARM64 APK downloads to private cache. TurtleCam checks the GitHub SHA-256 digest, package name, version and installed signing certificate before offering **Install** or **Later**. Android may ask you to allow installations from TurtleCam. Installation always needs your approval. If offline, reopen the app when connected. Older builds need the first update by hand.

## Framing and settings

Tap **Level** to align the moving center line with the two fixed marks. For overhead shots, center the bubble in the ring. The guide turns green within one degree of alignment.

Tap **Output** at the top left to see the file framing without the grid, monitoring LUT, magnifier, desqueeze, scopes or exposure overlays. Tap **Monitor** for normal camera color and monitoring aids. Focus magnification resets when switching views or reopening the camera. In Direct Log, **Output** previews the RAW shader output before and during recording, including the selected gamut, transfer and baked LUT. Idle processing is capped at 20 fps. If the processed feed stalls, the camera feed is used until it recovers. Bayer files have no single rendered appearance. Phones without a sensor-aspect preview stream may still crop the field of view.

Manual ISO and shutter persist together. Choose **Auto** to clear both. Supported preferences including manual focus, torch and background recording survive reopening. Zoom is remembered per camera. Exposure is bounded by the current lens and frame interval. Temporary holds, taps and recording state do not restart with the app.

## First take

1. Choose **Video** for processed camera footage, **RAW Video** for Bayer files, or **Direct Log Video** for HEVC Main10. Hardware support varies per lens.
2. Select lens, resolution and frame rate. In General Settings choose the storage reserve, record locks and background behavior. Run the 10-second preflight before using a new configuration.
3. For Direct Log, open Color and select the transfer first. Choose **S-Log3 → Sony S-Gamut3** for the non-Cine primaries or **ARRI LogC3 · EI 800 → ARRI Wide Gamut 3**. See [all 14 spaces, 21 transfers and Resolve setup](COLOR.md).
4. In Direct Log, **Color → Noise reduction** offers Off, Low and High. Low is the initial setting for 720p and 1080p through 30 fps. Other sizes start at Off. A saved selection takes priority. The edge-aware filter acts on same-color sensor samples before the curve and LUT. RAW files retain their Bayer samples. A baked LUT changes file pixels. A monitor LUT only changes the display.
5. Record a short take and inspect the saved file. Video goes to Movies/TurtleCam. Direct Log and RAW go to Download/TurtleCam. Keep the matching CSV with Bayer RAW files for development. Motion logging defaults to off and is available for RAW Video. Video and Direct Log save MP4 without CSV sidecars.

## Before recording

Rotate the phone before pressing Record. The viewfinder and video keep that orientation through recording and saving. Automatic screen rotation resumes when the camera is ready. The audio meter shows green, amber and red peaks for L/R during stereo capture, or M on a mono route.

Direct Log starts at 80 Mb/s or higher in bitrate modes. You can save a lower target independently of Video. Detail and exposure offset start at zero. With auto exposure and the record lock enabled, TurtleCam trades excess ISO for shutter time on manual-capable sensors. At 25 fps it targets 1/50 s, or 1/60 s under detected 60 Hz lighting. Bright scenes and sensor limits can change that choice. Unlocked auto exposure remains camera-controlled.

If heat, space or past frame loss triggers a warning, lower the load or tap REC again within eight seconds to accept the risk. Severe heat and the storage reserve still block recording. The estimate uses the selected bitrate, 200 Mb/s for CQ or uncompressed Bayer throughput. A successful short pilot cannot predict a long take.

**On Snapdragon SM7635**, start with Direct Log 1080p24. UHD 24 fps Direct Log dropped frames in testing. Use ordinary Video with HEVC at 80 Mb/s for UHD, or test 15 fps in Direct Log first. With **Step down next take**, a lossy Direct Log run can select 1080p or 720p after the file closes. The current clip keeps its original resolution.

## Recording alerts

Open **General Settings → Phone watchdog**. A separate process in this APK watches video takes. By default a normal stop requests one flash. Storage, severe heat and recording faults request three. Camera process loss and stalled progress request groups of three every four seconds for a minute. Each event can be set to Off, one, three or repeat. Vibration and alert notifications apply to enabled interruptions. Allow notifications for the Silence action.

For a second alert, run the paired laptop server below, even when saving on the phone. The dashboard watches saved frames and warns if contact is lost for four seconds during an observed take. Keep the computer awake. Use **Silence laptop** or launch with `--silent-watch` for visual alerts only. Update the laptop script alongside the APK for stereo WAV and watchdog support.

The flash can be unavailable while a stalled camera owns it. Android may suppress vibration or notifications. Force-stopping the whole app, losing power or terminating both processes defeats the local watchdog. The laptop must have seen the take start. Test alerts before relying on them.

## Recovery

Long MP4 takes are split during capture and joined without transcoding after stop. Allow extra free storage for another copy of the take above your reserve. The joiner verifies track counts, payload digests, ending timestamps and encoded video count before publishing and removing parts.

If the app closes during a join, keep the parts in place. Reopen TurtleCam and choose **General Settings → Retry interrupted joins**. The app removes the journaled unfinished destination before rebuilding. This cannot recreate footage that never reached a complete part.

```powershell
cargo +stable run --locked --bin traw -- build/sample.traw --index
cargo +stable run --locked --bin traw -- build/sample.traw build/recovered.traw
python traw_to_dng.py build/remote-captures/TAKE.traw build/dng-export
```

Use a new recovery path. The RAW tool stops at the first unreadable record and keeps the preceding complete frames. Check the exit status and verify the recovered file.

## Laptop recording

Download [remote_capture.py](https://github.com/Crazy-Turtles/Turtlecam/releases/download/v0.1.9/remote_capture.py) on a trusted computer with Python 3 and ADB on PATH or in ANDROID_HOME. Run `python remote_capture.py serve --serial SERIAL --manual-pair --output build/remote-captures`. Import the generated pairing file through **Pair laptop** in General Settings. Keep the token and local URL private. Open the dashboard, choose RAW Video, RAW10 and the paired laptop destination. Monitor traffic is separate from capture. The dashboard offers full RGBA preview and a lower-bandwidth 320 × 180 option.

## Documentation

[Changes](CHANGES.md) · [Controls and UI bridge](UI_GUIDE.md) · [Earlier device measurements](UI_RESULTS.md) · [Engineering plan](REFERENCE_PLAN.md)

## Windows build

Requires PowerShell 7, Git, stable Rust, a JDK (tested with 23), ANDROID_HOME with Android platform 35, build-tools 35.0.0, NDK 28.0.12674087 and platform-tools. Run from the project root.

```powershell
rustup target add --toolchain stable aarch64-linux-android x86_64-linux-android
./build.ps1
./build.ps1 -Abi x86_64
cargo +stable test --locked -p turtle-core
```

The first build fetches [GPUI Mobile](https://github.com/itsbalamurali/gpui-mobile) at the pinned revision into .deps. Subsequent builds reuse this checkout. The script runs host tests, builds the native library, compiles Java, assembles the APK with Android SDK tools and verifies the debug signature. Keep build/debug.p12 private and out of version control. Debug builds use a public development password and must never be published.

## Test a take

Select a dedicated test device in ADB. Use x86_64 for an Intel emulator. Replace SERIAL with the device identifier.

```powershell
$adb="$env:ANDROID_HOME/platform-tools/adb.exe"
& $adb devices
& $adb -s SERIAL install -r build/arm64-v8a/TurtleCam-debug.apk
& $adb -s SERIAL shell am start -n dev.turtle.cam/.Capture
& $adb -s SERIAL shell run-as dev.turtle.cam cat files/probe.json
& $adb -s SERIAL logcat -d -s TurtleCam
```

Allow camera access. Microphone access is optional. Record for at least 10 seconds, stop, wait for Saved and inspect Movies/TurtleCam in the device gallery. Repeat after rotating and backgrounding. Confirm the preview and clip have matching orientation and framing. Inspect streams with ffprobe and decode with ffmpeg. Never infer real device throughput from the emulator.

The report lists Android numeric capability IDs and format IDs. RAW_SENSOR is 32, RAW10 is 37, RAW12 is 38 and PRIVATE is 34. A zero minimum duration means unknown. The report stays in app-private storage and contains the OS build fingerprint. Review before sharing.

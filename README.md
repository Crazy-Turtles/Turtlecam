# TurtleCam 0.1.1

<img src="cam_logo.jpeg" width="112" alt="TurtleCam">

**[Download the signed APK](https://github.com/Crazy-Turtles/Turtlecam/releases/download/v0.1.1/TurtleCam-0.1.1-arm64-v8a.apk)** · [Release notes and SHA-256](https://github.com/Crazy-Turtles/Turtlecam/releases/tag/v0.1.1) · [Test results](STATUS.md)

TurtleCam records ordinary video, Bayer RAW and 10-bit HEVC developed from the sensor on Android. Camera2 runs capture, Rust handles RAW processing and GPUI draws the controls.

## Install

Use an ARM64 phone with Android 13 or later. Open the APK, allow installation from your browser or file manager if prompted, then grant camera access. Allow the microphone for sound and notifications for background Stop. The GitHub builds use the same signing certificate. A development build with a different signature cannot update in place. Preserve media and private data before changing channels.

## First take

1. Choose **Video** for processed camera footage, **RAW Video** for Bayer files, or **Direct Log Video** for HEVC Main10. Hardware support varies per lens.
2. Select lens, resolution and frame rate. In General Settings choose the storage reserve, record locks and background behavior. Run the 10-second preflight before using a new configuration.
3. For Direct Log, open Color and select the transfer first. Choose **S-Log3 → Sony S-Gamut3** for the non-Cine primaries or **ARRI LogC3 · EI 800 → ARRI Wide Gamut 3**. See [all 14 spaces, 21 transfers and Resolve setup](COLOR.md).
4. Noise reduction defaults to off and affects the Direct Log monitor and encoded output. RAW files retain their Bayer samples. A baked LUT changes file pixels. A monitor LUT only changes the display.
5. Record a short take and inspect the saved file. Video goes to Movies/TurtleCam. Direct Log and RAW go to Download/TurtleCam. Keep metadata, audio and motion sidecars with the take.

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

Connect a trusted computer through ADB. Run `python remote_capture.py serve --serial SERIAL --manual-pair --output build/remote-captures`. Import the generated pairing file through **Pair laptop** in General Settings. Keep the token and local URL private. Open the dashboard, choose RAW Video, RAW10 and the paired laptop destination. Monitor traffic is separate from capture. The dashboard offers full RGBA preview and a lower-bandwidth 320 × 180 option.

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

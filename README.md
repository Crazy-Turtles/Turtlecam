# TurtleCam

**[Download the signed Android APK](https://github.com/Crazy-Turtles/Turtlecam/releases/download/v0.1.0-rc2/TurtleCam-0.1.0-rc2-arm64-v8a.apk)** · [Release notes and checksum](https://github.com/Crazy-Turtles/Turtlecam/releases/tag/v0.1.0-rc2)

For ARM64 phones running Android 13 or later. Open the APK on your phone, allow installation from your browser or file manager if prompted, then open TurtleCam and grant camera access. The GitHub RC1 and RC2 builds use the same certificate. A locally signed development build cannot be updated with this APK.

### Recording controls

- General Settings includes lock focus on record and lock white balance on record. Use autofocus and auto white balance before arming them. Manual focus and Kelvin are already fixed.
- Select RAW Video with crop off for full sensor Bayer data. Direct Log offers native output when supported by the HEVC encoder. Full sensor means the largest Camera2 RAW stream exposed to TurtleCam on that lens.
- Color → Noise reduction adjusts low-contrast smoothing in the Direct Log monitor and encoded output, from off to 100% in 2% increments. It defaults to off. Original Bayer data stays unchanged.
- Choose transfer before gamut. [ARRI LogC4](https://www.arri.com/resource/blob/278790/f3318e8c9c65617d8c5ca3f8b3e32051/2023-05-arri-logc4-specification-data.pdf) suggests ARRI Wide Gamut 4. LogC3 suggests Wide Gamut 3. Other additions include sRGB, gamma 2.2 and 2.4, Display P3 primaries and Adobe RGB primaries. These are mathematical encodings of phone sensor data. In an editor assign custom log and gamut manually, as standard Android HEVC color tags cannot describe all these combinations.

<img src="cam_logo.jpeg" width="112" alt="TurtleCam">

See the [current controls](UI_GUIDE.md) and [UI qualification](UI_RESULTS.md). Earlier measurements describe the builds tested at the time.

Start with the sensor output at 1×. Log monitoring switches to a downsampled compute output while recording with the display active. Keep display LUTs separate from baked output. Review CHANGES.md before relying on experimental modes.

Read [PLAN.md](PLAN.md) for milestones and [STATUS.md](STATUS.md) for evidence. This workspace is for testing with disposable footage.

## Direct Log release path

Camera2 matches the Bayer image to its capture result. A bounded queue (two jobs normally, four with background recording enabled) hands image ownership to RawGPU. RawMux drains HEVC, pumps timestamped audio and writes segments independently. The GPU packs P010, then draws into an ImageWriter hardware buffer imported through an EGL image. A native fence signals completion. The encoder receives this allocation without a full-frame CPU readback or copy. RAW sensor uploads, downscaled preview transfers and the fallback byte-buffer path still use CPU-accessible memory.

The first use of a new output configuration in a process runs a disposable Main10 encode and decode check. The app checks four YUV patches and the requested HDR transfer. It uses the original P010 byte-buffer input if sharing fails this check. Active takes never change their encoder path. Debug chart tests use byte-buffer input. See [release measurements](UI_RESULTS.md#release-hardware-buffer-tests).

The native bridge in android/shared_buffer.c is built by build.ps1 and packaged as libturtlebuffer.so. See [Android hardware buffer ownership](https://developer.android.com/ndk/reference/group/a-hardware-buffer) and [Qualcomm gralloc pixel formats](https://android.googlesource.com/platform/hardware/qcom/sdm845/display/+/android-10.0.0_r40/gralloc/gralloc_priv.h) for the allocation interfaces and VENUS P010 identifier.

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

## Boundaries

Tap **Settings** to browse the available options. Tap a value on the left rail to open its picker directly. Use **All** to return to the list or **Done** to close it. During video, **Lock** disables the shutter until you tap **Unlock**. Time-lapse uses silent recording and persists across launches. Turn it off under Video to restore regular video. Check microphone status before each take.

Monitor controls use processed SDR luma, not sensor clipping. False color uses violet under 3%, blue under 10%, green around 45%, yellow over 85% and red over 95%. Scopes sample 128 × 72 locations with a saturating density display. They are visual aids, not calibrated instruments. Magnification, desqueeze, grid, guides and scopes are preview only. Rotation changes the preview and MP4/DNG orientation metadata. Manual exposure holds the paired setting at the last reading. Choose Auto exposure in either picker to restore automatic operation.

Camera2 feeds a SurfaceTexture sampled by an external OES shader in an OpenGL ES context separate from GPUI. The renderer coalesces pending frames and applies the producer transform. The ordinary AVC and HEVC path uses a MediaCodec input surface and MediaMuxer. No preview pixels cross JNI. Idle monitoring uses processed SDR. RAW burst still suspends the live feed.

## Continuous RAW and HEVC Main 10

Read [field notes](FIELD_TEST.md) for operation, colour management, storage estimates and desktop export. The physically tested settings are rear camera, 24 fps, packed RAW10 or 80 Mb/s processed HEVC. The monitor remains SDR. When Microphone is enabled, continuous RAW uses a separate mono WAV file and RAW-derived video modes use AAC at 48 kHz. A common timebase is required. The RAW resolution choice changes the stored Bayer dimensions. Half combines like-coloured samples, reducing the pixel count to a quarter. The default HEVC output is half the sensor width and height. The Direct Log resolution menu also offers supported 3840-wide center crops. Select Video, RAW, Direct Log or Sony S-Log3 before pressing the red record button. See [tutorial workflow](TUTORIAL.md) and [qualification](PART_C.md).

## RAW diagnostics

RAW burst pauses preview, captures up to 90 RAW_SENSOR images with a 256 MiB data cap, then restores preview. The app writes to Download/TurtleCam and attempts a single DNG in Pictures/TurtleCam when matching metadata exists. A timeout or interruption may leave a partial take. Verify the file before relying on it.

```powershell
cargo +stable run --locked --bin traw -- build/sample.traw
cargo +stable run --locked --bin traw -- build/sample.traw build/recovered.traw
```

The optional output must be new. Recovery stops at the first corrupt or incomplete frame with a nonzero exit status. Complete frames before the error are preserved. Re-run verification on the recovered file.

TR01 is a diagnostic format, with no compression, calibration, audio, exposure or orientation metadata. Each frame has four ASCII bytes TR01, width and height as u32, sensor timestamp in ns as u64, tightly packed 16-bit RAW_SENSOR samples in row order, then CRC32 of the entire preceding frame including header as u32. All numbers are little endian. There is no final index or end marker, so a clean frame boundary alone cannot prove the intended duration.

GPUI owns controls. TurtleCore handles action gating and elapsed time. The Camera2 adapter currently owns session sequencing and MediaCodec. The independent stream qualification module is tested on synthetic inputs and not yet connected to a device benchmark. No cloud services or analytics are configured.
## Paired laptop recording

Start the laptop receiver from the workspace with the connected phone awake and unlocked.

```powershell
python remote_capture.py serve --serial 17e43158 --output build/remote-captures
```

Open the dashboard URL printed by the receiver. Select RAW video capture, Packed RAW10, RAW compression, Paired laptop and the desired RAW resolution. The dashboard can trigger focus at a preview point, lock focus, set camera settings, import a monitor LUT and start or stop recording. Its preview is a read-only display screenshot and tap sends the dedicated focus command. All capture data is written to the laptop directory. Use Laptop sampling rate for deliberate low-rate full-sensor recordings. On a paired wireless-debugging link use its ADB serial rather than the USB serial. The receiver uses ADB forward/reverse connections bound to loopback and an unpredictable session token. For a non-debuggable package, start the receiver with --manual-pair and import its generated pairing document in Recording destination → Pair laptop. Delete the pairing document after use.

See [FIELD_TEST.md](FIELD_TEST.md) for verified configurations and [STATUS.md](STATUS.md) for exact evidence.

The PowerShell launcher can select the only attached phone automatically. For a wireless debugging connection, specify the phone's connection port and, when pairing for the first time, its separate pairing port.

```powershell
.\remote_capture.ps1
.\remote_capture.ps1 -Phone 192.168.1.20 -Port 37001 -PairPort 37002
```

Convert a RAW take and its matching CSV into a calibrated DNG sequence on the laptop. The exporter checks the sensor timestamp for every frame. Keep the matching WAV for audio.

```powershell
python traw_to_dng.py build/remote-captures/TAKE.traw build/dng-export
```


## Long takes and background recording

Video and Direct Log still finalize recovery parts during capture. After a successful stop, a foreground worker joins multi-part takes without transcoding. It uses video timestamps from the original recording timeline and the continuous AAC sample clock. The worker re-reads the new MP4 and compares track counts, payload digests, ending timestamps and encoded video frame count before publishing and removing the individual MP4 parts. Sidecars stay separate. Ordinary video goes to Movies/TurtleCam and Direct Log to Download/TurtleCam. Existing recordings are left alone.

Keep an extra take-sized amount of space available above the storage reserve. A 30-minute take at 150 Mb/s needs roughly 34 GB for capture plus another 34 GB temporarily for joining. Leave the parts in place until the saving notification finishes. If space or verification fails, keep the parts. A process kill can leave an unfinished last part.

Enable **General Settings → Recording → Background recording** before recording. Allow notifications and consider unrestricted battery use in Android app settings. Start recording with TurtleCam visible. The viewfinder stays live while TurtleCam is visible and resumes when you return. Once the recording notification appears, use Home to change apps or the power button to turn the panel fully off. Stop via the notification. The setting resets on app launch. Force-stop, permission revocation and OEM task killers can interrupt capture. Flash when recording stops is a separate switch in the same section. It defaults on and remembers your choice. A stop pulse requires the app to still be running and access to the flash or visible screen.

The arm64 build chooses codecs by capabilities. Direct Log requires Camera2 RAW, GLES compute and a working Main10 encoder. Devices without compatible GPU sharing use the slower P010 buffer path when available. Choose ordinary AVC video if the device cannot encode Main10. No silent downgrade to 8-bit Log.

## 0.1.0-rc1 distribution

The GitHub candidate targets ARM64 Android 13 and later. Camera2 RAW, Main10 and hardware buffer support depend on the lens, driver and codec. Check the capture profile and run preflight on each intended configuration before recording important footage. A short preflight cannot establish sustained performance.

A development install and a GitHub install signed by different keys cannot update each other. Preserve private app data and media before changing channels. Never uninstall as part of an automated upgrade. For a future Play listing, coordinate the app signing certificate before enrollment and use a separate upload key. The GitHub APK is for direct installation. See [Android app signing](https://developer.android.com/studio/publish/app-signing).

### Recovery and monitoring

- General Settings → Retry interrupted joins requeues journaled multipart takes. Files stay separate if sample verification fails. Keep space for a second copy until the join completes.
- Run `traw INPUT.traw --index > index.csv` with the desktop Rust tool to list zero-based frame number, byte offset, record length, timestamp in ns, width and height. Only complete records are listed. Check the exit code for a damaged tail. Use a new destination with `traw INPUT.traw RECOVERED.traw` to recover complete frames.
- Live phone display can switch to 320 × 180 at up to 10 fps. This only changes monitor traffic. The normal stream remains 640 × 360 RGBA.

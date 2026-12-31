# TurtleCam field test

Run `python phone-tests/check_take.py path/to/take.mp4 24` with the playback cadence. For uncompressed TR10 or TR01, use the .traw path and keep the corresponding CSV beside it. Check the [current test report](ROADMAP_RUN.md) before comparing device results.

For each profile record 10 seconds, decode every frame, compare timestamps, AAC end, colour tags, bitrate, P010 plane coverage, framing and LUT output. Then exercise locked Stop, storage reserve, audio loss, force-stop recovery and thermal shutdown. Record 100 start/stop cycles and three 30-minute trials per supported mode with the build ID and drop counts.

This is a debug build. Full 4096 × 3072 RAW10 at 24 fps with audio has shown stalls and early stops on the test phone. Start with half resolution for lower disk bandwidth. See the [feature audit](FEATURES.md) and [test ledger](STATUS.md). Use disposable test footage. Keep a second camera running for any important take.

## HD and 25 fps

Select Direct Log Video, then Size → 1920 × 1080 or 1280 × 720. These outputs sample a centered 16:9 region of the Bayer image. The recording preview reflects that crop. The idle camera feed can differ. The full sensor is still read. Ordinary Video lists supported MediaCodec sizes separately.

When Camera2 advertises 30 fps but no fixed 25 fps, the FPS picker explains the conversion. The sensor runs at 30 Hz. Direct Log selects frames on a 40 ms timeline, keeping measured sensor timestamps in the CSV. Ordinary Video requests five encoder targets per six sensor frames. Motion can show uneven sampling. Native 25 fps devices keep their fixed setting.

General Settings → On frame gap controls an overload. Continue and warn keeps recording and reports losses. Stop and save ends the take at the first qualifying gap. Low storage, overheating and write failures can still stop capture.

## Operation

- Use Mode at bottom left and the single record button on the right. Tap a chip for a floating panel. Only General Settings opens full screen.
- Check the viewfinder against an upright chart with a circle at the centre. Check both landscape rotations and both cameras. Use Rotation for manual correction. This also changes the orientation hint for video and DNG. Black margins preserve aspect ratio.
- Choose a monitor look under LUT. Exposure assist can run at the same time. Warm print is a built-in shader look. Import accepts a 3D .cube with red varying fastest, standalone 1D .cube, horizontal PNG strips and Hald PNG. Use 2–65 points per 3D axis and files below 16 MiB. Custom domains are supported. Combined shaper and 3D LUT files are rejected. Custom imports persist across launches. Monitor LUT and Preview tint affect only the preview. Log and HLG tint is a separate recording control.
- Select RAW Video or Direct Log Video under Mode. Use General Settings for RAW format, storage reserve and gap policy. Choose 24 fps under FPS. In Direct Log select the transfer and gamut under Color. Use the same button to start and stop video. With Microphone on, Bayer video writes a matching mono 48 kHz WAV file. Processed RAW video muxes AAC. Use Microphone gain for digital level adjustment from −18 to +12 dB. The meter shows peak levels. Positive digital gain can clip the audio. The phone must expose a realtime sensor clock for synchronized microphone input. Choose Microphone off for silent takes. During Direct Log capture the monitor uses processed frames. If those stop for 500 ms it falls back to the camera feed. LUT baking changes the file when explicitly enabled.
- During video tap Dim display to black out the viewfinder and reduce window brightness. Tap anywhere to restore it. This leaves the display powered and keeps the app in the foreground. The Android power button can interrupt recording.
- The gap threshold is 1.5 times the requested frame interval. Stop and save ends the take at the first larger gap. Continue and warn trades cadence for continuity. A full disk queue stops the take in either mode to preserve the frames already accepted. A storage reserve is a best-effort cutoff. The time estimate uses sensor dimensions or requested bitrate. Severe thermal status triggers a stop on the next periodic check.
- Pull the file from Download/TurtleCam and run `cargo +stable run --locked --bin traw -- path/to/take.traw`. Compare the verified count and timestamp gaps with the intended cadence. CRC checks cannot establish colour accuracy or recover missing frames.

## Desktop remote

Use a trusted private network and a trusted Windows PC with Android platform tools, ANDROID_HOME and scrcpy on PATH. Wireless debugging grants device-wide access. Open Android Wireless debugging and choose pairing by code. Supply the connection port and separate pairing port shown by Android. Enter the code at the prompt.

```powershell
.\remote.ps1 -Phone 192.168.1.20 -Port 37001 -PairPort 37002
```

Omit PairPort after pairing. Add -DisplayOff to request display blanking while mirroring. This is a whole-device mirror. It does not provide browser access, simultaneous camera synchronization or recording through lock or app suspension. Disable wireless debugging and forget the paired PC after use.

## Release blockers

Verify LUT import with a known chart and an identity LUT. Test camera switching, exposure, recorded orientation, gyroscope alignment and long takes at every advertised bitrate. Test low space, thermal throttling, camera disconnect, incoming calls, app backgrounding, stopped frame delivery and power loss. Check the last playable frame and any unpublished files after each interruption. Confirm remote reconnect and display blanking on the actual device.

Validate Log and HLG against calibrated targets and a known reference transform. Run multi-hour captures and interruption tests. Audio monitoring and gain, repeatable focus pulls, timecode sync, cloud media, a desktop renderer and native multicamera remote remain outstanding.

## RAW and derived video

Files go to Download/TurtleCam with a matching CSV shot report. Unavailable capture metadata may leave blank or null values. Sensor timestamps are not synchronized external timecode. Motion data is saved in Download/TurtleCam with a matching take stem and Android sensor type.

- Sensor 16-bit container uses TR01 records. Storage width does not imply 16 effective bits.
- Packed RAW10 uses TR10 records. The sensor supplies four pixels per five bytes. Each frame has the same 20-byte little-endian header and CRC32 trailer as TR01, with the magic changed and padding excluded. The desktop tool validates both and unpacks TR10 to unscaled 16-bit little-endian Bayer samples. Enable lossless bit packing under RAW compression. TRB1 stores independent groups of up to 64 samples, preserving all 10 bits, with a frame-level TR10 fallback when the result would grow. The Rust reader supports TRB1, TR10 and legacy TR01. Half resolution averages the four corresponding sites in each 4 × 4 source tile. It reduces stored samples by 75% and retains Bayer phase. It changes the sensor samples irreversibly. At 4096 × 3072 and 24 fps budget around 21.1 GiB per minute for packed footage.
- Use `cargo +stable run --locked --bin traw -- INPUT.traw --bayer16 OUTPUT.bayer` for headerless Bayer data. The file alone lacks CFA, black/white levels, colour calibration and frame timing. Retain the source. On the tested rear camera the Bayer order was GBRG and white level 1023.
- S-Log3 and HLG convert one 2 × 2 Bayer cell to one RGB pixel. The compute shader subtracts black levels, applies white-balance gains and the latest available camera colour transform, converts linear RGB to the selected gamut, applies the selected transfer function and packs 4:2:0 P010 for HEVC Main 10. The encoder does not retain the original Bayer data. The current pipeline omits lens shading correction, highlight recovery and scene exposure calibration.
- HLG uses limited range and the HLG transfer tag. S-Log3 uses full range with selectable BT.2020 or BT.709 primaries. Match the filename suffix when assigning the input gamut. The Log and HLG tint control scales green gain during processing. Positive values reduce green. In post, override Android's generic SDR transfer tag with S-Log3. Do not select S-Gamut3.Cine. Check the result on a chart before using it on a shoot. Neither setting represents a Sony sensor calibration.
- The APK is debuggable. Debug tests use app-private disposable cache files. They bypass user-facing publication and the CSV report. Check those separately before release.
## Laptop capture and controls

Start the paired receiver as described in README. Its dashboard is served only to loopback. USB was tested on the physical phone. Wireless ADB can carry the same forward/reverse ports after Android pairing; its throughput is unqualified.

- The phone sends framed TR10 or TRB1 records, mono PCM audio, camera calibration JSON, per-frame CSV, and optional motion CSV. The receiving laptop applies a free-space reserve, validates frame dimensions, timestamps and CRC, and retains complete received frames in a .partial file if a connection ends. A final acknowledgment distinguishes confirmed completion from interruption. The phone does not store a Bayer clip when using the laptop destination.
- Full-sensor cinema-rate RAW exceeds the tested USB link. The transport measured about 36.6 MB/s. Quarter-resolution RAW10 at 24 fps and full-sensor RAW10 sampled at 2 fps both completed verified tests. The sampled mode intentionally selects frames on the sensor timeline; it is a low-frame-rate capture mode. The estimated drop counter refers to the selected destination cadence.
- The dashboard exposes the same settings command path as the GPUI app, manual ISO and shutter, recording controls, monitor LUT upload, live screen snapshots and tap-to-focus / focus lock. The test switched and restored all 39 mutable settings available on the tested device and switched both public cameras. Interactive Android file pickers remain device-side.
- Screen-off RAW capture is an explicit offscreen mode. It replaces the GPU viewfinder output with a drained YUV stream during the take, starts a camera/microphone foreground service and holds a partial wake lock. Stop via the dashboard or notification. Starting while the app is visible is required by Android. Background Activity pause has been tested. Full display lock and process death require separate validation.


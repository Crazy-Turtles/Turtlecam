# TurtleCam feature audit

The working tree adds Camera2 constrained high-speed Video, silent slow-motion playback, independent ISO and shutter priority, focus timing and spatial highlight recovery. See [tested combinations and limitations](ROADMAP_RUN.md).

See the [current controls](UI_GUIDE.md) and [UI qualification](UI_RESULTS.md). Earlier measurements describe the builds tested at the time.

The [tutorial comparison](TUTORIAL.md) covers the mode menu, Direct Log resolution, camera locks and monitoring. See [current qualification](PART_C.md) for the limits of testing.

The development branch adds a RAW-derived monitor during Main10 capture, LUT output settings, local take browsing, Bayer samples and interval capture. See CHANGES.md for limits and outstanding work.

GitHub publishes signed ARM64 releases. Hardware support and sustained performance vary by camera, resolution and frame rate. See [measurements](STATUS.md) and [operating instructions](FIELD_TEST.md).

| Requested control | Current implementation | Limits |
| --- | --- | --- |
| Settings | Full-screen General Settings and individual camera panels | Available choices depend on lens and capture mode |
| Viewfinder | Sensor-driven UI rotation, crop-preserving axis correction and viewfinder rotation override | Verify physical motion on front and rear cameras. Rotation also changes file orientation hints |
| Camera selection | Camera2 IDs, rear first, persisted selection | Physical lenses hidden by a vendor may be unavailable |
| Zoom | Camera2 zoom ratios in 0.1× increments with 1× RAW lock | Availability depends on lens and capture mode |
| Grid | Thirds, center and quarters under Monitoring | Preview only |
| LUTs | Warm print shader and custom 3D .cube up to 65, standalone 1D .cube, horizontal PNG strip and Hald PNG | Monitor LUT works alongside exposure assist. Experimental recording LUT for RAW-derived video |
| Camera RAW | Burst with attempted DNG and continuous TR01 or TR10 | Full-resolution throughput can exceed storage speed |
| RAW resolution | Full or half dimensions, plus quarter on compatible packed RAW10 streams. Direct Log offers HD, half sensor, supported 3840-wide crops and native output where available | Binning loses spatial detail. Check [device measurements](STATUS.md) before selecting UHD |
| Compression | Packed RAW10, selectable lossless TRB1 bit packing, and HEVC | Compression ratio depends on signal values. Frame-level fallback to packed data. Throughput under qualification |
| Transfer and gamut | [21 transfer functions and 14 gamuts](COLOR.md), including PQ, S-Gamut3 and S-Gamut3.Cine | HLG and PQ use BT.2020. S-Log3 needs manual transfer assignment in post |
| Bitrate | 8 to 400 Mb/s targets, including 120, 150, 200, 250, 300 and 400 | Actual VBR rate depends on scene and codec. The highest options are unqualified |
| Overload | Stop and save, warn, or reduce RAW10 scale or Direct Log resolution for the next take when available | A full writer queue, severe thermal status or storage threshold stops a RAW take regardless of gap preference |
| Motion | Gyroscope, accelerometer and gravity CSV with take name | Downloads media sidecar. No stabilization or external timecode sync |
| Tint | Preview tint and independent green adjustment for S-Log3 and HLG | Native Bayer samples stay unchanged |
| Edge enhancement | Camera2 edge modes on processed video. Direct Log has independent Detail and pre-curve noise reduction | Both leave Bayer files unchanged |
| Free space | Configurable reserve from 256 MiB to 8 GiB presets and a custom MiB field, remaining-time estimate | Best effort. Filesystem failures and other apps can still consume space |
| Display | General Settings → Recording → Background recording keeps the live view while visible and drains the camera stream after Home or lock. Dim separately blanks the view until tapped | Start in the foreground. Android may interrupt capture if permissions change or the process is killed |
| Focus | Tap-to-focus, focus lock, continuous AF and manual diopter presets | Actual rear camera AF and remote lock tested. Tap gesture requires on-device touch validation |
| Audio | 48 kHz stereo with mono fallback, WAV alongside continuous Bayer or AAC in video. Digital gain and colored peak meters | No headphone monitoring. Device-specific latency, interruption and long-run drift need qualification |
| Metadata | Shot CSV with static CFA, black/white levels, color transforms, orientation, dynamic black/white levels and rolling shutter skew; lens shading when available, crop origin and optional motion CSV and GCSV | Missing results leave empty fields. No external timecode |
| Watchdog | Separate phone process with flash, vibration and notification settings. Paired laptop heartbeat and audible alert | The camera may block torch requests. A system-wide app stop ends both phone processes |
| Remote | Paired laptop dashboard and RAW receiver over ADB forward/reverse | Live uncompressed monitor stream, direct camera commands, RAW/WAV and metadata. No synchronized multicamera. Wi-Fi ADB link needs separate qualification |
| Processing | CRC checking, recovery and unpacked Bayer export on desktop | No complete grading/render application, cloud media manager or calibrated camera profile |

## Release tests still needed

1. Confirm movement, orientation, focus and framing on both cameras. Check preview and saved media with rotation override disabled.
2. Use a known neutral and colour chart under controlled light. Measure RGB and chroma patches, clipping, lens shading, transfer and white balance. The synthetic neutral ramp checks signal math only.
3. Film claps or a synchronized light and audio source at the beginning and end of long takes. Compare events on the decoded timeline. A clock timestamp and a digital impulse do not measure sensor exposure or acoustic latency.
4. Repeat long recordings with ordinary controls and MediaStore destinations. Test microphone interruption, phone calls, low space, thermal shutdown, backgrounding and disconnect. Verify the last intact frame, pending file cleanup and sidecar consistency.
5. Produce a non-debuggable release build with test triggers removed, signing configuration, documented recovery and an explicit matrix of qualified camera, codec, frame rate and duration combinations.

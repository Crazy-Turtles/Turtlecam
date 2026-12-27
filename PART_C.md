# TurtleCam qualification

The phone results come from one Android device. The debug build records qualification footage in app storage and decodes it there. No chart was available for measuring color accuracy. This is a development build.

## Evidence

- [Profile measurements](PHONE_RESULTS.csv) include earlier builds. Take numbers 1–4 predate the tutorial changes. Take 11 uses a Sony 3840 × 1616 crop. Take 12 covers the 11 default sensor paths before the separate ordinary video clock fix. The "off" column means the app's offscreen target was selected with the display awake. It does not mean the phone was locked.
- The CSV pass criterion checks duration, counts, reported losses, per-second rendering activity, and for HEVC, decoded samples 1, 2 and 100 plus presence of audio timing and maximum frame gap. Preview draws and uploads indicate activity. They do not prove subject motion or identical framing. A target bitrate does not establish a measured bitrate. RAW entries have no encoded bitrate.
- [Camera controls](TUTORIAL.md) describe the differences from the reference video.

| Check | Result | Evidence |
|---|---|---|
| C1–2 core and Android packaging | Pass on development keys | 14 Rust tests including refused_start_returns_to_ready, strict Clippy for all core targets, five Python tests, arm64 debug and release APKs. Release signing used the development key. |
| C3 layout, LUT, export | Pass for tested vectors | Java host harness ran identity, interpolation, invalid tables, domains and ramps. Python checked gamut red columns and neutral sums plus a synthetic packed DNG round trip. Phone checked nine neutral P010 charts. Independent vendor calibration, full gamut sweeps and chart-based validation not run. |
| C4 10-second default recordings | Pass on this phone | All 11 paths captured and decoded 241 frames at 24 fps with 0 reported drops. Maximum HEVC timestamp gap 44,989 µs. AAC end deltas 6,389–7,723 µs. |
| C5 Sony center crop | Pass for encode/decode, bitrate target not reached | 3840 × 1616, HEVC Main10, 241 frames, 46,756 µs maximum gap, 94.45 Mb/s measured at 160 requested. No physical color calibration. |
| C5 framing and optics | Not run | No hidden physical IDs exposed. Lens switches exercise public IDs. No calibrated comparison of framing, LUT and monitor. |
| C6 earlier long pairs | Failed on some profiles | Earlier 16-bit recording exhausted the writer queue at 1412 and 368 frames. Earlier HLG runs had 125, 50 and 6 missed frames before a clean repeat. |
| Physical UI and clap | Not run | Both input tap and Android Instrumentation.sendPointerSync returned SecurityException requiring INJECT_EVENTS. Button trials use separate evidence from command trials. No physical clap recorded or played back. |
| Environmental failures | Not run | No deliberate overheating, full disk, phone call, mic removal, power interruption, lock-screen notification test or three 30-minute runs per profile. A full-size 16-bit 30-minute take alone needs about 1.09 TB at 24 fps. |
| Refusals | Partial | Engine regression passed. The four thermal, codec, clock and reserve refusal conditions have not all been forced on hardware. Eight-second recovery stack capture was not exercised. |

## Selected log lines

```
test tests::refused_start_returns_to_ready ... ok
test result: ok. 14 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s
12-27 20:14:14.622 22467 12197 I TurtleCam: Preview/s camera=24 uploads=24 savedTotal=236 draws=47 screenOff=false
12-27 20:14:14.965 22467 12197 I TurtleCam: Qualification drops=0 peak=0 warning=
12-27 20:14:21.173 22467 12521 I TurtleCam: AV check firstUs=0 decodedSamples=482304 videoUs=10040277 endDeltaUs=7723
12-27 20:14:21.174 22467 12521 I TurtleCam: Decoded frames=241 maxGapUs=46756 payloadMbps=94.44777450190323 lastUs=9998400 min=90 max=612 lowBits=15
12-27 20:22:35.530 12433 17672 E TurtleCam: java.io.IOException: Empty video
12-27 20:22:57.189 13738 18061 E TurtleCam: java.io.IOException: Incompatible audio clock
12-27 20:24:11.541 18267 19326 I TurtleCam: Audio samples=9999 packets=10 clockDriftSamples=95
12-27 20:24:11.550 18267 19326 I TurtleCam: Ordinary frames=5 durationUs=166644
```

The two ordinary-video failures preceded the timestamp correction. Camera2 now supplies sensor timestamps to the video surface. Stop waits up to two seconds for four encoded frames. Cancelling an empty Log take closes the encoder without trying to finalize a nonexistent track.

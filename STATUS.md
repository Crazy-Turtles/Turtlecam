# TurtleCam 0.1.1 qualification

## Host and packaging

Both ARM64 builds compiled. The Rust core passed 15 tests and strict Clippy. Two standalone Rust UI tests, five Python color, transport and export tests, and the Java ProfileTest passed. The Python matrix checks cover neutral preservation and the red column. ProfileTest includes separate Sony filenames and the new transfer defaults.

The GitHub APK passed apksigner v3 verification and zipalign -P 16. Both libraries have 0x4000 LOAD alignment. The phone used an optimized APK signed with the local development key to preserve the installed app's data. Its non-signature payload matched the GitHub APK byte for byte.

## Phone tests on Android 15, Snapdragon SM8475

**Interrupted join, debug build.** The first VBR trial produced only one part and did not exercise joining. The CBR trial used the debug 16 MiB threshold. ADB force-stopped TurtleCam after the first part was written during an 11-part join. After relaunch, command 6304 invoked the same retry action as General Settings. The service removed pending output 1000062453, then journaled 1000062454. It verified 310 video samples and 485 audio samples, reported Video joined and left the journal empty.

**Color chart, debug build.** All 21 GPU P010 neutral-ramp checks passed for black, 18% and unity, including luma rows and chroma neutrality. The subsequent 2048 × 1536 HLG take finalized 241 of 241 expected frames. These tests check signal values and layout, not physical color calibration.

**Foreground Direct Log, optimized build.** Commands came from the paired laptop. All ten runs had zero counted timestamp gaps, duplicates, rejected submissions and missing metadata events. Sensor, submitted and muxed totals agreed. The last trial had one extra acquired image. Its cause is unresolved.

| Transfer and space | Resolution | Muxed frames |
| --- | --- | ---: |
| S-Log3 / Sony S-Gamut3 | 3840 × 2160 | 301 |
| ARRI LogC3 / AWG3 | 3840 × 2160 | 301 |
| V-Log / V-Gamut | 1920 × 1080 | 95 |
| Log3G10 / REDWideGamutRGB | 1920 × 1080 | 96 |
| F-Log / BT.2020 | 1920 × 1080 | 95 |
| F-Log2 / BT.2020 | 1920 × 1080 | 96 |
| Canon Log 2 / Cinema Gamut | 1920 × 1080 | 95 |
| Canon Log 3 / Cinema Gamut | 1920 × 1080 | 94 |
| Film Gen 5 / Blackmagic Wide Gamut | 1920 × 1080 | 94 |
| Gamma 2.6 / P3 D65 | 1920 × 1080 | 93 |

Thermal status was 0 at the final check. Original camera selections were restored. The counts come from capture telemetry. No independent decoding of the ten release clips, visual grading in Resolve, calibrated target measurements, physical sync checks, long takes, repeated Home transitions or cross-device qualification were performed for this version. The interrupted join used the debug segment threshold and was not repeated at production segment size.

[Previous measurements](UI_RESULTS.md) · [Archived pre-0.1.1 ledger](https://github.com/Crazy-Turtles/Turtlecam/blob/ef06fdeb7f3689c4eef5ac7bbb10e2737911a603/STATUS.md)

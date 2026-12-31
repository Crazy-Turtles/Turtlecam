# TurtleCam UI guide

Key 86 selects silent playback cadence in Video. Zero preserves real time. Key 87 selects eased pull duration in milliseconds, with zero retaining four frames. Key 88 sets the autofocus deadline in milliseconds. Commands 100001 and 200000 release ISO and shutter respectively. Command 100000 releases both. Snapshot row −16 reports Monitor (0), fresh RAW Output (1), delayed (2) or ISP fallback (3).

## Source map

| Path | Responsibility |
|---|---|
| mobile/src/lib.rs | Android registration, Java calls, change polling and GPUI startup |
| mobile/src/ui/mod.rs | Deck composition, open panel, focus marker, debug UI checks |
| mobile/src/ui/theme.rs | Color tokens, type sizes, target size, panel width and spacing |
| mobile/src/ui/state.rs | Snapshot decoding, measured values and lens labels |
| mobile/src/ui/settings.rs | Setting enum, stable keys, value formatting and availability rules |
| mobile/src/ui/panels/ | Ordered lists per panel. Register new panels in mod.rs |
| mobile/src/ui/widgets.rs | Buttons, icons, option list, ruler, popups and actions |
| mobile/src/ui/top_bar.rs and bottom_bar.rs | Entry points into settings groups |
| mobile/src/ui/record.rs, overlays.rs and mode_menu.rs | Record button, timer, audio and clipping, mode picker |
| android/Profile.java and Controls.java | Profile migration, preferences and lens capabilities |
| android/Capture.java | Session requests, command handling, exposure hold and snapshots |
| android/RawEncoder.java and GpuPreview.java | Linear sensor flags and preview compositing |

## Adding a setting

1. Allocate a stable integer key. Update the bounds in Capture.exchange, RemoteLink, Snapshot, TITLES and remote_capture.py. Do not reuse retired keys. Keep each choice list below 100 entries.
2. Advertise the actual values with Controls.add after checking the current lens. Handle the value in the camera request, shader, encoder or an actual app action. Guard unsupported combinations in Java. Avoid changing a live recording session.
3. Add a Setting variant, ALL entry, title, display label and panel mapping. Add a reason to enabled for every unavailable case. Include it in the appropriate panels file even on unsupported devices.
4. Update host tests and exercise the effect in the viewfinder or recorded media. Recheck launch persistence, lens changes and active capture.

To move a row, edit the old and new panel lists plus Setting::panel. To move a shortcut, edit the matching bar. Change colors and dimensions in theme.rs. Record geometry is also used by the debug button check. Controls use a minimum 48-unit target. Panels overlay the viewfinder. General Settings alone covers the full window.

## Android bridge

Java returns a semicolon-separated snapshot. The first 20 fields in order are status, ISO, shutter µs, manual ISO, manual shutter µs, ISO min/max, shutter min/max, RAW frames, burst count, result, free minutes, audio peak, warning, elapsed seconds, remaining seconds, missed frames, AF state and measured bitrate. Status stores the phase in its low byte and a sequence number above it. A new sequence can repeat Ready after a refused start.

Following rows contain key, current value and advertised values separated by commas. Selecting an option sends key × 100 plus its original zero-based index. Sorting labels must preserve indices. ISO and shutter use 100000 + ISO and 200000 + µs. 100000 restores auto. Command 1 starts the selected mode. Commands 2 and 9 stop ordinary and sensor capture. Command 13 selects the Sony preset in Direct Log.

Key 72 stores mode, 73 transfer and 74 clipping. Key 44 now selects only unpacked or packed RAW. Profile.output derives the legacy encoder mode. Key 66 controls rate for both encoders. Key 0 carries estimated MB/s. Negative rows carry sensor dimensions (−1), video aspect (−2), custom LUT availability (−3), measured sensor fps × 10, clipped permille, sensor flag and exposure hold (−4), debug UI check sequence (−5), then lens focal length × 100 and facing (−100 minus camera index).

The debug UI check opens panels 1–18 in Panel order. Target 0 closes them. Target 19 sends a down/up pair to the record control inside GPUI. This does not test physical touch hardware. Target 20 arms on-device decoding and chroma sampling for the next local S-Log3 file. Release builds reject checks. The sensor percentage is a spatial sample. Preview-only percentages use a small display sample. Neither overlay enters the recording.

Snapshot row −6 signals 25 fps conversion from a 30 fps sensor. Key 71 values 720 and 1080 use 16:9 HD output. Existing larger values retain 3840-wide framing. Key 37 keeps its stable option order and defaults to Continue and warn when no preference exists.

## Sliders

The camera panels put ISO, shutter, focus and Kelvin tracks inline. Other numeric rows open a track above their choices. See mobile/src/ui/slider.rs for gesture handling, supported keys and value mapping. ISO and shutter use a logarithmic scale with unit increments on the minus and plus buttons. Other tracks snap to the nearest value advertised by the lens or encoder, using the original option index. Auto resets ISO and shutter together. Kelvin and focus have their own Auto states.

For a new slider, add its numeric setting key to slider::supported. Exclude action entries and special values. Java choice indices must fit in two digits. Track and thumb geometry live in theme.rs. In the debug build UI_CHECK 21 simulates an ISO drag after opening panel 13.

## Rotation and input

The activity requests fullSensor while idle and LOCKED in capture phases 2, 3, 4 and 8. The display listener updates the viewfinder rotation. GPUI uses two rows below 680 logical pixels wide. Key 52 enables background capture for the current launch. Key 75 enables the phone watchdog. Keys 77–82 select patterns by event, followed by vibration (83) and notification (84). Only video modes use these rows.

Key 76 is a three-choice Direct Log control. Values 0, 50 and 100 mean Off, Low and High. The live audio poll (−16) packs 15-bit left and right amplitudes at bits 0 and 15 and the stereo flag at bit 30. The original snapshot amplitude remains available to older laptop clients.

GPUI must claim TouchDragEvent at Started with prevent_default inside the visible slider bounds. The control tracks the gesture from its initial hit until release or cancellation. Scroll input outside the track stays with the list. Debug UI_CHECK 21 sends GPUI touch events on the ISO track. UI_CHECK 22 simulates an upward swipe in General Settings.


## Experimental Direct Log controls

Keys 89–103 cover table sampling, gyro EIS, strength, margin, smoothing, pan, rolling shutter, temporal filtering, EI, grey, breathing crop, horizon, preview cadence, encoder input and precision in that order. Source status 4 indicates an imported EGL image and 5 indicates the FP16 variant. Both are SDR. Commands 6307 and 6308 open the LUT library and lens correction editor. See [current measurements](ROADMAP_RUN.md#second-local-build).

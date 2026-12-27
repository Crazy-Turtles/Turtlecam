# Shooting with the tutorial

Reference: the supplied local copy of [Your Android Shoots Better Video Than An iPhone](https://www.youtube.com/watch?v=9vAg1eBc4F4). The notes distinguish what the tutorial demonstrates from what TurtleCam can produce on this phone.

| Reference | TurtleCam workflow | Limits |
|---|---|---|
| 0:40–1:40 | Choose RAW for a Bayer file or Direct Log to process the sensor stream and encode HEVC. | A physical neutral-density filter controls incident light. Software cannot reproduce that optical effect at a fixed shutter speed. |
| 1:40–2:10 | Choose Mode at bottom left and Lens in the bottom bar. Turn on optical stabilization where available. | Android decides which camera IDs and stabilization modes are available. |
| 2:10–2:30 | Direct Log resolution offers a centered 3840-wide crop at 2160, 2072, 1920, 1632, 1616 or 1600 lines where supported. The tutorial uses 1616. | Cropping narrows the field of view. The camera feed while idle can show more than the recorded frame. Monitor framing during recording. |
| 2:30–3:20 | Set FPS, then select 1/48 at 24 fps or 1/50 at 25 fps. Use ISO and adjust the external ND for exposure. | Frame rates depend on Camera2. Unsupported rates are not forced. |
| 3:20–4:20 | In Direct Log, the Color panel’s Sony S-Log3 preset selects S-Gamut3.Cine and S-Log3. Direct Log uses HEVC Main10. Choose Monitor only under LUT to avoid baking. Use the top bar for bitrate, gamut, LUT and clipping. A keyframe interval of 0 requests one second. | A bitrate request is a target. No ProRes, Canon Log 3, Samsung Log or F-Log encoder profile. Apple Log is separate from the codec. The preview LUT may still be enabled. |
| 4:20–5:45 | Choose Thirds for a 3 × 3 grid. Camera settings offer exposure, white balance and focus locks on supported lenses. Set manual Kelvin or autofocus from the bottom controls. Clipping colors bright channels orange and dark luma blue. | These are display-signal warnings. Check the Bayer readout for sensor clipping. Focus hold needs a reported distance. |
| 5:45–7:00 | The monitor updates from the encoder during capture and falls back to the camera when frames expire. | No separate pre-record sensor render switch. |
| 7:00–10:36 | For an unbaked Sony capture, use the actual recording gamut and transfer in Resolve. In a Color Space Transform node choose Sony S-Gamut3.Cine and S-Log3, then Rec.709 primaries and Cineon Film Log. The tutorial uses a second node with Resolve’s Kodak 2383 D60 film look. | This is an external grading workflow. No bundled Resolve LUT or node editor. A baked clip needs its actual output profile. |

The controls follow the walkthrough's arrangement with a single record button and floating panels. No claim of identical rendering or chart calibration.

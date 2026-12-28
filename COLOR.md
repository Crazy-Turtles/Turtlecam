# Color setup for DaVinci Resolve

In **Direct Log Video**, choose **Transfer Function** first. That selects a suggested **Color Space**. Override the space afterward where available. To record the non-Cine Sony combination, select **S-Log3** and then **Sony S-Gamut3**. The Sony shortcut selects Cine. The two sets of primaries differ.

For an unbaked clip, use the actual pair in the filename. In a color-managed Resolve project, assign the clip input space. In an unmanaged project, set the input color space and gamma separately in a Color Space Transform node. Choose your timeline or display as the output. Avoid applying the same conversion twice. See the [Resolve colorist guide](https://documents.blackmagicdesign.com/UserManuals/DaVinci-Resolve-20-Colorist-Guide.pdf). Resolve versions differ in available transforms.

| Transfer | Suggested primaries | Notes |
| --- | --- | --- |
| Sony S-Log3 | S-Gamut3.Cine | Also supports S-Gamut3 and BT.709 |
| ARRI LogC3 | ARRI Wide Gamut 3 | EI 800 curve, independent of phone ISO |
| ARRI LogC4 | ARRI Wide Gamut 4 | Scene-linear input |
| Panasonic V-Log | Panasonic V-Gamut | |
| RED Log3G10 | REDWideGamutRGB | |
| Fujifilm F-Log and F-Log2 | BT.2020 | F-Gamut shares these primaries |
| Canon Log 2 and Log 3 | Canon Cinema Gamut | Reflectance input |
| Blackmagic Film Gen 5 | Blackmagic Wide Gamut | |
| DaVinci Intermediate | DaVinci Wide Gamut | |
| ACEScct | ACES AP1 | |
| Apple Log | BT.2020 | |
| HLG and PQ | BT.2020 | Fixed primaries. PQ maps linear 1 to 1,000 nits |
| Rec.709 | BT.709 | Fixed primaries |
| Linear | BT.2020 | |
| sRGB and Gamma 2.4 | BT.709 | |
| Gamma 2.2 | Adobe RGB primaries | Simple power curve |
| Gamma 2.6 | P3 D65 | D65 white point |

**Interpretation limits.** The app transforms developed phone RGB. Choosing a camera encoding does not reproduce that manufacturer's sensor, calibration or dynamic range. Negative linear channels are clipped. Log outputs use full-range HEVC with a BT.709 or BT.2020 YUV matrix. Generic Android color tags cannot describe all log profiles. Check levels before grading. With a baked LUT use the selected LUT output instead. A monitoring-only LUT leaves file values unchanged.

## Implementation references

The GPU multiplies linear BT.709 by a column-major matrix. New D65 matrices use the destination RGB-to-XYZ inverse times the source RGB-to-XYZ matrix. Fujifilm and Panasonic curves use scene reflectance. Canon inputs are divided by 0.9 and the Canon Log 2 normalized result is mapped to code values 64–940.

- [Sony S-Gamut3 and Cine primaries](https://pro.sony/s3/cms-static-content/uploadfile/06/1237494271406.pdf)
- [ARRI LogC3](https://www.arri.com/resource/blob/31918/66f56e6abb6e5b6553929edf9aa7483e/2017-03-alexa-logc-curve-in-vfx-data.pdf) and [LogC4](https://www.arri.com/resource/blob/278790/f3318e8c9c65617d8c5ca3f8b3e32051/2023-05-arri-logc4-specification-data.pdf)
- [Panasonic V-Log and V-Gamut](https://content.connect.panasonic.com/jp-ja/fai/file/73781) and [RED Log3G10 and primaries](https://docs.red.com/955-0187/PDF/915-0187%20Rev-C%20%20%20RED%20OPS%2C%20White%20Paper%20on%20REDWideGamutRGB%20and%20Log3G10.pdf)
- [Fujifilm F-Log](https://dl.fujifilm-x.com/technical-data/F-Log_DataSheet_E_Ver.1.2.pdf) and [F-Log2](https://dl.fujifilm-x.com/support/lut/F-Log2_DataSheet_J_Ver.1.0.pdf)
- Colour Science references for [Canon transfer functions](https://colour.readthedocs.io/en/latest/_modules/colour/models/rgb/transfer_functions/canon.html), [Cinema Gamut](https://colour.readthedocs.io/en/v0.3.8/colour.models.rgb.dataset.cinema_gamut.html), [Blackmagic Film Gen 5](https://colour.readthedocs.io/en/latest/_modules/colour/models/rgb/transfer_functions/blackmagic_design.html) and [Blackmagic Wide Gamut](https://colour.readthedocs.io/en/master/generated/colour.models.RGB_COLOURSPACE_BLACKMAGIC_WIDE_GAMUT.html).

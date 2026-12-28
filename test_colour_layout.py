import re
import struct
import tempfile
import unittest
from pathlib import Path

from traw_to_dng import write_dng


class ColourLayout(unittest.TestCase):
    def test_matrix_neutral_and_primaries(self):
        source = Path("android/RawEncoder.java").read_text(encoding="utf-8")
        table = source.split("GAMUTS={", 1)[1].split("};", 1)[0]
        rows = re.findall(r"\{([^}]+)}", table)
        red_columns = [
            (.627404, .069097, .016391), (1, 0, 0),
            (.645679, .087530, .036957), (.631321, .036820, .017370),
            (.613097, .070194, .020616), (.562767, .077755, .064669),
            (.565837, .088626, .017750), (.822462, .033194, .017083),
            (.715126, 0, 0),
            (0.5660491, 0.0769614, 0.0223509),
            (0.5851961, 0.0785886, 0.0227942),
            (0.5419462, 0.0769893, 0.0588723),
            (0.5561575, 0.0824133, 0.0331045),
            (0.6549036, 0.0488878, 0.0355545),
        ]
        self.assertEqual(len(rows), len(red_columns))
        for row, red in zip(rows, red_columns):
            matrix = [float(v.strip().rstrip("f")) for v in row.split(",")]
            for i, reference in enumerate(red):
                self.assertAlmostEqual(matrix[i], reference, delta=.00002)
                self.assertAlmostEqual(sum(matrix[i::3]), 1, delta=.00002)

    def test_centre_crop_bayer_round_trip(self):
        row = dict(cfa=0, white_level=1023, black_level="64 65 66 67",
                   color_transform1="1/1 0/1 0/1 0/1 1/1 0/1 0/1 0/1 1/1",
                   illuminant1=21, red_gain=2, green_even_gain=1,
                   green_odd_gain=1, blue_gain=1.5, orientation=0)
        with tempfile.TemporaryDirectory() as directory:
            for scale in (1, 2, 4):
                for height in (96, 72, 48):
                    top = (96-height)//2
                    pixels = b"".join(struct.pack("<H", (x+y*7)%1024)
                                      for y in range(top, top+height, scale*2)
                                      for dy in range(2)
                                      for col in range(0,128,scale*2)
                                      for x in (col+dy*7, col+dy*7+1))
                    path = Path(directory)/f"{scale}-{height}.dng"
                    write_dng(path, 128//scale, height//scale, pixels, row)
                    result = path.read_bytes()
                    count, = struct.unpack_from("<H", result, 8)
                    tags = {}
                    for i in range(count):
                        tag, kind, n, value = struct.unpack_from("<HHII", result, 10+12*i)
                        tags[tag] = value
                    self.assertEqual((tags[256], tags[257]), (128//scale, height//scale))
                    self.assertEqual(result[tags[273]:], pixels)

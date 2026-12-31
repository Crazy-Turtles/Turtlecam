import tempfile
import unittest
from pathlib import Path
import studio


class StudioTest(unittest.TestCase):
    def test_dng_rational_limits(self):
        from traw_to_dng import pack_tag
        for kind,low,high in [(5,0,2**32-1),(10,-2**31,2**31-1)]:
            self.assertEqual(len(pack_tag(kind,[low,high])[0]),16)
            for value in (low-1,high+1):
                with self.assertRaisesRegex(ValueError,"TIFF field"):
                    pack_tag(kind,[value])

    def test_resume(self):
        with tempfile.TemporaryDirectory() as work:
            src=Path(work)/"a.traw"
            dst=Path(work)/"out.traw"
            src.write_bytes(b"sensor"*1024)
            part=dst.with_name(dst.name+".partial")
            part.write_bytes(b"sens")
            studio.copy_resume(src,dst)
            self.assertEqual(src.read_bytes(),dst.read_bytes())
            with self.assertRaises(FileExistsError):
                studio.copy_resume(src,dst)
            (Path(work)/"other.partial").write_bytes(b"bad")
            with self.assertRaises(ValueError):
                studio.copy_resume(src,Path(work)/"other")

    def test_catalogue(self):
        with tempfile.TemporaryDirectory() as work:
            p=Path(work)/"a.traw"
            p.write_bytes(b"sample")
            p.with_suffix(".csv").write_text("sensor_timestamp_ns,frame,estimated_missed_total\n1000,1,0\n1000001000,2,2\n")
            row=next(studio.catalogue(Path(work)))
            self.assertEqual((row["frames"],row["seconds"],row["dropped"]),(2,1,"2"))

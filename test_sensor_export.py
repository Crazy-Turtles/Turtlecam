"""Round-trip a synthetic centre crop through the Rust reader and DNG writer."""
import base64
import csv
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib

from traw_to_dng import gain_opcodes


class SensorExport(unittest.TestCase):
    def test_raw10_crc_and_dng_gain_map(self):
        w,h=128,72
        rows,cols=3,4
        gains=struct.pack(">II",rows,cols)+struct.pack(">4f",1,1.25,1.5,2)*rows*cols
        matrix="1/1 0/1 0/1 0/1 1/1 0/1 0/1 0/1 1/1"
        row=dict(frame=1,sensor_timestamp_ns=12345,cfa=0,white_level=1023,
                 black_level="64 65 66 67",color_transform1=matrix,
                 illuminant1=21,red_gain=2,green_even_gain=1,green_odd_gain=1,
                 blue_gain=1.5,orientation=0,sensor_height=96,crop_top=12,
                 crop_left=0,shading_be=base64.b64encode(gains).decode())
        values=[(i*7+11)%1024 for i in range(w*h)]
        packed=bytearray(struct.pack("<4sIIQ",b"TR10",w,h,12345))
        for i in range(0,len(values),4):
            packed.extend(v>>2 for v in values[i:i+4])
            packed.append(sum((v&3)<<(2*j) for j,v in enumerate(values[i:i+4])))
        packed.extend(struct.pack("<I",zlib.crc32(packed)))
        with tempfile.TemporaryDirectory() as folder:
            take=Path(folder)/"chart.traw"
            take.write_bytes(packed)
            with take.with_suffix(".csv").open("w",newline="") as report:
                writer=csv.DictWriter(report,row.keys())
                writer.writeheader()
                writer.writerow(row)
            dest=Path(folder)/"sequence"
            subprocess.run([sys.executable,"traw_to_dng.py",str(take),str(dest)],check=True)
            data=next(dest.glob("*.dng")).read_bytes()
            count,=struct.unpack_from("<H",data,8)
            tags={}
            for i in range(count):
                key,kind,length,offset=struct.unpack_from("<HHII",data,10+12*i)
                tags[key]=(kind,length,offset)
            self.assertEqual(struct.unpack_from(f"<{w*h}H",data,tags[273][2]),tuple(values))
            kind,n,offset=tags[51009]
            self.assertEqual(kind,7)
            payload=data[offset:offset+n]
            self.assertEqual(struct.unpack_from(">I",payload)[0],4)
            pos=4
            for phase in range(4):
                opcode,version,flags,length=struct.unpack_from(">4I",payload,pos)
                self.assertEqual(opcode,9)
                args=struct.unpack_from(">10I4dI",payload,pos+16)
                self.assertEqual(args[:4],(phase//2,phase%2,h,w))
                self.assertAlmostEqual(args[12],-12/72)
                self.assertAlmostEqual(struct.unpack_from(">f",payload,pos+16+76)[0],(1,1.25,1.5,2)[phase])
                pos+=16+length
            self.assertEqual(pos,n)
            for bad in (b"bad",gains[:-1],gains[:8]+struct.pack(">4f",1,float("nan"),1,1)*rows*cols):
                with self.assertRaises(ValueError):
                    gain_opcodes(dict(row,shading_be=base64.b64encode(bad)),w,h)

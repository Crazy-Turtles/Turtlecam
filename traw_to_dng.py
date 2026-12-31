"""Export verified TurtleCam Bayer frames as uncompressed DNG still sequences."""
import argparse
import csv
import base64
import math
from fractions import Fraction
from pathlib import Path
import re
import struct
import subprocess
import zlib

ROOT=Path(__file__).resolve().parent
CFA={0:(0,1,1,2),1:(1,0,2,1),2:(1,2,0,1),3:(2,1,1,0)}
ORIENTATION={0:1,90:6,180:3,270:8}

def rational(value):
    return Fraction(str(value)).limit_denominator(1000000)

def matrix(value):
    terms=re.findall(r"-?\d+/\d+",value or "")
    if len(terms)!=9:return None
    return [Fraction(t) for t in terms]

def levels(value):
    return [rational(v) for v in re.findall(r"-?\d+(?:\.\d+)?",value or "")]

def pack_tag(kind,values):
    if kind in (1,7):return bytes(values),len(values)
    if kind==2:
        encoded=values.encode("ascii","replace")+b"\x00"
        return encoded,len(encoded)
    if kind in (3,4):
        return struct.pack("<"+("H" if kind==3 else "I")*len(values),*values),len(values)
    if kind in (5,10):
        data=bytearray()
        for value in values:
            f=rational(value)
            lower,upper=(-(1<<31),(1<<31)-1) if kind==10 else (0,(1<<32)-1)
            if not lower<=f.numerator<=upper or f.denominator>upper:
                raise ValueError(f"DNG rational {f} cannot fit TIFF field type {kind}")
            data.extend(struct.pack("<ii" if kind==10 else "<II",f.numerator,f.denominator))
        return bytes(data),len(values)
    raise ValueError(f"Unknown TIFF representation {kind}")

def gain_opcodes(row, width, height):
    """DNG OpcodeList2 GainMap for each Bayer phase, in active-image coordinates."""
    payload = base64.b64decode(row["shading_be"], validate=True)
    if len(payload)<8:raise ValueError("Incomplete gain map header")
    rows, cols = struct.unpack_from(">II", payload)
    if not (2 <= rows <= 512 and 2 <= cols <= 512 and len(payload) == 8 + 16*rows*cols):
        raise ValueError("Invalid shading dimensions")
    sensor_height = int(row.get("sensor_height") or height)
    top = int(row.get("crop_top") or 0)
    if top < 0 or top % 2 or 2*top >= sensor_height:
        raise ValueError("Invalid centred crop")
    span = sensor_height-2*top
    phases = ((0,1,2,3),(1,0,3,2),(2,3,0,1),(3,2,1,0))[int(row["cfa"])]
    result = bytearray(struct.pack(">I", 4))
    for phase, channel in enumerate(phases):
        gains = [item[channel] for item in struct.iter_unpack(">4f", payload[8:])]
        if not all(math.isfinite(g) and g > 0 for g in gains):
            raise ValueError("Invalid shading gain")
        block = struct.pack(">10I4dI", phase//2, phase%2, height, width, 0, 1, 2, 2,
                            rows, cols, sensor_height/span/(rows-1), 1/(cols-1),
                            -top/span, 0, 1)
        block += struct.pack(f">{len(gains)}f", *gains)
        result.extend(struct.pack(">4I", 9, 0x01030000, 1, len(block)))
        result.extend(block)
    return result


def dcp_matrices(path):
    """Read a single RGB matrix profile, leaving optional looks and curves out."""
    if path.stat().st_size>32*1024*1024:
        raise ValueError("DCP exceeds 32 MiB")
    data=path.read_bytes()
    if len(data)<10 or data[:2] not in (b"II",b"MM"):
        raise ValueError("Invalid DCP header")
    order="<" if data[:2]==b"II" else ">"
    def field(fmt,offset):
        if offset<0 or offset+struct.calcsize(order+fmt)>len(data):
            raise ValueError("Truncated DCP")
        return struct.unpack_from(order+fmt,data,offset)
    magic,start=field("HI",2)
    if magic not in (0x4352,42) or start<8:
        raise ValueError("Expected a TIFF camera profile")
    count,=field("H",start)
    tags={}
    for index in range(count):
        entry=start+2+12*index
        tag,kind,n,offset=field("HHII",entry)
        if tag in tags:
            raise ValueError("Duplicate calibration tag")
        if tag in (50778,50779):
            if kind!=3 or n!=1:
                raise ValueError("Invalid DCP illuminant")
            tags[tag]=(3,field("H",entry+8))
        elif tag in (50721,50722,50964,50965):
            if kind!=10 or n!=9:
                raise ValueError("Expected RGB 3 by 3 DCP matrix")
            values=[]
            for k in range(9):
                a,b=field("ii",offset+8*k)
                if b<=0 or abs(a)>64*b:
                    raise ValueError("Invalid DCP coefficient")
                values.append(Fraction(a,b))
            a,b,c,d,e,f,g,h,i=values
            if abs(a*(e*i-f*h)-b*(d*i-f*g)+c*(d*h-e*g))<Fraction(1,1000000):
                raise ValueError("Singular DCP matrix")
            tags[tag]=(10,values)
    if not {50721,50778}<=tags.keys():
        raise ValueError("Missing primary DCP matrix or illuminant")
    if (50722 in tags)!=(50779 in tags) or (50965 in tags and 50722 not in tags):
        raise ValueError("Incomplete secondary illuminant")
    return tags


def write_dng(path,width,height,pixels,row,model="TurtleCam Android",illuminant_override=None,profile=None):
    if len(pixels)!=width*height*2:raise ValueError("Invalid Bayer data size")
    cfa=CFA[int(row["cfa"])]
    white=int(row["white_level"])
    black=levels(row["black_level"])
    try:
        dynamic=int(row.get("dynamic_white") or 0)
        levels4=levels(row.get("dynamic_black"))
        if len(levels4)==4 and 0<=min(levels4)<=max(levels4)<dynamic<=65535:
            white,black=dynamic,levels4
    except ValueError:
        pass
    if len(black)!=4 or min(black)<0 or not max(black)<white<=65535:raise ValueError("Invalid sensor levels")
    if row.get("stored_bits")=="10" and white>1023:
        black=[value*Fraction(1023,white) for value in black]
        white=1023
    cm=matrix(row["color_transform1"])
    if cm is None:raise ValueError("Missing camera color matrix")
    illuminant=row.get("illuminant1")
    if illuminant in (None,"","null"):illuminant=illuminant_override
    if illuminant is None:raise ValueError("Missing reference illuminant; use a new shot report or supply measured --illuminant")
    gains=[rational(row[k]) for k in ("red_gain","green_even_gain","green_odd_gain","blue_gain")]
    if min(gains)<=0:raise ValueError("Invalid white-balance gains")
    green=(gains[1]+gains[2])/2
    neutral=[green/gains[0],Fraction(1),green/gains[3]]
    tags={
        254:(4,[0]),256:(4,[width]),257:(4,[height]),258:(3,[16]),259:(3,[1]),262:(3,[32803]),
        271:(2,"Android"),272:(2,model),273:(4,[0]),274:(3,[ORIENTATION[int(row["orientation"])%360]]),
        277:(3,[1]),278:(4,[height]),279:(4,[len(pixels)]),284:(3,[1]),
        305:(2,"TurtleCam DNG exporter"),33421:(3,[2,2]),33422:(1,cfa),
        50706:(1,[1,4,0,0]),50707:(1,[1,1,0,0]),50708:(2,model),50710:(1,[0,1,2]),50711:(3,[1]),
        50713:(3,[2,2]),50714:(5,black),50717:(4,[white]),50718:(5,[Fraction(1),Fraction(1)]),
        50719:(4,[0,0]),50720:(4,[width,height]),50721:(10,cm),50728:(5,neutral),
        50778:(3,[int(illuminant)]),50829:(4,[0,0,height,width]),
    }
    for field,tag in (("calibration1",50723),("forward1",50964)):
        item=matrix(row.get(field))
        if item:tags[tag]=(10,item)
    illuminant2=row.get("illuminant2")
    cm2=matrix(row.get("color_transform2"))
    if cm2 and illuminant2 not in (None,"","null"):
        tags[50722]=(10,cm2);tags[50779]=(3,[int(illuminant2)])
        for field,tag in (("calibration2",50724),("forward2",50965)):
            item=matrix(row.get(field))
            if item:tags[tag]=(10,item)
    if profile:
        # Never mix a supplied camera profile with the phone's other illuminant.
        for tag in (50721,50722,50723,50724,50778,50779,50964,50965):
            tags.pop(tag,None)
        tags.update(profile)
    # DefaultCropOrigin is relative to the stored pixels, not the pre-crop mosaic.
    if row.get("shading_be"):
        tags[51009]=(7,gain_opcodes(row,width,height))
    if "crop_top" in row:
        tags[270]=(2,f"Sensor crop origin {int(row.get('crop_left') or 0)},{int(row['crop_top'])}")
    entries=[]
    extras=bytearray()
    start=8+2+len(tags)*12+4
    for key,(kind,values) in sorted(tags.items()):
        data,count=pack_tag(kind,values)
        if len(data)<=4:field=data.ljust(4,b"\x00")
        else:
            field=struct.pack("<I",start+len(extras))
            extras.extend(data)
            if len(extras)%2:extras.append(0)
        entries.append([key,kind,count,field])
    offset=start+len(extras)
    for entry in entries:
        if entry[0]==273:entry[3]=struct.pack("<I",offset)
    with path.open("xb") as out:
        out.write(b"II"+struct.pack("<HIH",42,8,len(entries)))
        for key,kind,count,field in entries:out.write(struct.pack("<HHI",key,kind,count)+field)
        out.write(struct.pack("<I",0));out.write(extras);out.write(pixels)

def main():
    import sys
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input",type=Path)
    parser.add_argument("output",type=Path)
    parser.add_argument("--limit",type=int)
    parser.add_argument("--illuminant",type=int,help="Reference illuminant for older reports, only when independently known")
    parser.add_argument("--model",default="TurtleCam Android")
    parser.add_argument("--dcp",type=Path,help="Override color matrices with a matching RGB DCP (matrix tags only)")
    args=parser.parse_args()
    profile=dcp_matrices(args.dcp) if args.dcp else None
    if args.limit is not None and args.limit<1:parser.error("--limit must be positive")
    with args.input.open("rb") as file:
        magic,width,height,first=struct.unpack("<4sIIQ",file.read(20))
    if magic not in (b"TR01",b"TR10",b"TRB1",b"TRL1",b"TRL2") or not 0<width<=16384 or not 0<height<=16384:raise ValueError("RAW header")
    args.output.mkdir(parents=True,exist_ok=True)
    subprocess.run(["cargo","+stable","build","--release","--locked","-p","turtle-core","--bin","traw"],cwd=ROOT,check=True)
    command=[str(ROOT/"target/release"/("traw.exe" if sys.platform=="win32" else "traw")),str(args.input.resolve()),"--frame-stream"]
    if args.limit:command.append(str(args.limit))
    with args.input.with_suffix(".csv").open(newline="",encoding="utf-8") as file:
        report=csv.DictReader(file)
        with subprocess.Popen(command,stdout=subprocess.PIPE) as process:
            count=0
            try:
                while args.limit is None or count<args.limit:
                    header=process.stdout.read(20)
                    if not header:break
                    if len(header)!=20:raise ValueError("Incomplete decoded frame header")
                    marker,w,h,timestamp=struct.unpack("<4sIIQ",header)
                    if marker!=b"TR01" or (w,h)!=(width,height):raise ValueError("Decoded frame layout")
                    pixels=process.stdout.read(width*height*2)
                    crc=process.stdout.read(4)
                    if len(pixels)!=width*height*2 or len(crc)!=4 or zlib.crc32(pixels,zlib.crc32(header))!=struct.unpack("<I",crc)[0]:raise ValueError("Decoded frame checksum")
                    row=next(report,None)
                    if row is None or int(row["frame"])!=count+1:raise ValueError("Missing or misordered shot report row")
                    if int(row["sensor_timestamp_ns"])!=timestamp:raise ValueError("Shot report timestamp does not match Bayer frame")
                    path=args.output/f"frame_{count+1:06}.dng"
                    row["stored_bits"]="16" if magic==b"TR01" else "10"
                    write_dng(path,width,height,pixels,row,args.model,args.illuminant,profile)
                    count+=1
                if process.wait()!=0:raise RuntimeError("RAW reader failed")
            except Exception:
                process.kill();process.wait();raise
            print(f"Exported {count} DNG frames")

if __name__=="__main__":main()

"""Independently check decoded cadence or uncompressed TurtleCam CRCs."""
import argparse
import csv
import json
from pathlib import Path
import statistics
import struct
import subprocess
import zlib


def timeline(times, fps):
    if len(times) < 2:
        raise ValueError("need two or more timestamps")
    gaps = [b-a for a,b in zip(times,times[1:])]
    if min(gaps) <= 0:
        raise ValueError("nonmonotonic timestamps")
    return dict(frames=len(times), span_s=times[-1]-times[0],
                median_ms=1000*statistics.median(gaps), worst_ms=1000*max(gaps),
                estimated_missing=sum(max(0,round(g*fps)-1) for g in gaps))


def raw(stream, report, fps):
    times=[]
    geometry=None
    for n,row in enumerate(csv.DictReader(report),1):
        header=stream.read(20)
        tag,width,height,timestamp=struct.unpack("<4sIIQ",header)
        if tag not in (b"TR10", b"TR01"):
            raise ValueError("use the Rust traw reader for compressed RAW")
        if not (0<width<=16384 and 0<height<=16384) or width%4:
            raise ValueError("invalid geometry")
        if geometry and geometry!=(tag,width,height):
            raise ValueError("geometry changed")
        geometry=(tag,width,height)
        if int(row["frame"])!=n or int(row["sensor_timestamp_ns"])!=timestamp:
            raise ValueError(f"frame report mismatch at {n}")
        length=width*height*(5 if tag==b"TR10" else 8)//4
        crc=zlib.crc32(header)
        while length:
            block=stream.read(min(1048576,length))
            if not block:
                raise EOFError(f"incomplete frame {n}")
            crc=zlib.crc32(block,crc)
            length-=len(block)
        if stream.read(4)!=struct.pack("<I",crc):
            raise ValueError(f"bad frame CRC at {n}")
        times.append(timestamp/1e9)
    if stream.read(1):
        raise ValueError("extra bytes after last report row")
    return timeline(times,fps)


def video(path,fps):
    info=subprocess.run(["ffprobe","-v","error","-select_streams","v:0",
                         "-show_entries","frame=best_effort_timestamp_time:stream=width,height,pix_fmt,color_transfer,nb_frames",
                         "-of","json",str(path.resolve())],capture_output=True,check=True)
    if info.stderr:
        raise ValueError(info.stderr.decode(errors="replace"))
    data=json.loads(info.stdout)
    result=timeline([float(f["best_effort_timestamp_time"]) for f in data["frames"]],fps)
    stream=data["streams"][0]
    if "nb_frames" in stream and int(stream["nb_frames"])!=result["frames"]:
        raise ValueError("decoded count differs from container")
    return {**result, **stream}


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    parser.add_argument("fps", type=float, help="playback FPS for slow motion")
    args=parser.parse_args()
    if not 0<args.fps<=1000:
        parser.error("invalid cadence")
    if args.file.suffix.lower()==".traw":
        with args.file.open("rb") as stream, args.file.with_suffix(".csv").open(encoding="utf8",newline="") as report:
            result=raw(stream,report,args.fps)
    else:
        result=video(args.file,args.fps)
    print(json.dumps(result,indent=2))
    if result["estimated_missing"]:
        raise SystemExit(1)


if __name__=="__main__":
    main()

"""TurtleCam offline companion. Run python studio.py --help."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
SIZES = {720:1280, 1080:1920, 1440:2560, 2160:3840}
CODECS = {"avc":("libx264","yuv420p"), "hevc":("libx265","yuv420p"),
          "main10":("libx265","yuv420p10le")}


def probe(source):
    args = ["ffprobe","-v","error","-show_streams","-show_format","-of","json",str(source)]
    return json.loads(subprocess.check_output(args))


def catalogue(folder):
    for path in sorted(folder.iterdir()):
        if path.suffix.lower() not in (".mp4",".traw"):
            continue
        items = [path.with_suffix(ext) for ext in (".wav",".csv",".gcsv")]
        items.append(path.with_name(path.stem+"_motion.csv"))
        record = dict(path=str(path),bytes=path.stat().st_size,
                      companions=[str(x) for x in items if x.is_file()])
        if path.suffix.lower()==".mp4":
            try:
                data=probe(path)
                track=next(t for t in data["streams"] if t["codec_type"]=="video")
                record.update(seconds=data["format"].get("duration"),video=track["codec_name"],
                              size=[track["width"],track["height"]],transfer=track.get("color_transfer"))
            except (subprocess.CalledProcessError,StopIteration,KeyError):
                record["error"]="unreadable video"
        elif path.with_suffix(".csv").exists():
            with path.with_suffix(".csv").open(encoding="utf8",newline="") as report:
                rows=csv.DictReader(report)
                last=next(rows,None)
                if last:
                    start=int(last["sensor_timestamp_ns"])
                    for last in rows:
                        pass
                    record.update(frames=int(last["frame"]),seconds=(int(last["sensor_timestamp_ns"])-start)/1e9,
                                  dropped=last.get("estimated_missed_total"))
        yield record


def copy_resume(src,dst):
    if dst.exists() or not src.is_file():
        raise FileExistsError(dst)
    part=dst.with_name(dst.name+".partial")
    if part.is_symlink() or part.resolve()==src.resolve():
        raise ValueError("invalid staging path")
    with src.open("rb") as original, part.open("a+b") as staged:
        staged.seek(0)
        while block:=staged.read(1<<20):
            if block!=original.read(len(block)):
                raise ValueError("staged prefix differs")
        shutil.copyfileobj(original,staged,1<<20)
        staged.flush()
        os.fsync(staged.fileno())
        original.seek(0)
        staged.seek(0)
        digest=hashlib.file_digest(original,"sha256").digest()
        if digest!=hashlib.file_digest(staged,"sha256").digest():
            raise ValueError("transfer checksum")
    os.link(part,dst)
    part.unlink()
    return digest.hex()


def render(job):
    if job.get("version")!=1:
        raise ValueError("expected recipe version 1")
    allowed={"version","source","output","start","end","codec","height","mode","mute",
             "gain_db","brightness","contrast","saturation","sharpness","denoise","lut","fragmented"}
    if unknown:=set(job)-allowed:
        raise ValueError(f"unknown options {unknown}")
    src,dst=Path(job["source"]),Path(job["output"])
    if dst.exists() or not src.is_file():
        raise ValueError("require existing source and new output")
    def number(k,default,lo,hi):
        value=float(job.get(k,default))
        if not lo<=value<=hi:
            raise ValueError(k)
        return value
    start=number("start",0,0,1e7)
    end=number("end",1e7,start,1e7)
    if end<=start:raise ValueError("empty range")
    height=job.get("height",0)
    if height and height not in SIZES:raise ValueError("height")
    mode=job.get("mode","fit")
    if mode not in ("crop","fit"):raise ValueError("mode")
    args=["ffmpeg","-hide_banner","-nostdin","-n","-i",str(src.resolve()),"-ss",str(start)]
    if "end" in job:args+=["-t",str(end-start)]
    filters=[]
    if "denoise" in job:filters.append("hqdn3d="+str(number("denoise",0,0,10)))
    if set(job)&{"contrast","brightness","saturation"}:
        filters.append("eq=brightness={}:contrast={}:saturation={}".format(
            number("brightness",0,-1,1),number("contrast",1,0,3),number("saturation",1,0,3)))
    if "lut" in job:
        lut=Path(job["lut"])
        if not lut.is_file() or lut.suffix.lower()!=".cube" or any(c in str(lut) for c in "':,;[]"):
            raise ValueError("use a relative .cube path without filter delimiters")
        filters.append("lut3d=file="+lut.as_posix()+":interp=tetrahedral")
    if "sharpness" in job:filters.append("unsharp=5:5:"+str(number("sharpness",0,0,2)))
    if height:
        size=f"{SIZES[height]}:{height}"
        filters.extend([f"scale={size}:force_original_aspect_ratio="+("increase" if mode=="crop" else "decrease"),
                        "crop="+size if mode=="crop" else "pad="+size+":(ow-iw)/2:(oh-ih)/2","setsar=1"])
    if filters:args+=["-vf",",".join(filters)]
    if dst.suffix.lower()==".png":
        args+=["-frames:v","1","-an"]
    elif dst.suffix.lower()==".mp4":
        codec,pixel=CODECS[job.get("codec","avc")]
        args+=["-c:v",codec,"-pix_fmt",pixel,"-fps_mode","passthrough"]
        if job.get("mute"):args+=["-an"]
        else:args+=["-af",f"volume={number('gain_db',0,-60,18)}dB","-c:a","aac","-b:a","192k"]
        if job.get("fragmented"):args+=["-movflags","+frag_keyframe+empty_moov+default_base_moof"]
    else:raise ValueError("output must be .png or .mp4")
    partial=dst.with_name(dst.stem+".partial"+dst.suffix)
    subprocess.run(args+[str(partial.resolve())],check=True)
    if not any(s["codec_type"]=="video" for s in probe(partial)["streams"]):
        raise ValueError("no exported picture")
    os.link(partial,dst)
    partial.unlink()


def make_view(config,view,destination,stops):
    """Generate a BT.709 linear input to sRGB display LUT from a local Blender OCIO package."""
    import PyOpenColorIO as ocio
    cfg=ocio.Config.CreateFromFile(str(config.resolve()))
    if view not in cfg.getViews("sRGB"):
        raise ValueError("The selected configuration lacks this sRGB view")
    transform=ocio.DisplayViewTransform(src="Linear Rec.709",display="sRGB",view=view)
    processor=cfg.getProcessor(transform).getDefaultCPUProcessor()
    scale=2**stops/32
    with destination.open("x",encoding="ascii") as out:
        print(f'TITLE "Linear709 to sRGB {view} {stops:+g}EV"',file=out)
        print("LUT_3D_SIZE 33",file=out)
        for b in range(33):
            for g in range(33):
                for r in range(33):
                    values=processor.applyRGB([r*scale,g*scale,b*scale])
                    print(*(format(x,".8f") for x in values),file=out)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    subs=parser.add_subparsers(dest="action",required=True)
    for name in ("list","copy","render","dng","motion"):
        p=subs.add_parser(name)
        p.add_argument("source",type=Path)
        if name in ("copy","dng","motion"):p.add_argument("output",type=Path)
        if name=="motion":
            p.add_argument("--still",type=Path)
            p.add_argument("--seconds",type=float,default=.4)
    view=subs.add_parser("view")
    view.add_argument("config",type=Path)
    view.add_argument("view",choices=["AgX","ACES 2.0"])
    view.add_argument("destination",type=Path)
    view.add_argument("--stops",type=float,default=0)
    a=parser.parse_args()
    if a.action=="view":
        if not -8<=a.stops<=8:parser.error("Exposure out of range")
        return make_view(a.config,a.view,a.destination,a.stops)
    if a.action=="list":
        for take in catalogue(a.source):print(json.dumps(take))
    elif a.action=="copy":print(copy_resume(a.source,a.output))
    elif a.action=="dng":
        if a.output.exists():raise FileExistsError(a.output)
        subprocess.run([sys.executable,ROOT/"traw_to_dng.py",a.source,a.output],check=True)
    elif a.action=="render":
        jobs=json.loads(a.source.read_text(encoding="utf8"))
        for job in jobs if isinstance(jobs,list) else [jobs]:
            render(job)
    elif a.action=="motion":
        gyro=a.source.with_name(a.source.stem+"_motion.csv")
        args=["cargo","+stable","run","--locked","--release","-p","turtle-core","--bin","motion","--",
              gyro.resolve(),str(a.seconds)]
        if a.still:args.append(a.still.resolve())
        with a.source.open(encoding="utf8",newline="") as report, a.output.open("x") as result:
            with subprocess.Popen(args,cwd=ROOT,stdin=subprocess.PIPE,stdout=result,text=True) as child:
                for row in csv.DictReader(report):
                    print(row["sensor_timestamp_ns"],row["exposure_ns"],row["rolling_shutter_ns"],file=child.stdin)
                child.stdin.close()
                if child.wait():raise RuntimeError("Incomplete motion output")


if __name__=="__main__":
    main()

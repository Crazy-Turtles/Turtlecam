from pathlib import Path
import re,csv
profiles="RAW16 RAW10 SLog3 HLG PQ Rec709 Linear LogC3 AppleLog ACEScct DI LogC4 sRGB Gamma22 Gamma24 VLog Log3G10 FLog FLog2 CanonLog2 CanonLog3 FilmGen5 Gamma26".split()
rows=[]
for path in sorted(Path("build").glob("matrix-*.log"),key=lambda p:p.stat().st_mtime):
    m,t,off,b,rep=map(int,path.stem.split("-")[1:])
    lines=path.read_text(encoding="utf-8")
    def get(key,default=''):
        match=re.search(key+r'=([^\s,]+)',lines)
        return match[1] if match else default
    details=re.findall(r'camera=(\d+) \S+=(\d+) \S+=(\d+) \S+=(\d+) \S+=(true|false)',lines)
    active=[list(map(int,d[:4])) for d in details if int(d[2])>1]
    draws=[d[-1] for d in active]
    uploads=[d[1] for d in active]
    checks=[]
    if not active or len(active)<t-3:checks.append("coverage")
    if not off and (not draws or min(draws)<1 or (m>1 and min(uploads)<1)):checks.append("freeze")
    if off and any(draws+uploads):checks.append("unexpected preview")
    if get('drops')!='0':checks.append('loss')
    frame_count=re.search(r'RAW \d+x\d+ .*?frames=(\d+)',lines)
    captured=frame_count[1] if frame_count else ''
    decoded=get('Decoded frames') or get('decoded RAW frames')
    if not captured or not decoded or decoded!=captured:checks.append("count")
    if 'CRC failed' in lines or 'Decode check failed' in lines or 'Exception' in lines:checks.append("error")
    if float(get("elapsedNs",0))/1e9 < t-.055:checks.append("short")
    if m>1:
        if [int(v) for v in re.findall("Decoded sample=([0-9]+)",lines)]!=[1,2,100]:checks.append("samples")
        if not re.search(r'(endDeltaUs|endGapUs|deltaUs)=(-?\d+)',lines):checks.append("audio")
        if int(get("maxGapUs",0))>63000:checks.append("gap")
    plan=profiles[m]
    diff=max([abs(float(x)-float(y)) for x,y in re.findall(r'rowEven=([\d.]+) rowOdd=([\d.]+)',lines)] or [0.0])
    rows.append([plan,t,off,b,rep,captured,decoded,get('drops'),get("maxGapNs"),get('maxGapUs'),get("endDeltaUs"),get("payloadMbps")[:6],len(active),min(draws,default=''),min(uploads,default=''),round(diff,3) if m>1 else '',','.join(checks) or "pass"])
with Path('build/partc_table.csv').open('w',newline='') as f:
    out=csv.writer(f)
    out.writerow('mode seconds off target take frames decoded missed sensorGapNs ptsGapUs audioDeltaUs payloadMbps samples minDraws minUploads maxParityDelta status'.split())
    out.writerows(rows)
for rec in rows[-5:]:print(*rec)
print(len(rows),'runs',sum(r[-1]=='pass' for r in rows),'automated passes')

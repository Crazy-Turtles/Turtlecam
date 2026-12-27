"""Paired debug HUD qualification. Store local panel captures and numeric evidence."""
import io, os, re, time, sys, json, subprocess
from pathlib import Path
from PIL import Image
from remote_cycles import r, token, session, wait, cmd, state, set_value, safe, shell

adb=[r.adb_path(),'-s',session['serial']]
out=Path('build/hud')
out.mkdir(exist_ok=True)
panels="main mode lens resolution fps codec rate color lut assist preview histogram shutter iso focus wb audio general info".split()

def ui(n):
    if r.request(token,"UI_CHECK "+str(n))!='OK':raise RuntimeError('UI check refused')

def snap(path):
    if 'dev.turtle.cam' not in next((x for x in shell('dumpsys','window').splitlines() if 'mCurrentFocus=' in x),''):raise RuntimeError('Lost focus')
    data=subprocess.check_output(adb+['exec-out','screencap','-p'],timeout=12)
    im=Image.open(io.BytesIO(data)).convert('RGB')
    im.thumbnail((1200,600))
    im.save(path,quality=90)

def screenshots(mode):
    for i,name in enumerate(panels):
        ui(i)
        time.sleep(.48)
        snap(out/f'{mode}-{name}.jpg')
    ui(0)

def take(mode,seconds,index):
    safe()
    ui(0)
    time.sleep(.45)
    ui(19)
    active=8 if mode in [1,2,4,5] else 3
    wait([active])
    start=time.monotonic()
    evidence=[]
    capturing=False
    while time.monotonic()-start<seconds:
        if not capturing and mode in [4,5] and int(state()['frames'])>0:
            capturing=True
            start=time.monotonic()
        parts=r.request(token,"SNAP").split(';')
        phase=int(parts[0])&255
        row=next(x for x in parts if x.startswith('-4,'))
        evidence.append((phase,parts[1],parts[2],parts[9],row))
        if phase in (1,5,6):break
        if not os.environ.get("TURTLE_SKIP_SCREENSHOT") and seconds>=8 and 3<time.monotonic()-start<4 and not (out/f'live-{mode}-{index}-{int(seconds)}s.jpg').exists():snap(out/f'live-{mode}-{index}-{int(seconds)}s.jpg')
        time.sleep(.2)
    if state()['phase']==active and mode not in [1,2]:ui(19)
    end=wait([1,5],20)
    clip=[int(x[-1].split(',')[2]) for x in evidence if x[0]==active]
    print('mode',mode,'take',index,'phase',end['phase'],'frames',end['frames'],'maxClipPermille',max(clip,default=-1),'warning',end['warning'],flush=True)
    stamp=f'{mode}-{index}-{int(seconds)}s'
    (out/f'samples-{stamp}.json').write_text(json.dumps(evidence))
    if seconds>=8:
        pid=shell('pidof','dev.turtle.cam').strip()
        log=subprocess.check_output(adb+['logcat','-d','--pid='+pid,'-s','TurtleCam'],text=True,errors='ignore')
        current=log[log.rfind('Exposure locked ISO='):]
        rows=re.findall(r'Exposure frame=(\d+) ISO=(\d+) ns=(\d+)',current)
        print('requested',current.splitlines()[0],'samples',len(rows),'actual',sorted(set(x[1:] for x in rows))[:5],flush=True)
        (out/f'exposure-{stamp}.txt').write_text('\\n'.join(x for x in current.splitlines() if any(y in x for y in ['Exposure ','Audio samples','Report rows','Ordinary frames','HEVC finalized','Preview/s','RAW 4','phase='])))
        if mode in [4,5]:
            latest=shell('sh','-c',"""'ls -t /sdcard/Download/TurtleCam/TurtleCam_*.csv | head -1'""").strip()
            if re.fullmatch(r"/sdcard/Download/TurtleCam/TurtleCam_\d+\.csv",latest):
                csv_rows=shell("cut","-d,","-f1-4",latest).strip().splitlines()[1:]
                actual=set(tuple(x.split(',')[2:]) for x in csv_rows)
                print("csv",len(csv_rows),"unique ISO and ns",sorted(actual)[:6],flush=True)
                (out/f'csv-{stamp}.txt').write_text('\\n'.join(csv_rows))
    if end['phase']!=5:raise RuntimeError('No saved take')

def main():
    before=wait([1,5])['options']
    try:
        for mode in map(int,sys.argv[2].split(',')):
            set_value(72,mode)
            if sys.argv[1]=='panels':screenshots(mode)
            else:
                for key,val in [(14,1),(67,1),(74,1),(16,0),(31,3),(50,0),(44,1),(56,0),(73,0),(43,6 if mode==5 else 0)]:
                    if key not in [14,67,74,16,43] and not (key==31 and mode==2 or key in [50,44] and mode==4 or key in [56,73] and mode==5):continue
                    if str(key) in state()['options']:set_value(key,val)
                for i in range(int(sys.argv[3])):
                    take(mode,float(sys.argv[4]),i+1)
                    time.sleep(.6)
    finally:
        if state()['phase'] in [1,5]:
            ui(0)
            for k in [72,14,67,74,16,31,44,50,73,46,43,56]:
                if str(k) in before and (k!=50 or before['72']['current']==4):
                    set_value(k,before[str(k)]['current'])
if __name__=='__main__':main()

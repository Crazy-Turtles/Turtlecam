"""Paired command-path check. This does not inject taps. Produces real local takes."""
import json, os, re, sys, time
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import remote_capture as r
session=json.loads(r.SESSION.read_text())
token=session['token']

def shell(*args):
    return r.adb(session['serial'],'shell',*args,capture_output=True,text=True).stdout

def state():
    return r.snapshot(token)

def cmd(code):
    if r.request(token,"CMD "+str(code))!="OK":raise RuntimeError("Command refused")

def wait(phases, timeout=14):
    until=time.monotonic()+timeout
    while time.monotonic()<until:
        status=state()
        if status["phase"] in phases:return status
        if status["phase"]==6:break
        time.sleep(.06)
    raise RuntimeError((status["phase"],status["warning"],phases))

def set_value(k,v):
    item=state()['options'][str(k)]
    if item['current']==v:return
    i=next(x['index'] for x in item['choices'] if x['value']==v)
    cmd(100*k+i)
    time.sleep(1.6 if k==38 else .25)
    if wait([1,5])['options'][str(k)]['current']!=v:raise RuntimeError((k,v,state()['warning']))

def safe():
    if 'dev.turtle.cam' not in next((line for line in shell('dumpsys','window').splitlines() if 'mCurrentFocus=' in line),''):raise RuntimeError("Camera not foreground")
    battery=shell('dumpsys','battery')
    if int(re.search(r'temperature: (\d+)',battery)[1])>=415 or int(re.search(r'level: (\d+)',battery)[1])<25:raise RuntimeError("Battery limit")
    if int(shell('df','-k','/data').splitlines()[-1].split()[3])<50*1024*1024:raise RuntimeError("Free space limit")
    if int(re.search(r'Thermal Status: (\d+)',shell('dumpsys','thermalservice'))[1])>=3:raise RuntimeError("Thermal limit")

def main():
    before=wait([1,5])['options']
    try:
        for lens in [int(x) for x in sys.argv[1].split(',')]:
            set_value(38,lens)
            for k,v in [(50,0),(14,1),(34,0),(52,0)]:
                if str(k) in state()['options']:set_value(k,v)
            for mode in map(int,sys.argv[2].split(',')):
                if mode:
                    if not any(x['value']==mode for x in state()['options'].get("44",{}).get("choices",[])):
                        print("Unavailable lens",lens,"mode",mode,flush=True)
                        continue
                    set_value(36,1)
                    set_value(44,mode)
                for i in range(int(sys.argv[3])):
                    safe()
                    start=time.monotonic()
                    cmd(4 if mode else 1)
                    wait([8] if mode else [3])
                    time.sleep(float(sys.argv[4]))
                    cmd(9 if mode else 2)
                    end=wait([1,5])
                    print("lens",lens,"mode",mode,"mic",end['options']['14']['current'],"take",i+1,"phase",end['phase'],"elapsed",round(time.monotonic()-start,2),end['warning'],flush=True)
                    time.sleep(.35)
    finally:
        if state()['phase'] in [1,5]:
            for k in [38,36,44,34,14,52,50]:
                if str(k) in before:set_value(k,before[str(k)]['current'])
if __name__=="__main__":main()

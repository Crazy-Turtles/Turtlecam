"""Paired debug qualification. Saves UI captures and numeric data only."""
from ui_run import *
safe()
original=wait([1,5])['options']
assert r.request(token,"SNAP").split(";")[3:5]==["0","0"]
try:
    ui(13)
    time.sleep(.8)
    ui(21)
    time.sleep(.9)
    print("ISO drag, measured and set",r.request(token,"SNAP").split(";")[1:5],flush=True)
    snap(out/"iso-slider.jpg")
    cmd(100000)
    for n in [12,14,15]:
        ui(n)
        time.sleep(.6)
        snap(out/f"slider-{n}.jpg")
    ui(0)
    for mode,key in [(0,10),(5,71)]:
        set_value(72,mode)
        set_value(key,2160)
        print("UHD",mode,[(k,state()['options'][str(k)]['current']) for k in (key,11,13,37)],flush=True)
        if mode==5:ui(20)
        time.sleep(1)
        take(mode,20,51)
        set_value(key,original[str(key)]['current'])
finally:
    if state()['phase'] in [1,5]:
        cmd(100000)
        ui(0)
        set_value(72,original["72"]["current"])


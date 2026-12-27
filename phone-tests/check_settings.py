"""One reversible alternate value per control. Does not launch pickers or delete clips."""
from remote_cycles import *
safe()
original=wait([1,5])['options']
results={}
for mode,keys in [(0,[38,22,26,25,24,10,11,12,66,13,70,14,15,67,68,69,21,23,27,64,16,17,18,19,20,30,29,41,52,33,32,35,42,39,74]),(3,[34]),(2,[31]),(4,[44,45,61,49,37,50]),(5,[71,46,73,58,59,60,47,43,48])]:
    set_value(72,mode)
    for k in keys:
        choices=state()['options'].get(str(k))
        if not choices:results[k]="unavailable";continue
        old=choices['current']
        values=[x['value'] for x in choices['choices'] if x['value']!=old and not(k==35 and x['value']==0 or k==50 and x['value']==2 or k==43 and x['value'] in [2,3])]
        if not values:results[k]="fixed";continue
        try:
            set_value(k,values[0])
            results[k]="changed"
        except Exception as e:
            results[k]=str(e)
        finally:
            set_value(k,old)
        print(k,results[k],flush=True)
    if mode==5:set_value(46,original['46']['current'])
def exercise(key,alt):
    item=state()['options'].get(str(key))
    if not item or alt not in [x['value'] for x in item['choices']]:
        print(key,"unavailable")
        return
    old=item['current']
    try:
        set_value(key,alt)
        print(key,"changed" if old!=alt else "already selected")
    finally:
        set_value(key,old)
oldmonitor=state()['options']['16']['current']
set_value(16,2)
exercise(28,next(x['value'] for x in state()['options']['28']['choices'] if x['value']!=state()['options']['28']['current']))
set_value(16,oldmonitor)
exercise(43,6)
oldlut=state()['options']['43']['current']
set_value(43,6)
exercise(55,50)
set_value(56,1)
print(56,"changed")
exercise(57,1)
set_value(56,0)
set_value(43,oldlut)
set_value(72,4)
if any(x["value"]==1 for x in state()["options"]["50"]["choices"]):
    set_value(50,1)
    exercise(51,2)
    set_value(50,0)
set_value(72,0)
exercise(66,0)
if any(x["value"]==0 for x in state()['options']['66']['choices']):
    set_value(66,0)
    exercise(54,1)
    set_value(66,original['66']['current'])
if '64' in original:
    set_value(64,next(x['value'] for x in state()['options']['64']['choices'] if x['value']>0))
    exercise(65,5)
    set_value(64,original['64']['current'])
manual=r.request(token,"SNAP").split(";")[3:5]
if manual==["0","0"]:
    try:
        for code in (100200,216667):
            cmd(code)
            time.sleep(.6)
            print("Manual exposure",r.request(token,"SNAP").split(";")[1:5])
    finally:cmd(100000)
set_value(72,original["72"]["current"])
for key in [11,14,16,21,22,23,34,41,44,45,50,61,64,65,66,67,68,69,70,71,73,46]:
    if str(key) in original and not (key==34 and original["72"]["current"]!=3):
        set_value(key,original[str(key)]["current"])
print("Restored. UI values only.",flush=True)


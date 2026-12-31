"""Exercise each advertised settings entry on an idle paired phone, restoring the original value."""
import json
import time
from remote_capture import SESSION, request, snapshot

def wait_value(token,key,value):
    until=time.monotonic()+3
    while time.monotonic()<until:
        state=snapshot(token)
        got=state["options"].get(key,{}).get("current")
        if state["phase"] in (1,5) and got==value:
            return True,state["warning"]
        time.sleep(.15)
    return False,snapshot(token)["warning"]

def main():
    token=json.loads(SESSION.read_text())["token"]
    initial=snapshot(token)
    if initial["phase"] not in (1,5):raise RuntimeError("Camera must be idle and ready")
    passed=[];rejected=[];fixed=[]
    # Camera switching invalidates the available set and is exercised last.
    for key,item in sorted(initial["options"].items(),key=lambda pair:int(pair[0])):
        if key in ("52","62","63") or item["current"] not in {v["value"] for v in item["choices"]}:
            fixed.append(item["title"])
            continue
        if key=="38":continue
        old=item["current"]
        # Document-picker and unavailable custom LUT actions are interactive.
        choices=[v for v in item["choices"] if v["value"]!=old and not (key=="35" and v["value"]==0) and not (key=="43" and v["value"] in (2,3)) and not (key=="50" and v["value"]==2)]
        if not choices:fixed.append(item["title"]);continue
        alternate=choices[0]
        request(token,"CMD "+str(int(key)*100+alternate["index"]))
        ok,reason=wait_value(token,key,alternate["value"])
        (passed if ok else rejected).append(item["title"]+(f" ({reason})" if not ok else ""))
        restore=next(v for v in item["choices"] if v["value"]==old)
        request(token,"CMD "+str(int(key)*100+restore["index"]))
        restored,_=wait_value(token,key,old)
        if not restored:raise RuntimeError("Could not restore "+item["title"])
    print("Changed and restored:",len(passed),", ".join(passed),flush=True)
    print("Fixed or interactive:",", ".join(fixed),flush=True)
    print("Rejected combinations:",", ".join(rejected),flush=True)
    camera=initial["options"].get("38")
    if camera and len(camera["choices"])>1:
        old=camera["current"]
        other=next(v for v in camera["choices"] if v["value"]!=old)
        request(token,"CMD "+str(3800+other["index"]))
        ok,why=wait_value(token,"38",other["value"]);print("Camera switch",ok,why,flush=True)
        request(token,"CMD "+str(3800+old))
        ok,why=wait_value(token,"38",old);print("Camera restored",ok,why,flush=True)
    # A lens change publishes the menu before its capture session is ready.
    time.sleep(2)
    for key in ("72","73","46","21","64","43","56","11","86"):
        if key not in initial["options"]:continue
        old=initial["options"][key]["current"]
        item=snapshot(token)["options"][key]
        if item["current"]==old:continue
        ix=next(v["index"] for v in item["choices"] if v["value"]==old)
        request(token,"CMD "+str(int(key)*100+ix))
        if not wait_value(token,key,old)[0]:raise RuntimeError("Could not restore "+key)
    manual=list(map(int,request(token,"SNAP").split(";")[3:5]))
    request(token,"CMD 100200");time.sleep(.4)
    request(token,"CMD 216667");time.sleep(.4)
    print("Manual ISO and exposure:",snapshot(token)["iso"],snapshot(token)["shutter_us"],flush=True)
    request(token,"CMD 100000")
    for k,value in enumerate(manual,1):
        if value:request(token,"CMD "+str(k*100000+value))
if __name__=="__main__":main()

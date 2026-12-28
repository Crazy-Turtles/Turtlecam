"""Run only on a dedicated paired test device. The crash case leaves an incomplete test take."""
from remote_cycles import *
import subprocess
import threading

pkg="dev.turtle.cam"
adb=[r.adb_path(),"-s",session["serial"]]
def run(*args):
    return subprocess.check_output(adb+list(args),text=True,timeout=12).strip()
def pid(name):
    value=run("shell","pidof",name)
    assert value.isdigit()
    return value

case=sys.argv[1]
assert case in ("normal","freeze","crash")
safe()
initial=wait([1,5])["options"]
assert initial["75"]["current"]==1 and initial["72"]["current"] in (0,5)
camera=pid(pkg)
monitor=r.Heartbeat()
stop=threading.Event()
worker=threading.Thread(target=monitor.run,args=(token,stop),daemon=True)
worker.start()
raw=initial["72"]["current"]==5
crashed=False
try:
    cmd(1)
    wait([8 if raw else 3])
    time.sleep(5)
    safe()
    guard=pid(pkg+":watchdog")
    print("Camera",camera,"watchdog",guard,monitor.status(),flush=True)
    assert camera!=guard and pid(pkg)==camera
    assert monitor.take and not monitor.status()["alert"]
    assert state()["phase"]==(8 if raw else 3)
    if case=="freeze":
        try:
            run("shell","run-as",pkg,"kill","-STOP",camera)
            time.sleep(8)
        finally:
            run("shell","run-as",pkg,"kill","-CONT",camera)
        time.sleep(3)
    if case=="crash":
        run("shell","am","crash",camera)
        crashed=True
        time.sleep(9)
        assert pid(pkg+":watchdog")==guard
        assert monitor.status()["alert"]
    elif state()["phase"] in [3,8]:
        cmd(9 if raw else 2)
        wait([1,5],25)
        time.sleep(2)
    print("Laptop",monitor.status())
    lines=run("logcat","-d","--pid="+guard,"-s","TurtleCam:I").rsplit("Watch armed",1)[-1]
    print("\n".join(l for l in lines.splitlines() if "Watch" in l)[-1450:])
    assert "Watch event="+{"normal":"Recording stopped","freeze":"Recording stalled","crash":"Camera process lost"}[case] in lines
    if case=="normal":assert not monitor.status()["alert"]
finally:
    stop.set()
    if not crashed and state()["phase"] in [8,3]:
        cmd(9 if raw else 2)

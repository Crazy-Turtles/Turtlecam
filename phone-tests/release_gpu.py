"""Paired foreground capture, no debug hooks or video transfers."""
from remote_cycles import *
safe()
start=wait([1,5])['options']
assert start['72']['current']==5
height=int(sys.argv[1])
seconds=int(sys.argv[2])
try:
    set_value(71,height)
    time.sleep(.8)
    cmd(1)
    wait([8],10)
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        s=state()
        if s['phase']!=8:break
        time.sleep(.35)
finally:
    if state()['phase']==8:cmd(9)
    end=wait([1,5],20)
    print(height,end['phase'],end['frames'],end['warning'])
    set_value(71,start['71']['current'])


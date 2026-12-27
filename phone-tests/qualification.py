import subprocess,os,sys,time,pathlib,re
adb=[str(pathlib.Path(os.environ["ANDROID_HOME"])/"platform-tools/adb.exe"),"-s",os.environ["ANDROID_SERIAL"]]
def call(*args):
 return subprocess.check_output(adb+list(args),encoding="utf-8",errors="replace",timeout=30).strip()
def run(m,t,off,b,rep,height=0,*,first):
 prefix=f'build/matrix-{m}-{t}-{off}-{b}-{rep}.log'
 if pathlib.Path(prefix).exists():raise RuntimeError('Select a new take number')
 if t>60 or t<10:raise RuntimeError('Use a dedicated long-take storage budget')
 battery=call("shell","dumpsys","battery")
 temp=int(re.search(r'temperature: (\d+)',battery)[1])
 if int(re.search(r'level: (\d+)',battery)[1])<25:raise RuntimeError('Battery low')
 if int(re.search(r'Thermal Status: (\d+)',call('shell','dumpsys','thermalservice'))[1])>=3:raise RuntimeError('Thermal pause')
 if int(call('shell','df','-k','/data').splitlines()[-1].split()[3])<50*1024*1024:raise RuntimeError('Storage reserve')
 if temp>=415:raise RuntimeError('Battery needs cooldown')
 if 'mWakefulness=Awake' not in call("shell","dumpsys","power"):raise RuntimeError('Display unavailable')
 def log(pid):
  return call("logcat","-d","--pid="+pid,"-s","TurtleCam","AndroidRuntime")
 window=next((x for x in call('shell','dumpsys','window').splitlines() if 'mCurrentFocus=' in x),'')
 if not first and 'dev.turtle.cam' not in window:raise RuntimeError('Camera lost focus')
 if first and 'dev.turtle.cam' in call('shell','ps','-A'):raise RuntimeError('Start from a stopped app')
 if not first:
  pid=call('shell','pidof','dev.turtle.cam')
  if 'Profile complete' not in log(pid) or 'phase=5' not in log(pid):raise RuntimeError('Capture not idle')
  if 'dev.turtle.cam/.Capture' not in call('shell','dumpsys','activity','activities'):raise RuntimeError('Phone not in camera')
 before='' if first else log(pid)
 call('shell',f"run-as dev.turtle.cam sh -c 'set -C; echo {m},{t},{off},{b},{height} > files/qualify-take'")
 if first:
  call('shell','am','start','-W','-n','dev.turtle.cam/.Capture')
  time.sleep(1)
  pid=call('shell','pidof','dev.turtle.cam')
 start=time.monotonic()
 prefix=f'build/matrix-{m}-{t}-{off}-{b}-{rep}.log'
 print(prefix,temp,flush=True)
 lines=''
 while time.monotonic()-start<t+min(210,t*2+30):
  time.sleep(3)
  result=log(pid)
  if before and result.startswith(before):new=result[len(before):]
  else:new=result
  if 'Profile mode=' in new:
   candidate=new[new.rfind('Profile mode='):]
   if candidate.startswith(f'Profile mode={m} seconds={t} offscreen={off} '):lines=candidate
  if not lines and time.monotonic()-start>14:raise RuntimeError('Profile not launched')
  if 'Profile complete' in lines or 'FATAL EXCEPTION' in new or 'Capture failed' in lines or 'Recording failed' in lines:break
  if 'phase=6 ' in lines:break
  if 'phase=5 ' in lines and t>=60 and m>=2:continue
 pathlib.Path(prefix).write_text(lines,encoding="utf-8")
 print('\n'.join(line for line in lines.splitlines() if any(part in line for part in ('Qualification drops','RAW 4','Decoded frames=','Native decoded','failed','AV check','Exception','Profile complete')))[-800:],flush=True)
 if 'Profile complete' not in lines:raise RuntimeError("Review "+prefix)
 if 'savedTotal=' in lines and not off:
  stats=re.findall(r'camera=(\d+) uploads=(\d+) savedTotal=(\d+) draws=(\d+)',lines)
  print('Preview measurements',len(stats),stats[-1:] or None,flush=True)
 if 'Decode check failed' in lines or 'CRC failed' in lines:raise RuntimeError('Decode error')
if __name__=="__main__":
 for i,entry in enumerate(sys.argv[1:]):run(*map(int,entry.split(',')),first=i==0)


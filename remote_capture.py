"""Paired laptop capture & camera controls over an ADB reverse/forward tunnel."""
import argparse
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import socketserver
import struct
import subprocess
import threading
import time
import wave
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CONTROL_PORT = 47652
DATA_PORT = 47651
HTTP_PORT = 47653
MAX_FRAME = 128 * 1024 * 1024
ROOT = Path(__file__).resolve().parent
SESSION = ROOT / "build" / "remote-session.json"
TITLES = {10:"Resolution",11:"Frame rate",12:"Codec",13:"Video bitrate",14:"Microphone",15:"AAC bitrate",16:"Monitor",17:"Zebra threshold",18:"Grid",19:"Frame guides",20:"Rotation",21:"White balance",22:"Zoom",23:"Focus diopters ×10",24:"Torch",25:"Electronic stabilizer",26:"Optical stabilizer",27:"Exposure bias",28:"Peaking sensitivity",29:"Focus assist",30:"Desqueeze",31:"RAW burst limit",32:"Shutter display",33:"Scope",34:"Time lapse",35:"Keep free MiB",36:"RAW capture",37:"On RAW frame gap",38:"Camera",39:"Edge enhancement",41:"Preview tint",42:"Motion",43:"Monitor LUT",44:"RAW format",45:"RAW resolution",46:"Log gamut",47:"Log / HLG tint",48:"RAW gain",49:"RAW compression",50:"Recording destination",51:"Laptop sampling rate",52:"Background recording",53:"HEVC bitrate mode",54:"HEVC constant quality",55:"Monitor LUT strength",56:"Recording LUT"}
TITLES.update({57:"Baked output",58:"Exposure offset",59:"Highlight recovery",60:"Detail",61:"RAW crop",62:"Benchmark",63:"Local library"})
TITLES.update({64:"White balance (Kelvin, 0 for AWB)",65:"Green / magenta tint"})
TITLES.update({66:"Rate control",72:"Mode",73:"Transfer Function",74:"Clipping warning",76:"RAW noise reduction",75:"Phone watchdog",29:"Magnify",48:"Microphone gain (dB)",46:"Color Space",44:"RAW format"})
TITLES.update({71:"Direct Log height (720/1080 HD, 0 = half sensor, 1 = full sensor)",67:"Lock exposure on record",68:"Lock white balance on record",69:"Lock focus on record",70:"Keyframe interval (frames, 0 = 1 s)"})
NAMES={12:["H.264","HEVC"],14:["Silent","Microphone"],16:["Clean","Zebra","Peaking","False color","Mono","Clipping"],18:["Off","Thirds","Center","Quarters"],20:["Sensor","180°","90°","270°"],36:["Burst","Video"],37:["Stop and save","Continue and warn","Step down next take"],44:["Sensor 16-bit","Packed RAW10","S-Log3","HDR HLG","HDR PQ 1000 nit","Rec.709 SDR","Linear"],45:["Full","Half","Quarter"],46:["BT.2020","BT.709","S-Gamut3.Cine","ARRI Wide Gamut 3","ACES AP1","DaVinci Wide Gamut","ARRI Wide Gamut 4","Display P3 D65","Adobe RGB (1998)", "Sony S-Gamut3", "Panasonic V-Gamut", "REDWideGamutRGB", "Canon Cinema Gamut", "Blackmagic Wide Gamut"],49:["Off","Lossless"],50:["Phone storage","Paired laptop","Pair laptop via file"]}

TITLES.update(dict(enumerate(['Normal stop', 'Storage limit', 'Severe heat', 'Recording failure', 'Camera process lost', 'Recording freeze', 'Vibrate on interruption', 'Post alert notification'],77)))
TITLES.update({85:"Countdown (seconds)",86:"Silent playback fps (0 = real time)",87:"Rack focus ms (0 = four frames)",88:"AF deadline ms"})
NAMES.update({59:["Off","Neutral","Channel","Spatial"]})
TITLES.update({89: 'Transfer evaluation', 90: 'Direct Log gyro EIS', 91: 'EIS strength', 92: 'EIS crop margin', 93: 'Smoothing time', 94: 'Pan response', 95: 'Rolling shutter correction', 96: 'Temporal noise reduction', 97: 'Processing EI · base 800', 98: 'Middle grey reflectance', 99: 'Focus crop at closest focus', 100: 'Horizon correction', 101: 'Preview cadence', 102: 'Encoder input'})
TITLES[103]="Output FP16 buffer"
NAMES.update({k:["Off","One flash","Three flashes","Repeat for 1 minute"] for k in range(77,83)})
NAMES.update({83:["Off","On"],84:["Off","On"],68:["Off","On"],69:["Off","On"],71:["Half sensor","Full sensor"],72:["Video","Photo","Burst","Time-lapse","RAW Video","Direct Log Video"],73:["S-Log3","HLG","PQ","Rec.709","Linear","ARRI LogC3 · EI 800","Apple Log","ACEScct","DaVinci Intermediate","ARRI LogC4","sRGB","Gamma 2.2","Gamma 2.4", "Panasonic V-Log", "RED Log3G10", "Fujifilm F-Log", "Fujifilm F-Log2", "Canon Log 2", "Canon Log 3", "Blackmagic Film Gen 5", "Gamma 2.6","ACEScc · clipped","Cineon","Sony S-Log2"],74:["Off","On"],75:["Off","On"],52:["Off","On"]})
def adb_path():
    sdk=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if sdk:
        platform=Path(sdk)/"platform-tools"/("adb.exe" if os.name=="nt" else "adb")
        if platform.is_file():return str(platform)
    path=shutil.which("adb")
    if not path:raise FileNotFoundError("Install Android platform-tools and add adb to PATH or set ANDROID_HOME")
    return path

def adb(serial, *args, **kwargs):
    return subprocess.run([adb_path(), "-s", serial, *args], check=True, **kwargs)

def request(token, command):
    with socket.create_connection(("127.0.0.1",CONTROL_PORT),timeout=45 if command=="BENCH" else 1 if command=="WATCH" else 4) as connection:
        connection.sendall((token+" "+command+"\n").encode())
        return connection.makefile("rb").readline(65536).decode().strip()

def upload_lut(token,data):
    with socket.create_connection(("127.0.0.1",CONTROL_PORT),timeout=10) as connection:
        connection.sendall((token+" LUT "+str(len(data))+"\n").encode()+data)
        return connection.makefile("rb").readline(65536).decode().strip()

def snapshot(token):
    parts=request(token,"SNAP").split(";")
    if len(parts)<20: raise RuntimeError("Camera is unavailable")
    options={}
    for item in parts[20:]:
        vals=item.split(",")
        if len(vals)<2 or int(vals[0])<=0:continue
        key,current,*choices=map(int,vals)
        options[str(key)]={"title":TITLES.get(key,str(key)),"current":current,"choices":[{"index":i,"value":n,"label":{0:"Off",50:"Low",100:"High"}.get(n,str(n)) if key==76 else NAMES[key][n] if key in NAMES and 0<=n<len(NAMES[key]) else str(n)} for i,n in enumerate(choices)]}
    return {"phase":int(parts[0])&255,"iso":parts[1],"shutter_us":parts[2],"frames":parts[9],"warning":parts[14],"seconds":parts[15],"dropped":parts[17],"focus":parts[18],"measured_mbps":parts[19],"options":options}

def exact(stream, count):
    data=stream.read(count)
    if len(data)!=count:raise EOFError("connection ended inside packet")
    return data

def frame_info(data):
    if len(data)<24:raise ValueError("short RAW packet")
    magic,w,h,ts=struct.unpack_from("<4sIIQ",data)
    if magic not in (b"TR10",b"TRB1") or not 0<w<=16384 or not 0<h<=16384 or w%4 or h%2:
        raise ValueError("invalid RAW header")
    expected=w*h*5//4
    if magic==b"TR10":
        if len(data)!=expected+24:raise ValueError("RAW10 length")
    else:
        size=struct.unpack_from("<I",data,20)[0]
        # A tile carries one width byte and at least one low byte per RAW10 group.
        minimum=expected//5+(expected+79)//80
        if size<minimum or size>=expected or len(data)!=size+28:raise ValueError("TRB1 length")
    if zlib.crc32(data[:-4])!=struct.unpack_from("<I",data,len(data)-4)[0]:
        raise ValueError("RAW CRC")
    return w,h,ts

class Receiver(socketserver.ThreadingTCPServer):
    allow_reuse_address=True
    daemon_threads=True

class CaptureHandler(socketserver.StreamRequestHandler):
    def handle(self):
        self.connection.settimeout(8)
        out=None
        partial=None
        count=0
        complete=False
        last=None
        first=None
        maximum_gap=0
        dimensions=None
        try:
            header=self.rfile.readline(65536).decode().rstrip("\n")
            token,kind,stem,metadata=header.split(" ",3)
            if not hmac.compare_digest(token,self.server.token) or kind not in ("RAW","PCM","META","MOTION") or not re.fullmatch(r"TurtleCam_\d+",stem):
                self.connection.sendall(b"\x00")
                return
            suffix={"RAW":".traw","PCM":".wav","META":".csv","MOTION":"_motion.csv"}[kind]
            final=self.server.directory/(stem+suffix)
            partial=self.server.directory/(stem+suffix+".partial")
            if final.exists():self.connection.sendall(b"\x00");return
            # Reserve the name before acknowledging. Never overwrite another take.
            out=partial.open("xb")
            if kind=="PCM":
                channels=json.loads(metadata).get("channels",1)
                if channels not in (1,2):raise ValueError("Invalid channel count")
                wav=wave.open(out,"wb");wav.setnchannels(channels);wav.setsampwidth(2);wav.setframerate(48000)
            elif kind=="RAW":
                meta=self.server.directory/(stem+".json")
                with meta.open("x",encoding="utf-8") as file:json.dump(json.loads(metadata),file,indent=2)
            self.connection.settimeout(120 if kind in ("META","MOTION") else 8)
            self.connection.sendall(b"\x01")
            while True:
                n=struct.unpack(">I",exact(self.rfile,4))[0]
                if n==0:break
                if n>MAX_FRAME or shutil.disk_usage(self.server.directory).free<self.server.reserve+n:raise IOError("laptop reserve reached")
                data=exact(self.rfile,n)
                if kind=="RAW":
                    w,h,ts=frame_info(data)
                    if dimensions is None:dimensions=(w,h)
                    elif dimensions!=(w,h):raise ValueError("RAW dimensions changed")
                    if first is None:first=ts
                    if last is not None:
                        if ts<=last:raise ValueError("timestamp regression")
                        maximum_gap=max(maximum_gap,ts-last)
                    last=ts
                    position=out.tell()
                    try:out.write(data)
                    except OSError:
                        out.seek(position);out.truncate();raise
                    count+=1
                    self.connection.sendall(b"\x01")
                    if getattr(self.server,"interrupt_after",0)==count:raise IOError("Intentional transport interruption")
                elif kind=="PCM":
                    if n%(channels*2):raise ValueError("unaligned PCM")
                    wav.writeframesraw(data);count+=n
                else:out.write(data);count+=n
            if kind=="PCM":wav.close()
            out.flush();os.fsync(out.fileno());out.close();out=None
            partial.rename(final)
            complete=True
            self.connection.sendall(struct.pack(">q",count))
            print(f"Saved {final.name}: {count} {'frames' if kind=='RAW' else 'bytes'}, max gap {maximum_gap} ns",flush=True)
        except Exception as error:
            print(f"Remote interrupted after {count} complete units: {error}",flush=True)
            try:self.connection.sendall(struct.pack(">q",-1))
            except OSError:pass
        finally:
            if out is not None:
                if 'wav' in locals():
                    try:wav.close()
                    except Exception:pass
                out.close()
            if partial and not complete:
                print(f"Retained {partial.name}",flush=True)
                if kind=="RAW":
                    recovery=self.server.directory/(stem+".recovery.json")
                    recovery.write_text(json.dumps({"complete_frames":count,"first_sensor_ns":first,"last_sensor_ns":last,"max_gap_ns":maximum_gap,"reason":"interrupted; audio and metadata may contain extra samples"},indent=2),encoding="utf-8")

PAGE=r"""<!doctype html><meta charset=utf-8><title>TurtleCam Remote</title><style>
body{background:#121317;color:#eee;font:15px system-ui;margin:20px auto;max-width:1000px;padding:0 16px}
h1{font-size:22px}button,select,input{font:inherit;background:#26272d;color:#eee;border:1px solid #444;border-radius:8px;padding:10px;margin:4px}button{cursor:pointer}#grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:8px}.item{display:flex;flex-direction:column;background:#1a1b20;padding:8px;border-radius:8px}img{width:100%;object-fit:contain;touch-action:none}#status{color:#ffd45c}button.primary{background:#bd3434}
</style><h1>TurtleCam Remote</h1><div role=alert id=watchState>Waiting for heartbeat</div><button hidden id=quiet>Silence laptop</button><p id=status>Connecting</p><div>
<button class=primary onclick="cmd(1)">Record</button><button onclick="cmd(window.capturePhase===8?9:2)">Stop</button><button onclick="cmd(13)">Sony S-Log3</button><button onclick="cmd(14)">Output / monitor</button>
<button onclick="cmd(10)">Focus lock / unlock</button><button onclick="cmd(7)">Dim</button><button onclick="cmd(8)">Restore</button>
<label><input type=checkbox id=live>Live phone display</label><label><input id=low type=checkbox>320 × 180 · 10 fps max</label><label>Import LUT <input type=file id=lut accept=".cube,.png"></label></div>
<canvas id=preview width=640 height=360 style="width:100%;height:auto;transform:scaleY(-1);touch-action:none" hidden></canvas><div><label>ISO <input id=iso type=number min=0 step=1 value=200></label><button onclick="cmd(100000+Number(iso.value))">Set ISO</button><label>Exposure µs <input id=exposure type=number min=0 value=16667></label><button onclick="cmd(200000+Number(exposure.value))">Set shutter</button><button onclick="cmd(100000)">Auto exposure</button></div><div id=grid></div>
<script>
const base=location.pathname.replace(/\/$/,'');
const badge=document.getElementById('watchState'),quiet=document.getElementById('quiet');
quiet.onclick=()=>fetch(base+'/silence',{method:'POST'});
async function checkHeartbeat(){
    try{
        const body=await(await fetch(base+'/watch',{cache:'no-store'})).json();
        badge.textContent=body.message;
        badge.style.background=body.alert?'#a42228':'transparent';
        quiet.hidden=!body.ringing;
    }catch(e){badge.textContent='Laptop monitor unavailable';badge.style.background='#a42228';}
    setTimeout(checkHeartbeat,750);
}
checkHeartbeat();
async function post(command){let r=await fetch(base+'/command',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({command})});if(!r.ok)document.getElementById("status").textContent=await r.text();}
function cmd(n){post('CMD '+n)}
let fingerprint='';
async function poll(){try{let state=await(await fetch(base+'/state')).json();document.getElementById('status').textContent='Phase '+state.phase+' · '+state.frames+' frames · '+state.dropped+' dropped · focus '+state.focus+' · '+state.warning;
window.capturePhase=state.phase;let next=JSON.stringify(state.options);if(next!==fingerprint){fingerprint=next;grid.replaceChildren();for(const [key,item] of Object.entries(state.options)){let row=document.createElement('label');row.className='item';row.textContent=item.title;let sel=document.createElement('select');for(const opt of item.choices){let o=document.createElement('option');o.value=opt.index;o.textContent=opt.label;o.selected=opt.value===item.current;sel.append(o)}sel.onchange=()=>cmd(Number(key)*100+Number(sel.value));row.append(sel);grid.append(row)}}
}catch(e){document.getElementById('status').textContent=String(e)}}
const liveToggle=document.getElementById('live');
const previewImage=document.getElementById('preview');
const previewStatus=document.createElement('span');
liveToggle.closest('label').after(previewStatus);
let liveRequest;
const ctx=previewImage.getContext('2d',{alpha:false});
const lowMonitor=document.getElementById('low');
lowMonitor.onchange=()=>liveToggle.onchange();
async function streamLive(signal){
    const small=lowMonitor.checked;
    previewImage.width=small?320:640;
    previewImage.height=small?180:360;
    while(!signal.aborted){
        try{
            const response=await fetch(base+(small?'/low':'/live'),{signal,cache:'no-store'});
            if(!response.ok)throw Error('Camera unavailable');
            const reader=response.body.getReader();
            const image=ctx.createImageData(previewImage.width,previewImage.height);
            let offset=0,frames=0,start=performance.now();
            while(!signal.aborted){
                const {done,value}=await reader.read();
                if(done)break;
                let pos=0;
                while(pos<value.length){
                    const size=Math.min(image.data.length-offset,value.length-pos);
                    image.data.set(value.subarray(pos,pos+size),offset);
                    offset+=size;pos+=size;
                    if(offset===image.data.length){
                        ctx.putImageData(image,0,0);previewImage.hidden=false;offset=0;frames++;
                        const now=performance.now();
                        if(now-start>=1000){
                            previewStatus.textContent=' · '+image.width+' × '+image.height+' · Lossless RGBA · '+(frames*1000/(now-start)).toFixed(1)+' fps';
                            frames=0;start=now;
                        }
                    }
                }
            }
        }catch(e){if(signal.aborted)return}
        if(signal.aborted)return;
        previewStatus.textContent=' · Reconnecting…';
        await new Promise(resolve=>setTimeout(resolve,750));
    }
}
liveToggle.onchange=()=>{
    if(liveRequest)liveRequest.abort();
    previewImage.hidden=true;
    previewStatus.textContent='';
    if(liveToggle.checked){
        liveRequest=new AbortController();
        previewStatus.textContent=' · Connecting…';
        streamLive(liveRequest.signal);
    }
};
if(liveToggle.checked)liveToggle.onchange();
lut.onchange=async()=>{if(!lut.files.length)return;let r=await fetch(base+'/lut',{method:'POST',headers:{'Content-Type':'application/octet-stream'},body:lut.files[0]});if(!r.ok)document.getElementById('status').textContent=await r.text();};
preview.onclick=e=>{let b=preview.getBoundingClientRect();post('FOCUS '+Math.round((e.clientX-b.left)/b.width*10000)+' '+Math.round((e.clientY-b.top)/b.height*10000))};
setInterval(poll,700);poll();
</script>"""

class Heartbeat:
    """Track one authenticated recording. Missing transport is distinct from a stalled frame count."""
    def __init__(self):
        self.take=None
        self.last=None
        self.deadline=self.contact=self.ring_until=0
        self.message="Waiting for TurtleCam"
        self.alarm=""
        self.lock=threading.Lock()

    def trip(self,reason,now):
        if self.alarm!=reason:
            self.alarm=reason
            self.ring_until=now+60
            print("TurtleCam ALERT: "+reason,flush=True)

    def update(self,packet,now):
        with self.lock:
            if not re.fullmatch(r"[0-9]{1,20} (active|saving|idle|end) [0-9]{1,20} [0-9]{1,10}",packet):
                self.message="Phone unavailable"
                if self.take and now-self.contact>=4:
                    self.trip("Recording heartbeat lost. Check the phone or ADB connection.",now)
                return
            take,phase,count,limit=packet.split()
            self.contact=now
            if phase in ("idle","end"):
                if self.take:
                    if take!=self.take:
                        self.trip("Recorder restarted during a take",now)
                    elif count!="0":
                        self.trip({"1":"Storage limit","2":"Device too hot","5":"Recording stalled"}.get(count,"Recording interrupted"),now)
                    else:
                        self.alarm=""
                        self.ring_until=0
                self.take=None
                self.message="Connected · idle"
                return
            if self.take!=take or self.last!=(phase,count):
                if self.take!=take:print("Laptop watchdog armed",flush=True)
                self.deadline=now+int(limit)/1000
                self.last=(phase,count)
                self.take=take
                self.alarm=""
                self.ring_until=0
            elif now>=self.deadline:
                self.trip("Recording stalled. No new saved frames.",now)
            self.message=f"Watching · {phase} · {count} saved frames"

    def status(self):
        with self.lock:
            return dict(message=self.alarm or self.message,alert=bool(self.alarm),ringing=time.monotonic()<self.ring_until)

    def silence(self):
        with self.lock:self.ring_until=0

    def run(self,token,stop,sound=True):
        next_beep=0
        while not stop.is_set():
            try:packet=request(token,"WATCH")
            except (OSError,ValueError):packet=""
            now=time.monotonic()
            self.update(packet,now)
            if sound and now>=next_beep and self.status()["ringing"]:
                next_beep=now+4
                if os.name=="nt":
                    import winsound
                    try:winsound.MessageBeep(winsound.MB_ICONEXCLAMATION)
                    except RuntimeError:print(chr(7),end="",flush=True)
                else:print(chr(7),end="",flush=True)
            stop.wait(.5)


class Dashboard(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def reply(self,status,content_type,body):
        self.send_response(status);self.send_header("Content-Type",content_type);self.send_header("Cache-Control","no-store");self.end_headers();self.wfile.write(body)
    def do_GET(self):
        prefix="/"+self.server.token
        route=self.path.split("?")[0]
        try:
            if route==prefix or route==prefix+"/":self.reply(200,"text/html; charset=utf-8",PAGE.encode())
            elif route==prefix+"/watch":self.reply(200,"application/json",json.dumps(self.server.watch.status()).encode())
            elif route==prefix+"/state":self.reply(200,"application/json",json.dumps(snapshot(self.server.token)).encode())
            elif route in (prefix+"/live",prefix+"/low"):
                with socket.create_connection(("127.0.0.1",CONTROL_PORT),timeout=5) as phone:
                    phone.sendall((self.server.token+(" LIVE_LOW\n" if route.endswith("/low") else " LIVE\n")).encode())
                    self.send_response(200)
                    self.send_header("Content-Type","application/octet-stream")
                    self.send_header("Cache-Control","no-store")
                    self.send_header("Connection","close")
                    self.end_headers()
                    while True:
                        chunk=phone.recv(131072)
                        if not chunk:break
                        self.wfile.write(chunk)
            else:self.reply(404,"text/plain",b"Not found")
        except (ConnectionError,TimeoutError):return
        except Exception as error:self.reply(503,"text/plain",str(error).encode())
    def do_POST(self):
        if self.path=="/"+self.server.token+"/silence":
            self.server.watch.silence()
            self.reply(200,"text/plain",b"OK")
            return
        if self.path=="/"+self.server.token+"/lut" and self.headers.get("Content-Type")=="application/octet-stream":
            try:
                count=int(self.headers["Content-Length"])
                if not 0<count<16777216:raise ValueError("Invalid LUT size")
                result=upload_lut(self.server.token,self.rfile.read(count))
                self.reply(200 if result=="OK" else 400,"text/plain",result.encode())
            except Exception as error:self.reply(400,"text/plain",str(error).encode())
            return
        if self.path!="/"+self.server.token+"/command" or self.headers.get("Content-Type")!="application/json":
            self.reply(403,"text/plain",b"Forbidden");return
        try:
            count=int(self.headers["Content-Length"])
            if not 0<count<1024:raise ValueError("Invalid command size")
            command=json.loads(self.rfile.read(count))["command"]
            if not re.fullmatch(r"(CMD \d{1,6}|FOCUS \d{1,5} \d{1,5})",command):raise ValueError("Invalid command")
            result=request(self.server.token,command)
            self.reply(200 if result=="OK" else 400,"text/plain",result.encode())
        except Exception as error:self.reply(400,"text/plain",str(error).encode())

def serve(args):
    token=secrets.token_hex(32)
    if args.resume:
        session=json.loads(SESSION.read_text())
        if session["serial"]!=args.serial or not re.fullmatch("[a-f0-9]{64}",session["token"]):
            raise ValueError("Invalid paired session")
        token=session["token"]
    destination=Path(args.output).resolve();destination.mkdir(parents=True,exist_ok=True)
    SESSION.parent.mkdir(parents=True,exist_ok=True)
    receiver=Receiver(("127.0.0.1",DATA_PORT),CaptureHandler)
    receiver.token=token;receiver.directory=destination;receiver.reserve=args.reserve_gib*1024**3;receiver.interrupt_after=args.interrupt_after
    dashboard=ThreadingHTTPServer(("127.0.0.1",HTTP_PORT),Dashboard)
    dashboard.token=token;dashboard.serial=args.serial
    dashboard.watch=Heartbeat()
    stop=threading.Event()
    adb(args.serial,"reverse",f"tcp:{DATA_PORT}",f"tcp:{DATA_PORT}")
    adb(args.serial,"forward",f"tcp:{CONTROL_PORT}",f"tcp:{CONTROL_PORT}")
    if args.resume:
        pass
    elif args.manual_pair:
        pairing=ROOT/"build"/"remote-pairing.txt"
        pairing.write_text(token,encoding="utf-8")
        print(f"Import this one-time pairing file in TurtleCam: {pairing}",flush=True)
    else:
        adb(args.serial,"shell","run-as dev.turtle.cam sh -c 'cat > files/remote-token'",input=token.encode())
        adb(args.serial,"shell","am","force-stop","dev.turtle.cam")
    if not args.resume:adb(args.serial,"shell","am","start","-W","-n","dev.turtle.cam/.Capture")
    SESSION.write_text(json.dumps({"token":token,"serial":args.serial}),encoding="utf-8")
    threading.Thread(target=dashboard.watch.run,args=(token,stop,not args.silent_watch),daemon=True).start()
    def report_capacity():
        # A slow disk query must never delay the recording heartbeat.
        while not stop.is_set():
            try:
                available=max(0,shutil.disk_usage(destination).free-receiver.reserve)
                if request(token,f"SPACE {available}")=="INVALID":return
            except OSError:
                pass
            stop.wait(2)
    threading.Thread(target=report_capacity,daemon=True).start()
    threading.Thread(target=receiver.serve_forever,daemon=True).start()
    try:
        print(f"Remote dashboard: http://127.0.0.1:{HTTP_PORT}/{token}/",flush=True)
        print(f"Recording destination: {destination}",flush=True)
        dashboard.serve_forever()
    except KeyboardInterrupt:pass
    finally:
        stop.set()
        receiver.shutdown();receiver.server_close();dashboard.server_close()
        SESSION.unlink(missing_ok=True)
        adb(args.serial,"reverse","--remove",f"tcp:{DATA_PORT}")
        adb(args.serial,"forward","--remove",f"tcp:{CONTROL_PORT}")

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    sub=parser.add_subparsers(dest="action",required=True)
    server=sub.add_parser("serve")
    server.add_argument("--serial",required=True)
    server.add_argument("--silent-watch",action="store_true",help="Disable laptop sounds, keep visual alerts")
    server.add_argument("--resume",action="store_true",help="Resume the existing paired dashboard session")
    server.add_argument("--output",default=str(ROOT/"build"/"remote-captures"))
    server.add_argument("--reserve-gib",type=int,default=1)
    server.add_argument("--interrupt-after",type=int,default=0,help="Test only: interrupt RAW after the specified verified frame count")
    server.add_argument("--manual-pair",action="store_true",help="Generate a pairing document instead of using debug run-as")
    control=sub.add_parser("control");control.add_argument("command",nargs="+")
    args=parser.parse_args()
    if args.action=="serve":serve(args)
    else:
        token=json.loads(SESSION.read_text())["token"]
        if args.command==["SNAP"]:print(json.dumps(snapshot(token),indent=2))
        else:print(request(token," ".join(args.command)))

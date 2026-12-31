package dev.turtle.cam;

import android.Manifest;
import android.app.NativeActivity;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.hardware.camera2.*;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.media.MediaRecorder;
import android.media.Image;
import android.media.ImageReader;
import android.graphics.ImageFormat;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.IOException;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class Capture extends NativeActivity {
    static { System.loadLibrary("turtlecam"); }
    static native boolean appendRaw(int fd,java.nio.ByteBuffer data,int width,int height,int stride,long timestamp,boolean packed,boolean half,boolean compress);
    private volatile int rawResult,burstLength;
    private ParcelFileDescriptor rawFd;
    private Uri rawUri;
    private final HandlerThread worker = new HandlerThread("Capture",android.os.Process.THREAD_PRIORITY_DISPLAY);
    private Handler queue,relay;
    private final HandlerThread relayWorker=new HandlerThread("PreviewRelay",android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final Object relayLock=new Object();
    private GpuPreview preview;
    private final Runnable previewStats=new Runnable(){
        public void run(){
            long saved=recorder!=null?recorder.frames():writer!=null?writer.savedFrames():encoder!=null?encoder.muxedFrames():rawCount;
            beat(saved);
            Log.i("TurtleCam","Preview/s camera="+preview.cameraFrames.getAndSet(0)
                +" uploads="+preview.monitorUploads.getAndSet(0)+" savedTotal="+saved
                +" draws="+preview.renderedFrames.getAndSet(0)+" background="+backgroundTake+" visible="+(foreground && hasSurface));
            queue.postDelayed(this,1000);
        }
    };
    private final SafetyPoll safetyPoll=new SafetyPoll();
    private final class SafetyPoll implements Runnable{
        long thermalAt,batteryAt;
        boolean hot,critical;
        public void run(){
            int phase=status&255;
            if(phase!=3 && phase!=8 && phase!=2)return;
            long now=SystemClock.elapsedRealtime();

            if(now>=thermalAt){
                thermalAt=now+1000;
                int severity=getSystemService(PowerManager.class).getCurrentThermalStatus();
                if(encoder!=null)encoder.thermalLimit=Profile.throttlePreview(encoder.thermalLimit,severity,heatForecast);
                hot=severity>=PowerManager.THERMAL_STATUS_SEVERE;
            }
            if(now>=batteryAt){
                batteryAt=now+5000;
                BatteryManager power=getSystemService(BatteryManager.class);
                batteryPercent=power.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                critical=Profile.criticalBattery(batteryPercent,power.isCharging());
            }
            if(recording || encoder!=null)safetyMargin=Math.max(safetyMargin,2*videoBytesPerSecond());
            boolean low=!(phase==8 && remoteRaw) && Environment.getExternalStorageDirectory().getUsableSpace()<reserve()+safetyMargin;
            if((hot || critical || low) && (recording || phase==8 && reader!=null)){
                manualStop=false;
                stopCause=hot?RecordingWatch.HEAT:low?RecordingWatch.STORAGE:RecordingWatch.FAILURE;
                warning=hot?"Stopped · device hot":low?"Stopped · storage reserve":"Stopped · critical battery";
                try{
                    if(recording)finishTake(true);
                    else if(rawCount>0)saveRaw();
                    else exchange(9);
                }catch(Exception e){fail(e);}
                return;
            }
            queue.postDelayed(this,500);
        }
    };
    private long safetyMargin;
    private void beginStats(){
        queue.removeCallbacks(safetyPoll);
        safetyPoll.thermalAt=safetyPoll.batteryAt=0;
        safetyMargin=videoBytesPerSecond()*2;
        queue.postDelayed(safetyPoll,500);
        queue.removeCallbacks(previewStats);
        preview.renderedFrames.set(0);
        preview.cameraFrames.set(0);
        preview.monitorUploads.set(0);
        queue.postDelayed(previewStats,1000);
    }
    private volatile android.graphics.SurfaceTexture input;
    private volatile boolean foreground,hasSurface;
    private boolean prompted;
    private volatile boolean backgroundTake;
    private volatile ImageReader offscreen;
    private android.media.ImageWriter viewfinder;
    private int outstanding;
    private long retryViewfinderAt;
    private void detachViewfinder(){
        if(viewfinder!=null){viewfinder.close();viewfinder=null;}
        outstanding=0;
        retryViewfinderAt=0;
    }
    private void previewFrame(ImageReader source){
        synchronized(relayLock){forwardLatest(source);}
    }
    private void forwardLatest(ImageReader source){
        if(source!=offscreen)return;
        try(Image frame=source.acquireLatestImage()){
            if(frame==null || !foreground || !hasSurface || surface==null)return;
            // Direct Log already supplies the graded preview. Keep the ISP
            // stream drained, forwarding it only for startup and fallback.
            if(preview.hasLiveMonitor() || SystemClock.elapsedRealtime()<retryViewfinderAt)return;
            if(viewfinder==null){
                viewfinder=android.media.ImageWriter.newInstance(surface,3,ImageFormat.PRIVATE);
                viewfinder.setOnImageReleasedListener(w->{
                    synchronized(relayLock){if(w==viewfinder && outstanding>0)outstanding--;}
                },relay);
            }
            // SurfaceTexture holds its current frame. Leave room for one more.
            if(outstanding>=2)return;
            viewfinder.queueInputImage(frame);
            outstanding++;
        }catch(RuntimeException e){
            Log.w("TurtleCam","Preview relay unavailable, retrying",e);
            detachViewfinder();
            retryViewfinderAt=SystemClock.elapsedRealtime()+1000;
        }
    }
    private volatile boolean backgroundEnabled;
    private void explainBackground(){
        if(!foreground || isDestroyed())return;
        if(!granted(Manifest.permission.POST_NOTIFICATIONS)){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},21);
            return;
        }
        if(getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()))return;
        new android.app.AlertDialog.Builder(this).setTitle("Allow unrestricted battery use?")
            .setMessage("For long takes, open Battery and choose Unrestricted or No restrictions for TurtleCam. Start recording here, then press Home or the power button. Use the recording notification to stop.")
            .setNegativeButton("Later",null).setPositiveButton("App settings",(d,w)->{
                try{startActivity(new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:"+getPackageName())));}
                catch(RuntimeException e){Toast.makeText(this,"Open Settings → Apps → TurtleCam → Battery",Toast.LENGTH_LONG).show();}
            }).show();
    }
    private void armBackground()throws Exception{
        if(!foreground || !granted(Manifest.permission.POST_NOTIFICATIONS) ||
            !getSystemService(android.app.NotificationManager.class).areNotificationsEnabled())
            throw new IOException("Enable notifications for background Stop");
        // A persistent camera target survives destruction of the window. Forward
        // only the newest frame to the current viewfinder while it is visible.
        offscreen=ImageReader.newInstance(viewSize.getWidth(),viewSize.getHeight(),ImageFormat.PRIVATE,4,
            android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE);
        offscreen.setOnImageAvailableListener(this::previewFrame,relay);
        backgroundTake=true;
        CaptureService.arm(this,controls.get(14)==1 && granted(Manifest.permission.RECORD_AUDIO));
        Log.i("TurtleCam","Background recording with live preview "+size);
    }
    void backgroundFailure(Exception cause){
        queue.post(()->{if(backgroundTake)fail(new IOException("Background service unavailable",cause));});
    }
    private void disarmBackground(){
        if(preview!=null)preview.resetMonitor();
        synchronized(relayLock){
            detachViewfinder();
            if(offscreen!=null){offscreen.close();offscreen=null;}
        }
        if(backgroundTake){
            backgroundTake=false;
            CaptureService.disarm(this);
        }
    }
    private volatile int status;
    private int lostSinceFrame;
    private volatile int cameraIndex;
    private int displayKey=-1;
    private RemoteLink remoteLink;
    private RemoteLink.Sink remoteSink;
    private boolean remoteRaw;
    private int takeFps=24;
    private long nextRemoteSample;
    private volatile int focusState; // 0 continuous, 1 scanning, 2 acquired, 3 locked, 4 failed
    private boolean focusLock, focusUnlockedForTake;
    private Object focusTriggerTag;
    private long focusTriggerFrame;
    private Float meteredDistance,heldDistance;
    private android.hardware.camera2.params.MeteringRectangle focusRegion;
    private CaptureRequest.Builder sensorRequest;
    private CameraCaptureSession.CaptureCallback sensorCallback;
    private boolean takingSensorVideo(){return (status&255)==8 && continuous;}
    private boolean takingVideo(){return (status&255)==3 || takingSensorVideo();}
    private CaptureRequest.Builder liveBuilder(){return (status&255)==8?sensorRequest:active;}
    private CameraCaptureSession.CaptureCallback liveCallback(){return (status&255)==8?sensorCallback:meter;}
    private MotionCrop cropMotion;
    private float logTarget=1;
    private float zoomRatio=1,zoomTarget=1;
    private final Runnable zoomFrame=new Runnable(){
        public void run(){
            if(!focusReady())return;
            if(controls.mode()==Profile.LOG){
                float z=cropMotion.zoom;
                cropMotion.zoom=Math.abs(z-logTarget)<.002f?logTarget:z+(logTarget-z)*.32f;
                if(!preview.fromRaw || !preview.clean)preview.logCrop=cropMotion.zoom*(controls.get(90)==1?1f/(1-controls.get(92)*.01f):1);
                if(cropMotion.zoom!=logTarget)queue.postDelayed(this,Math.max(16,1000/controls.get(11)));
                return;
            }
            if((status&255)==8)return;
            float next=zoomRatio+(zoomTarget-zoomRatio)*.38f;
            zoomRatio=Math.abs(next-zoomTarget)<.003f?zoomTarget:next;
            try{updateLiveRequest();}
            catch(CameraAccessException | IllegalStateException e){Log.w("TurtleCam","Zoom unavailable",e);return;}
            if(zoomRatio!=zoomTarget)queue.postDelayed(this,Math.max(16,1000/controls.get(11)));
        }
    };
    public void setZoom(float ratio,boolean commit){
        if(!Float.isFinite(ratio))return;
        queue.post(()->{zoomMove++;setZoomTarget(ratio,commit);});
    }
    private void setZoomTarget(float ratio,boolean commit){
        if(focusReady() && controls.mode()==Profile.LOG){
            logTarget=Math.max(1,Math.min(4,ratio));
            if(commit)controls.prefs.edit().putFloat("logZoom."+cameraIndex,logTarget).apply();
            if(!queue.hasCallbacks(zoomFrame))queue.post(zoomFrame);
            updateMenu();
            return;
        }
        if(!focusReady() || (controls.mode()!=Profile.VIDEO && controls.mode()!=Profile.INTERVAL))return;
        Range<Float> range=characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        if(range==null)return;
        zoomTarget=range.clamp(ratio);
        // Keep the legacy preset readout synchronized for older remote clients.
        List<Integer> presets=controls.choices.get(22);
        if(presets!=null && !presets.isEmpty()){
            int nearest=Collections.min(presets,Comparator.comparingDouble(v->Math.abs(v/10f-zoomTarget)));
            controls.values.put(22,nearest);
        }
        if(commit)controls.prefs.edit().putFloat("continuousZoom."+device.getId(),zoomTarget).apply();
        if(!queue.hasCallbacks(zoomFrame))queue.post(zoomFrame);
        updateMenu();
    }
    private boolean focusReady(){
        int phase=status&255;
        return session!=null && !(session instanceof CameraConstrainedHighSpeedCaptureSession) && liveBuilder()!=null && (phase==1 || phase==5 || takingVideo());
    }
    private int observedAf=-1;
    private void resumeAutoFocus(Object scan){
        if(scan!=focusTriggerTag || focusLock || controls.get(23)>=0)return;
        focusState=0;focusRegion=null;focusTriggerTag=null;heldDistance=null;
        if(!focusReady())return; // A replacement session will apply the cleared state.
        try{
            submitFocusTrigger(liveBuilder(),CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
        }catch(Exception e){Log.w("TurtleCam","AF cancel",e);}
        try{updateLiveRequest();}catch(Exception e){Log.w("TurtleCam","AF resume",e);}
    }
    private void focusResult(TotalCaptureResult result){
        Integer mode=result.get(CaptureResult.CONTROL_AF_MODE);
        if(mode!=null && mode!=observedAf){
            observedAf=mode;
            Log.i("TurtleCam","Sensor AF mode="+mode+" distance="+result.get(CaptureResult.LENS_FOCUS_DISTANCE));
        }
        if(focusState!=1)return;
        // A result from the prior sweep can still arrive after a new tap.
        // Wait for this START request before reading the lens state.
        if(result.getRequest().getTag()==focusTriggerTag){
            focusTriggerFrame=result.getFrameNumber();
        }
        if(result.getFrameNumber()<focusTriggerFrame)return;
        Integer state=result.get(CaptureResult.CONTROL_AF_STATE);
        if(Objects.equals(state,CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED)){
            focusState=focusLock?3:2;
            Object scan=focusTriggerTag;
            if(!focusLock)queue.postDelayed(()->resumeAutoFocus(scan),700);
            Log.i("TurtleCam","AF acquired lock="+focusLock+" distance="+result.get(CaptureResult.LENS_FOCUS_DISTANCE));
        }else if(Objects.equals(state,CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)){
            focusState=4;focusLock=false;Log.i("TurtleCam","AF not acquired");
            Object scan=focusTriggerTag;
            queue.postDelayed(()->resumeAutoFocus(scan),300);
        }
    }
    public void focusAt(int normalizedX,int normalizedY){focusAt(normalizedX,normalizedY,false);}
    public void focusAndExposureAt(int normalizedX,int normalizedY){focusAt(normalizedX,normalizedY,true);}
    private void focusAt(int normalizedX,int normalizedY,boolean lock){
        queue.post(()->{
            if(!focusReady())return;
            android.graphics.Rect sensor=characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if(sensor==null || !Controls.has(characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),CaptureRequest.CONTROL_AF_MODE_AUTO))return;
            float x=normalizedX/10000f*preview.getWidth(),y=normalizedY/10000f*preview.getHeight();
            int h=preview.frameH,w=preview.frameW;
            if(w<=0 || h<=0)return;
            float u=(x-preview.frameX)/w,v=(y-(preview.getHeight()-h)/2f)/h;
            if(u<0 || u>1 || v<0 || v>1)return;
            float dx=u-.5f,dy=.5f-v;
            double radians=Math.toRadians(preview.degrees+(preview.inverted?180:0));
            float sx=(float)(dx*Math.cos(radians)-dy*Math.sin(radians));
            float sy=(float)(dx*Math.sin(radians)+dy*Math.cos(radians));
            float scale=controls.mode()==Profile.LOG?preview.logCrop*preview.effectiveMagnify():Math.max(1f,((status&255)==8?1f:zoomRatio))*preview.effectiveMagnify();
            int cx=(int)(sensor.centerX()+sx*sensor.width()*preview.framing.sensorX/scale);
            int cy=(int)(sensor.centerY()-sy*sensor.height()*preview.framing.sensorY/scale);
            int rw=Math.max(2,sensor.width()/10),rh=Math.max(2,sensor.height()/10);
            int left=Math.max(sensor.left,Math.min(cx-rw/2,sensor.right-rw));
            int top=Math.max(sensor.top,Math.min(cy-rh/2,sensor.bottom-rh));
            focusRegion=new android.hardware.camera2.params.MeteringRectangle(left,top,rw,rh,1000);
            if(lock){
                focusLock=true;
                focusUnlockedForTake=false;
                if(lowIso>0 && iso>0 && shutterUs>0){
                    temporaryExposure=true;
                    heldIso=iso;
                    heldNs=shutterUs*1000L;
                    fallbackLock=false;
                }else if(Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE))){
                    fallbackLock=true;
                }
            }else if(takingVideo() && controls.get(69)==1 && !focusUnlockedForTake)focusLock=true;
            try{triggerFocus();}catch(Exception e){warning="Focus unavailable";Log.w("TurtleCam","Tap AF",e);}
        });
    }
    private void triggerFocus()throws CameraAccessException{
        controls.values.put(23,-1);
        controls.prefs.edit().putInt("c23",-1).apply();
        focusState=1;
        focusTriggerTag=new Object();
        focusTriggerFrame=Long.MAX_VALUE;
        Object scan=focusTriggerTag;
        queue.postDelayed(()->{
            if(focusTriggerTag!=scan || focusState!=1 || !focusReady())return;
            focusState=4;
            focusLock=false;
            warning="Focus timed out · tap to retry";
            resumeAutoFocus(scan);
        },Math.max(500,Math.min(8000,controls.get(88))));
        focusRamp=null;
        heldDistance=null;
        CaptureRequest.Builder request=liveBuilder();
        applyExposure(request);
        submitFocusTrigger(request,CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
        submitFocusTrigger(request,CaptureRequest.CONTROL_AF_TRIGGER_START);
        updateLiveRequest();
        updateMenu();
        Log.i("TurtleCam","AF trigger region="+focusRegion);
    }
    private void submitFocusTrigger(CaptureRequest.Builder request,int trigger)throws CameraAccessException{
        request.set(CaptureRequest.CONTROL_AF_TRIGGER,trigger);
        Object previous=request.build().getTag();
        if(trigger==CaptureRequest.CONTROL_AF_TRIGGER_START)request.setTag(focusTriggerTag);
        try{session.capture(request.build(),liveCallback(),queue);}
        finally{
            request.setTag(previous);
            request.set(CaptureRequest.CONTROL_AF_TRIGGER,CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
        }
    }
    private void toggleFocusLock(){
        if(!focusReady() || !Controls.has(characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),CaptureRequest.CONTROL_AF_MODE_AUTO))return;
        try{
            if(focusLock || takingVideo() && controls.get(69)==1 && !focusUnlockedForTake && focusState==0){
                focusUnlockedForTake=takingVideo();
                if(temporaryExposure){
                    temporaryExposure=false;
                    heldIso=0;
                    fallbackLock=false;
                }
                focusLock=false;focusState=0;focusRegion=null;
                heldDistance=null;
                submitFocusTrigger(liveBuilder(),CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                updateLiveRequest();
            }else{
                focusUnlockedForTake=false;
                focusLock=true;
                if(focusState==2)focusState=3;
                else triggerFocus();
            }
            Log.i("TurtleCam","Focus lock requested="+focusLock+" state="+focusState);
        }catch(Exception e){focusLock=false;focusState=4;warning="Focus lock unavailable";}
    }
    private int cameraCount;
    private String physicalLens;
    private final Set<String> unavailableLenses=new HashSet<>();
    private OutputConfiguration cameraOutput(Surface surface){
        OutputConfiguration config=new OutputConfiguration(surface);
        if(physicalLens!=null)config.setPhysicalCameraId(physicalLens);
        return config;
    }
    private void rejectLens(int displayRotation){
        unavailableLenses.add(physicalLens);
        cameraIndex=0;
        controls.prefs.edit().putInt("cameraIndex",0).apply();
        warning="Lens unavailable · using primary camera";
        open(displayRotation);
    }
    private boolean continuous;
    private long reserve(){return Math.max(256,controls.get(35)==0?controls.prefs.getInt("reserveMiB",1024):controls.get(35))*1048576L;}
    private final MotionLog motion=new MotionLog();
    private Controls controls;
    private volatile String bayerGraph="",heatLabel="";
    private String currentStem;
    private long nextHeat;
    private float heatForecast=Float.NaN;
    private String acknowledgedRisk="";
    private long confirmUntil;
    private boolean readyToRecord(long bytesPerSecond){
        BatteryManager power=getSystemService(BatteryManager.class);
        batteryPercent=power.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if(Profile.criticalBattery(batteryPercent,power.isCharging())){
            warning="Critical battery · connect power before recording";
            userBenchmark=false;benchSeconds=benchMode=0;waitingForAe=false;publish(1);return false;
        }
        if(waitingForAe || benchSeconds!=0)return true;
        updateHeat();
        int risk=Profile.risk(heatForecast,getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE,
                Environment.getExternalStorageDirectory().getUsableSpace()-reserve(),bytesPerSecond);
        String route=routeKey();
        // This chip advertised UHD Main10 but repeatedly saturated the copy path.
        // Let a clean pilot on the exact lens/settings override the conservative hint.
        int height=controls.get(71);
        long outputPixels=rawSize==null?0:(long)RawEncoder.outputWidth(height,rawSize.getWidth())
            *RawEncoder.outputHeight(height,rawSize.getHeight());
        if(batteryPercent>3 && batteryPercent<=10 && !power.isCharging())risk|=8;
        boolean slow=controls.mode()==Profile.LOG && controls.prefs.getBoolean("slowRate."+route,
                "SM7635".equalsIgnoreCase(Build.SOC_MODEL) && outputPixels>=3840L*1600 && controls.get(11)>15);
        if(slow && !controls.prefs.getBoolean("muteDropWarning",false))risk|=4;
        slow=(risk&4)!=0;
        String key=risk+"."+route+"."+reserve();
        long now=SystemClock.elapsedRealtime();
        if(risk==0 || now<confirmUntil && key.equals(acknowledgedRisk)){confirmUntil=0;return true;}
        acknowledgedRisk=key;confirmUntil=now+8000;
        warning=((risk&8)!=0?"Low battery · ":"")+((risk&1)!=0?"Low thermal headroom · ":"")+((risk&2)!=0?"Storage below ~15 s · ":"")
                +(slow?"Frame drops likely. Try lower resolution · ":"")+"REC again within 8 s";
        publish(1);
        return false;
    }
    private void updateHeat(){
        long now=SystemClock.elapsedRealtime();
        if(now<nextHeat)return;
        nextHeat=now+11000;
        PowerManager manager=getSystemService(PowerManager.class);
        float heat=manager.getThermalHeadroom(10);
        heatForecast=heat;
        batteryPercent=getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        heatLabel=Float.isFinite(heat)?"Heat "+Math.round(100*heat)+"%":"Thermal level "+manager.getCurrentThermalStatus();
    }
    private void reserveDialog(){
        EditText text=new EditText(this);
        text.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        text.setText(String.valueOf(controls.prefs.getInt("reserveMiB",1024)));
        new android.app.AlertDialog.Builder(this).setTitle("Keep free in MiB").setView(text)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",(d,i)->{
                try{
                    int mib=Integer.parseInt(text.getText().toString());
                    if(mib<256 || mib>1048576)throw new NumberFormatException();
                    queue.post(()->{
                        if(recording || reader!=null)return;
                        controls.prefs.edit().putInt("reserveMiB",mib).putInt("c35",0).apply();
                        controls.values.put(35,0);
                        updateMenu();
                        warning="Keep free "+mib+" MiB";
                    });
                }catch(NumberFormatException e){warning="Enter 256 through 1048576 MiB";}
            }).show();
    }
    private volatile String menu="";
    private volatile int freeMinutes,level;
    private volatile String warning="";
    private volatile boolean displayInterrupted;
    private long nextStorage;
    void streamPreview(java.io.OutputStream out,boolean low)throws Exception{if(foreground && hasSurface)preview.stream(out,low);}
    private volatile int uiCheck;
    private volatile boolean checkNextLog;
    synchronized boolean checkPanel(int target){
        if(!isDebuggableBuild() || !foreground || target<0 || target>22)return false;
        if(target==20){checkNextLog=true;return true;}
        int phase=status&255;
        if(target!=19 && phase!=1 && phase!=5)return false;
        uiCheck=((uiCheck/100+1)*100)+target;return true;
    }
    private volatile boolean videoCounters;
    private volatile int videoFrames,videoSeconds,videoDrops;
    private void updateVideoCounters(){
        videoFrames=(int)recorder.frames();
        videoSeconds=recorder.seconds();
        videoDrops=recorder.drops();
    }
    public String snapshot(){
        String warning=this.warning;
        if(warning.isEmpty() && displayInterrupted)warning="Display changed during recording · check clip library";
        boolean video=videoCounters;
        if(video && warning.isEmpty() && videoDrops>0)warning="Video · "+videoDrops+" estimated drops";
        if(warning.isEmpty() && (status&255)==8)warning=bayerGraph+" "+heatLabel;
        return status+";"+iso+";"+shutterUs+";"+manualIso+";"+manualUs+";"+lowIso+";"+highIso+";"+lowUs+";"+highUs+";"+(video?videoFrames:rawSize==null?-1:rawCount)+";"+burstLength+";"+rawResult+";"+freeMinutes+";"+level+";"+warning+";"+(video?videoSeconds:rawSeconds)+";"+remainingSeconds+";"+(video?videoDrops:rawDropped)+";"+focusState+";"+measuredRate+";-4,"+measuredFps+","+preview.clipPermille+","+(preview.sensorClip()?1:0)+","+(heldIso>0 || fallbackLock?1:0)+";-6,"+(controls.convert25?1:0)+";-5,"+uiCheck+";-10,"+(controls.prefs.getBoolean("muteDropWarning",false)?1:0)+";-16,"+preview.sourceStatus(controls.mode()==Profile.LOG)+";-15,"+(showLevel?1:0)+","+preview.tilt+";-17,"+(preview.graded?2:preview.gradeOutput && (preview.look==2?preview.custom:preview.displayLut)!=null?1:0)+";-14,"+(preview.clean?1:0)+";-13,"+clipThumbnail+";-12,"+(hasRecommended?1:0)+";-11,"+Math.max(0,(recordDeadline-SystemClock.elapsedRealtime()+999)/1000)+";-7,"+physicalAngle+","+((physicalAngle-angleAtRecord+360)%360)+";-9,"+batteryPercent+","+Math.round(heatForecast*100)+","+(Float.isFinite(heatForecast)?1:0)+";"+menu;
    }
    private String lensLabels="";
    private volatile int measuredFps;
    private long fpsStart;
    private int fpsFrames;
    private void updateMenu(){
        StringBuilder b=new StringBuilder();
        hasRecommended=controls.prefs.getBoolean(recommendationKey()+"passed",false);
        controls.choices.forEach((key,options)->{
            b.append(key).append(',').append(controls.get(key));
            for(int x:options)b.append(',').append(x);
            b.append(';');
        });
        if(rawSize!=null && controls.get(36)==1){
            int w=rawSize.getWidth(),h=rawSize.getHeight(),crop=controls.get(61);
            int format=controls.output();
            if(format==1 && crop!=0)h=Math.min(h,crop==2?w*100/239:w*9/16)/8*8;
            int fps=controls.get(50)==1 && controls.get(51)>0?controls.get(51):controls.get(11);
            int scale=1<<controls.get(45);
            long rate=format>=2?controls.get(13)*125000L:
                ((long)w*h*(format==1?5:8)/4/scale/scale+24)*fps;
            b.append("0,").append((rate+999999)/1000000).append(';');
        }
        b.append("-1,").append(rawSize==null?0:rawSize.getWidth()).append(',').append(rawSize==null?0:rawSize.getHeight()).append(';');
        b.append("-2,").append(size.getWidth()).append(',').append(size.getHeight()).append(';');
        b.append("-3,").append(preview.custom!=null?1:0).append(';');
        Range<Float> zoom=characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        boolean log=controls.mode()==Profile.LOG;
        boolean horizon=log && controls.get(90)==1 && controls.get(100)>0;
        if(horizon!=correctHorizon){
            correctHorizon=horizon;
            runOnUiThread(this::updateLevelSensor);
        }
        cropMotion.enable(log && controls.get(90)==1);
        preview.logCrop=log?cropMotion.zoom*(controls.get(90)==1?1f/(1-controls.get(92)*.01f):1):1;
        if(log){
            b.append("-8,").append(Math.round(1000*logTarget)).append(",1000,4000;");
            if(rawSize!=null){
                double limit=Math.min((double)rawSize.getWidth()/RawEncoder.outputWidth(controls.get(71),rawSize.getWidth()),
                    (double)rawSize.getHeight()/RawEncoder.outputHeight(controls.get(71),rawSize.getHeight()));
                if(controls.get(90)==1)limit*=1-controls.get(92)*.01;
                b.append("-18,").append(Math.round(limit*1000)).append(';');
            }
        }
        else if(zoom!=null)b.append("-8,").append(Math.round(1000*zoomTarget)).append(',')
            .append(Math.round(1000*zoom.getLower())).append(',').append(Math.round(1000*zoom.getUpper())).append(';');
        b.append("-19,").append(controls.prefs.getBoolean("fragments",false)?1:0).append(';');
        menu=b.append(lensLabels).toString();
        preview.clipping=controls.get(74)==1;
        nextStorage=0;
        preview.monitor=controls.get(16);
        preview.scope=controls.get(33);
        preview.threshold=controls.get(17)*.01f;
        preview.grid=controls.get(18);
        preview.guide=controls.get(19);
        preview.inverted=inverted;
        preview.degrees=(rotation+extraRotation())%360;
        preview.tint=controls.get(41);
        int selectedTransfer=controls.get(56)==1?controls.get(57):controls.get(73);
        preview.monitorTransfer=log && (selectedTransfer==1 || selectedTransfer==2)?selectedTransfer:0;
        preview.look=controls.get(43);
        preview.gradeOutput=controls.mode()==Profile.LOG && controls.get(56)==0 &&
            ((preview.look==2 && preview.custom!=null) || (preview.look==6 && controls.get(73)==0) || (preview.look==7 && controls.get(73)==1) || (preview.look==8 && controls.get(73)==5));
        if(preview.look>=6)try{
            int key=preview.look*100+controls.get(46);
            if(displayKey!=key){preview.displayLut=Lut.display(preview.look,preview.look==7?0:controls.get(46));displayKey=key;}
        }catch(Exception e){preview.displayLut=null;displayKey=-1;warning="Display LUT unavailable";}
        if(!preview.gradeOutput)preview.graded=false;
        preview.lookStrength=controls.get(55);
        preview.strength=controls.get(28);
        preview.magnify=controls.get(29)+1;
        if(size!=null && viewSize!=null){
            boolean video=controls.mode()==Profile.VIDEO || controls.mode()==Profile.INTERVAL;
            int w=video || rawSize==null?size.getWidth():rawSize.getWidth();
            int h=video || rawSize==null?size.getHeight():rawSize.getHeight();
            int crop=controls.mode()==Profile.RAW && controls.get(44)==1?controls.get(61):0;
            int choice=controls.mode()==Profile.LOG?controls.get(71):0;
            int ow=choice>1?RawEncoder.outputWidth(choice,w):w;
            int oh=choice>1?choice:crop==0?h:Math.min(h,crop==2?w*100/239:w*9/16)/8*8;
            android.graphics.Rect area=characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            float aspect=area==null?(float)w/h:(float)area.width()/area.height();
            preview.framing=new Framing(aspect,viewSize.getWidth(),viewSize.getHeight(),w,h,ow,oh,choice>1080);
        }
        preview.requestRender();
        resizePreview();
    }
    private int extraRotation(){return new int[]{0,180,90,270}[controls.get(20)];}
    private void resizePreview(){
        Size selected=size;
        if(selected==null)return;
        double stretch=new double[]{1,1.33,2}[controls.get(30)];
        runOnUiThread(()->{
            if(!foreground || !hasSurface)return;
            preview.stretch=(float)stretch;
            preview.requestRender();
        });
    }
    private void presets(){
        android.widget.EditText name=new android.widget.EditText(this);
        name.setHint("Preset name");
        String[] names=new TreeSet<>(controls.prefs.getStringSet("presetNames",Collections.emptySet())).toArray(new String[0]);
        new android.app.AlertDialog.Builder(this).setTitle("Setting presets").setView(name)
            .setItems(names,(d,i)->queue.post(()->{
                if((status&255)!=1 && (status&255)!=5)return;
                android.content.SharedPreferences.Editor edit=controls.prefs.edit();
                for(int key:controls.choices.keySet()){
                    int value=controls.prefs.getInt("preset."+names[i]+"."+key,Integer.MIN_VALUE);
                    if(key==13 && controls.prefs.getInt("preset."+names[i]+".72",-1)==Profile.LOG){
                        if(controls.choices.get(key).contains(value))edit.putInt("logMbps",value);
                    }else if(controls.choices.get(key).contains(value))edit.putInt("c"+key,value);
                }
                edit.apply();
                open(getDisplay().getRotation()*90);
            })).setNegativeButton("Cancel",null).setPositiveButton("Save current",(d,i)->{
                String label=name.getText().toString().trim();
                if(label.isEmpty())return;
                queue.post(()->{
                    Set<String> saved=new TreeSet<>(controls.prefs.getStringSet("presetNames",Collections.emptySet()));
                    saved.add(label);
                    android.content.SharedPreferences.Editor edit=controls.prefs.edit().putStringSet("presetNames",saved);
                    for(int key:controls.choices.keySet())if(key!=23 && key!=24 && key!=38 && key!=50 && key!=52 && key!=62 && key!=63)
                        edit.putInt("preset."+label+"."+key,controls.get(key));
                    edit.apply();
                });
            }).show();
    }
    private final java.util.concurrent.atomic.AtomicBoolean exportBusy=new java.util.concurrent.atomic.AtomicBoolean();
    private void developFrame(Uri clip,Uri report){
        String key="develop."+clip+".";
        android.widget.LinearLayout form=new android.widget.LinearLayout(this);
        form.setOrientation(android.widget.LinearLayout.VERTICAL);
        String[] labels={"Frame number (starting at 1)","Exposure in stops (-4 to 4)","Warmth (-1 to 1)"};
        android.widget.EditText[] inputs=new android.widget.EditText[3];
        for(int i=0;i<3;i++){
            android.widget.TextView label=new android.widget.TextView(this);
            label.setText(labels[i]);form.addView(label);
            inputs[i]=new android.widget.EditText(this);
            inputs[i].setSingleLine(true);
            inputs[i].setText(controls.prefs.getString(key+i,i==0?"1":"0"));
            form.addView(inputs[i]);
        }
        new android.app.AlertDialog.Builder(this).setTitle("Develop RAW · full file resolution").setView(form)
            .setNegativeButton("Cancel",null).setPositiveButton("Preview",(dialog,which)->{
                String[] values=Arrays.stream(inputs).map(field->field.getText().toString()).toArray(String[]::new);
                if(!exportBusy.compareAndSet(false,true)){warning="Another export is active";return;}
                new Thread(()->{
                    try{
                        int n=Integer.parseInt(values[0]);
                        float ev=Float.parseFloat(values[1]),warmth=Float.parseFloat(values[2]);
                        if(n<1 || n>100000 || !(Math.abs(ev)<=4 && Math.abs(warmth)<=1))throw new IOException("Edit outside limits");
                        android.graphics.Bitmap image=ClipDng.develop(getContentResolver(),clip,report,n,ev,warmth);
                        android.content.SharedPreferences.Editor prefs=controls.prefs.edit();
                        for(int i=0;i<3;i++)prefs.putString(key+i,values[i]);
                        prefs.apply();
                        runOnUiThread(()->{
                            if(!foreground || isFinishing())return;
                            android.widget.ImageView view=new android.widget.ImageView(this);
                            view.setImageBitmap(image);view.setAdjustViewBounds(true);
                            new android.app.AlertDialog.Builder(this).setView(view)
                                .setNegativeButton("Close",null).setNeutralButton("Adjust",(a,b)->developFrame(clip,report))
                                .setPositiveButton("Save PNG",(a,b)->new Thread(()->saveStill(image),"Save PNG").start()).show();
                        });
                    }catch(Exception | OutOfMemoryError e){warning="Develop failed · "+e.getMessage();}
                    finally{exportBusy.set(false);}
                },"Develop RAW").start();
            }).show();
    }
    private void saveStill(android.graphics.Bitmap bitmap){
        Uri uri=null;
        try{
            if(Environment.getExternalStorageDirectory().getUsableSpace()<reserve()+2L*bitmap.getByteCount())throw new IOException("Storage reserve");
            ContentValues row=new ContentValues();
            row.put(MediaStore.Images.Media.DISPLAY_NAME,"TurtleCam_"+System.currentTimeMillis()+".png");
            row.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/TurtleCam");
            row.put(MediaStore.Images.Media.MIME_TYPE,"image/png");row.put(MediaStore.Images.Media.IS_PENDING,1);
            uri=Objects.requireNonNull(getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,row));
            try(OutputStream out=getContentResolver().openOutputStream(uri)){
                if(!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))throw new IOException("PNG compression failed");
            }
            row.clear();row.put(MediaStore.Images.Media.IS_PENDING,0);
            if(getContentResolver().update(uri,row,null,null)!=1)throw new IOException("Publication failed");
            warning="PNG saved to Pictures/TurtleCam";
        }catch(Exception e){
            if(uri!=null)try{getContentResolver().delete(uri,null,null);}catch(Exception ignored){}
            warning="PNG failed · "+e.getMessage();
        }
    }
    private void editClip(Uri uri){
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText start=new EditText(this),end=new EditText(this);
        start.setHint("Start in seconds · default 0");
        end.setHint("End in seconds · default entire clip");
        CheckBox mute=new CheckBox(this);mute.setText("Remove audio");
        form.addView(start);form.addView(end);form.addView(mute);
        CheckBox render=new CheckBox(this);render.setText("Render SDR grade · frame trim");
        form.addView(render);
        LinearLayout options=new LinearLayout(this);options.setOrientation(LinearLayout.VERTICAL);
        form.addView(options);options.setVisibility(View.GONE);
        render.setOnCheckedChangeListener((b,on)->options.setVisibility(on?View.VISIBLE:View.GONE));
        SeekBar[] sliders=new SeekBar[4];
        String[] labels={"Exposure (stops)","Contrast (%)","Saturation (%)","Target Mb/s"};
        int[] minimum={-40,0,0,2},maximum={40,200,200,200},initial={0,100,100,50};
        for(int i=0;i<4;i++){
            final int j=i;
            TextView title=new TextView(this);
            SeekBar slider=sliders[i]=new SeekBar(this);
            slider.setMin(minimum[i]);slider.setMax(maximum[i]);slider.setProgress(initial[i]);
            title.setText(labels[i]+" · "+initial[i]);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onStartTrackingTouch(SeekBar v){}
                public void onStopTrackingTouch(SeekBar v){}
                public void onProgressChanged(SeekBar v,int value,boolean user){
                    title.setText(labels[j]+" · "+(j==0?String.valueOf(value/10f):String.valueOf(value)));
                }
            });
            options.addView(title);options.addView(slider);
        }
        CheckBox hevc=new CheckBox(this);hevc.setText("HEVC instead of AVC");options.addView(hevc);
        Lut current=preview.custom;
        CheckBox apply=new CheckBox(this);apply.setEnabled(current!=null);
        apply.setText(current==null?"Import a LUT first":"Apply "+current.name+" · output Rec.709");
        options.addView(apply);
        ScrollView scroll=new ScrollView(this);scroll.addView(form);
        new android.app.AlertDialog.Builder(this).setTitle("Export copy")
            .setMessage("Copy starts at the preceding keyframe. Grade uses the first frame at or after Start. Still saves the ungraded frame.")
            .setView(scroll).setNegativeButton("Cancel",null)
            .setPositiveButton("Queue copy",(d,w)->{
                try{
                    long a=editTime(start,0),b=editTime(end,Long.MAX_VALUE);
                    org.json.JSONObject grade=render.isChecked()?new org.json.JSONObject()
                        .put("ev",sliders[0].getProgress()/10.0).put("contrast",sliders[1].getProgress()/100.0)
                        .put("sat",sliders[2].getProgress()/100.0).put("mbps",sliders[3].getProgress())
                        .put("hevc",hevc.isChecked()):null;
                    JoinService.edit(this,uri,a,b,mute.isChecked(),reserve(),grade,grade!=null && apply.isChecked()?current:null);
                    warning="Export queued";
                }catch(Exception e){warning="Export failed · "+e.getMessage();}
            }).setNeutralButton("Save still",(d,w)->{
                long us;
                try{us=editTime(start,0);}catch(Exception e){warning="Invalid start";return;}
                if(!exportBusy.compareAndSet(false,true)){warning="Export busy";return;}
                new Thread(()->{
                    try(android.media.MediaMetadataRetriever video=new android.media.MediaMetadataRetriever()){
                        video.setDataSource(this,uri);
                        android.graphics.Bitmap image=video.getFrameAtTime(us,android.media.MediaMetadataRetriever.OPTION_CLOSEST);
                        if(image==null)throw new IOException("Frame unavailable");
                        saveStill(image);
                    }catch(Exception | OutOfMemoryError e){warning="Still failed · "+e.getMessage();}
                    finally{exportBusy.set(false);}
                },"Extract still").start();
            }).show();
    }
    private long editTime(EditText text,long fallback){
        String raw=text.getText().toString().trim();
        if(raw.isEmpty())return fallback;
        double seconds=Double.parseDouble(raw);
        if(!(seconds>=0 && seconds<1e7))throw new IllegalArgumentException("Invalid time");
        return Math.round(seconds*1000000);
    }
    private Uri dcpSource,dcpReport;
    private void exportSequence(Uri clip,Uri report,Uri profile){
        long floor=reserve();
        if(!exportBusy.compareAndSet(false,true)){warning="Export already running";return;}
        new Thread(()->{
            try{warning="Exported "+ClipDng.export(getContentResolver(),clip,report,floor,profile)+" DNG frames";}
            catch(Exception e){warning="DNG export stopped · "+e.getMessage();Log.e("TurtleCam","DNG export",e);}
            finally{exportBusy.set(false);}
        },"DNG export").start();
    }
    private void showTakes(){
        List<String> names=new ArrayList<>();
        List<Uri> uris=new ArrayList<>();
        List<String> entries=new ArrayList<>();
        for(Uri volume:new Uri[]{MediaStore.Downloads.EXTERNAL_CONTENT_URI,MediaStore.Video.Media.EXTERNAL_CONTENT_URI,MediaStore.Images.Media.EXTERNAL_CONTENT_URI}){
            try(android.database.Cursor cursor=getContentResolver().query(volume,
                new String[]{"_id","_display_name","_size","duration"},
                "owner_package_name=? AND is_pending=0 AND _display_name LIKE ?",
                new String[]{getPackageName(),"TurtleCam_%"}, "date_added DESC")){
                while(cursor!=null && cursor.moveToNext()){
                    String name=cursor.getString(1);
                    names.add(name);
                    uris.add(android.content.ContentUris.withAppendedId(volume,cursor.getLong(0)));
                    String clip=name.split("_",3).length>1?name.split("_",3)[1].split("\\.")[0]:"";
                    int count=controls.prefs.getInt("miss.TurtleCam_"+clip,-1);
                    entries.add((controls.prefs.getBoolean("damaged."+cursor.getLong(0),false)?"Check damaged file · ":"")+name+"   "+(cursor.getLong(2)/1048576)+" MiB   "+cursor.getLong(3)/1000+" s"+(count>=0?" · "+count+" estimated drops":""));
                }
            }catch(RuntimeException error){Log.w("TurtleCam","Library query",error);}
        }
        List<Integer> visible=new ArrayList<>();
        List<String> titles=new ArrayList<>();
        for(int j=0;j<names.size();j++){
            String file=names.get(j);
            String base=file.replaceFirst("(_motion)?[.](csv|wav|gcsv|json)$","");
            if(!base.equals(file) && names.contains(base+".traw"))continue;
            visible.add(j);titles.add(entries.get(j));
        }
        runOnUiThread(()->new android.app.AlertDialog.Builder(this).setTitle(entries.isEmpty()?"No takes":"Takes and sidecars")
            .setItems(titles.toArray(new String[0]),(dialog,choice)->{
                int i=visible.get(choice);
                String name=names.get(i);
                Uri uri=uris.get(i);
                android.app.AlertDialog.Builder details=new android.app.AlertDialog.Builder(this).setTitle(name);
                String stem=name.split("[._]",3).length>=2?name.split("[._]",3)[1]:"";
                StringBuilder related=new StringBuilder();
                for(String file:names)if(file.startsWith("TurtleCam_"+stem+".") || file.startsWith("TurtleCam_"+stem+"_"))related.append(file).append("\n");
                details.setMessage(related.toString()).setNegativeButton("Close",null);
                if(name.endsWith(".mp4"))details.setNegativeButton("Edit copy",(d,w)->editClip(uri)).setPositiveButton("Play",(d,w)->{
                    android.widget.VideoView player=new android.widget.VideoView(this);
                    player.setVideoURI(uri);
                    player.setMediaController(new android.widget.MediaController(this));
                    new android.app.AlertDialog.Builder(this).setView(player).setOnDismissListener(x->player.stopPlayback()).show();
                    player.start();
                });
                if(name.endsWith(".traw")){
                    int side=names.indexOf(name.substring(0,name.length()-5)+".csv");
                    if(side>=0)details.setPositiveButton("CinemaDNG…",(d,w)->
                        new android.app.AlertDialog.Builder(this).setTitle("Develop RAW or export sequence").setNeutralButton("Develop frame",(a,b)->developFrame(uri,uris.get(side)))
                            .setMessage("Each Bayer sample uses two bytes. Export stops at the storage reserve. The source stays in place.")
                            .setNegativeButton("Cancel",null).setPositiveButton("Export",(x,y)->{
                                new android.app.AlertDialog.Builder(this).setTitle("CinemaDNG color profile")
                                    .setMessage("Use the recorded matrix or select a matching RGB DCP. Only matrices and illuminants are imported.")
                                    .setNegativeButton("Recorded",(d2,w2)->exportSequence(uri,uris.get(side),null))
                                    .setPositiveButton("Choose DCP",(d2,w2)->{
                                        dcpSource=uri;dcpReport=uris.get(side);
                                        startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                                            .setType("*/*").addCategory(android.content.Intent.CATEGORY_OPENABLE),434);
                                    }).show();
                            }).show());
                }
                details.setNeutralButton("Delete…" ,(d,w)->new android.app.AlertDialog.Builder(this)
                    .setMessage("Delete only "+name+"?").setNegativeButton("Cancel",null)
                    .setPositiveButton("Delete",(x,y)->queue.post(()->{
                        try{getContentResolver().delete(uri,null,null);}catch(Exception e){warning="Delete failed";}
                        showTakes();
                    })).show()).show();
            }).setNegativeButton("Close",null).show());
    }
    private static final int[] RECOMMENDED_KEYS={10,11,12,13,14,25,26,39,43,44,45,46,49,54,55,56,57,58,59,60,61,66,70,71,73,76,86,89,90,91,92,93,94,95,96,97,98,99,100,101,102,103};
    private volatile boolean hasRecommended;
    private String recommendationKey(){
        return "recommended5.020."+physicalLens+"."+android.os.Build.FINGERPRINT+"."+characteristics.get(CameraCharacteristics.LENS_FACING)
                +"."+cameraIndex+"."+controls.mode()+".";
    }
    private void saveRecommended(){
        String key=recommendationKey();
        android.content.SharedPreferences.Editor writer=controls.prefs.edit();
        for(int id:RECOMMENDED_KEYS){
            if(controls.choices.containsKey(id))writer.putInt(key+id,controls.get(id));
        }
        writer.putBoolean(key+"passed",true).apply();
        hasRecommended=true;
    }
    private int zoomMove;
    private void mark(int index){
        boolean focus=index<14;
        boolean save=index%2==0;
        String name=((index/2)%2==1?"A":"B");
        String prefix="marks."+cameraIndex+"."+physicalLens+"."+controls.mode()+"."+(focus?"focus":"zoom")+name;
        if(!focusReady()){warning="Camera busy";return;}
        if(!focus && controls.mode()!=Profile.LOG && controls.mode()!=Profile.VIDEO && controls.mode()!=Profile.INTERVAL){
            warning="Zoom marks require Video, Direct Log or Time-lapse";return;
        }
        float current=focus?(controls.get(23)>=0?controls.get(23):meteredDistance==null?-1:meteredDistance*10)
            :controls.mode()==Profile.LOG?cropMotion.zoom:zoomRatio;
        if(save){
            if(current<0 || !Float.isFinite(current)){warning="Lens position unavailable";return;}
            controls.prefs.edit().putFloat(prefix,current).apply();
            warning="Saved "+(focus?"focus ":"zoom ")+name;return;
        }
        float target=controls.prefs.getFloat(prefix,-1);
        if(target<0){warning="Save mark "+name+" first";return;}
        if(focus){
            List<Integer> choices=controls.choices.get(23);
            if(choices==null || choices.size()<2){warning="Manual focus unavailable";return;}
            int near=Collections.min(choices,Comparator.comparingDouble(v->v<0?Double.MAX_VALUE:Math.abs(v-target)));
            option(23,choices.indexOf(near));return;
        }
        int id=++zoomMove;
        long started=SystemClock.uptimeMillis();
        int duration=Math.max(250,controls.get(87));
        CameraCaptureSession owner=session;
        queue.post(new Runnable(){
            public void run(){
                if(zoomMove!=id || owner!=session || !focusReady())return;
                float f=Math.min(1f,(SystemClock.uptimeMillis()-started)/(float)duration);
                setZoomTarget((float)(current*Math.pow(target/current,f*f*(3-2*f))),f>=1);
                if(f<1)queue.postDelayed(this,Math.max(16,1000/controls.get(11)));
            }
        });
    }
    private void option(int key,int index){
        if(key==42 && controls.mode()!=Profile.RAW)return;
        if(recordDeadline!=0){
            recordDeadline=0;
            queue.removeCallbacks(countdownStart);
        }
        int phase=status&255;
        if(key==63 && index==23 && (phase==1 || phase==5) && controls.mode()==Profile.LOG){
            runOnUiThread(()->new android.app.AlertDialog.Builder(this).setTitle("Direct Log resampling")
                .setMessage("Applied to scaled or zoomed frames. Higher quality can reduce recording speed.")
                .setPositiveButton("Choose",(d,w)->new android.app.AlertDialog.Builder(this)
                    .setSingleChoiceItems(new String[]{"Bilinear","Area · downsampling","Bicubic"},controls.prefs.getInt("samplingQuality",0),(dlg,i)->{
                        controls.prefs.edit().putInt("samplingQuality",i).apply();
                        queue.post(()->{if(idleReader!=null)closeIdleRenderer();});
                        dlg.dismiss();
                    }).show()).setNegativeButton("Cancel",null).show());
            return;
        }
        if(key==63 && index==22 && (phase==1 || phase==5)){
            boolean enabled=!controls.prefs.getBoolean("fragments",false);
            controls.prefs.edit().putBoolean("fragments",enabled).apply();
            warning=enabled?"Fragmented MP4 · applies to next movie":"Segmented MP4 · automatic join";
            updateMenu();return;
        }
        if(key==63 && index==21 && (phase==1 || phase==5)){
            if(lowUs<=0 || lowIso<=0){warning="Manual sensor unavailable";return;}
            int half=Math.max(lowUs,Math.min(highUs,frameUs()/2));
            exchange(100001);exchange(200000+half);
            return;
        }
        if(key==63 && index==20 && (phase==1 || phase==5) && controls.mode()==Profile.LOG){
            runOnUiThread(this::noiseControls);return;
        }
        if(key==63 && index==19 && (phase==1 || phase==5)){
            runOnUiThread(()->new android.app.AlertDialog.Builder(this).setTitle("ISO / shutter priority metering")
                .setSingleChoiceItems(new String[]{"Average","Center weighted","Center spot"},preview.meterMode,(d,i)->{
                    preview.meterMode=i;controls.prefs.edit().putInt("meterMode",i).apply();d.dismiss();
                }).setNegativeButton("Close",null).show());
            return;
        }
        if(key==63 && index>=10 && index<=17){mark(index);return;}
        if(key==63 && (index==9 || index==18) && (phase==1 || phase==5)){
            if(index==18){cropMotion.resetCalibration();warning="Gyro calibration cleared";return;}
            warning="Keep phone still for 3.5 seconds";
            cropMotion.calibrate(()->(status&255)==1 || (status&255)==5,message->warning=message);
            return;
        }
        if(phase==8 || phase==3){
            boolean monitor=key==16 || key==17 || key==18 || key==19 || key==28 || key==29 || key==30 || key==33 || key==41 || key==74;
            boolean live=key==21 || key==23 || key==24 || key==27 || key==64 || key==65 || (key==22 && (phase==3 || controls.mode()==Profile.LOG));
            boolean lut=(key==43 || key==55) && controls.get(56)==0;
            if(!monitor && !(takingVideo() && (live || lut)))return;
            if(key==43 && index==3)return;
        }else if(phase!=1 && phase!=5)return;
        if(key==50 && controls.choices.get(50)!=null && index<controls.choices.get(50).size() && controls.choices.get(50).get(index)==2 && phase!=3){
            runOnUiThread(()->startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("text/plain"),450));return;
        }
        if(key==35 && index==controls.choices.get(35).indexOf(0) && phase!=3){runOnUiThread(this::reserveDialog);return;}
        if(key==63 && index==7 && (phase==1 || phase==5)){runOnUiThread(this::lutLibrary);return;}
        if(key==63 && index==8 && (phase==1 || phase==5)){runOnUiThread(this::matrixEditor);return;}
        if(key==63 && index==1 && (phase==1 || phase==5)){showTakes();return;}
        if(key==63 && index==3 && device!=null){
            String message="Camera "+device.getId()+(physicalLens==null?"":" / "+physicalLens)+" · "+controls.get(11)+" fps"+(controls.convert25?" (converted)":"")+
                "\nLast preflight for these settings\n"+controls.prefs.getString("pilot."+routeKey(),"No measurement");
            runOnUiThread(()->new android.app.AlertDialog.Builder(this).setTitle("Capture profile").setMessage(message).setPositiveButton("OK",null).show());
            return;
        }
        if(key==63 && index==6){
            if(!hasRecommended || device==null)return;
            String keyPrefix=recommendationKey();
            android.content.SharedPreferences.Editor writer=controls.prefs.edit();
            for(int id:RECOMMENDED_KEYS){
                int value=controls.prefs.getInt(keyPrefix+id,Integer.MIN_VALUE);
                if(controls.choices.getOrDefault(id,Collections.emptyList()).contains(value))
                    writer.putInt(id==13 && controls.mode()==Profile.LOG?"logMbps":"c"+id,value);
            }
            writer.apply();
            open(getDisplay().getRotation()*90);
            return;
        }
        if(key==63 && index==5){
            boolean mute=!controls.prefs.getBoolean("muteDropWarning",false);
            controls.prefs.edit().putBoolean("muteDropWarning",mute).apply();
            warning=mute?"Frame drop warning disabled":"Frame drop warning enabled";
            publish(phase);
            return;
        }
        if(key==63 && index==4){warning="Queued joins: "+JoinService.retry(this);publish(phase);return;}
        if(key==63 && index==2 && (phase==1 || phase==5)){runOnUiThread(this::presets);return;}
        if(key==62 && index==1 && (phase==1 || phase==5)){
            if(controls.get(36)==0){
                videoPilot=true;
                startTake();
                if(recorder==null)videoPilot=false;
                return;
            }
            if(controls.get(50)!=0){warning="Choose local storage for preflight";return;}
            userBenchmark=true;
            benchSeconds=10;
            benchFps=controls.get(11);
            benchMode=controls.output();
            startRaw();
            return;
        }
        if(key==43 && index==3 && phase!=3){
            runOnUiThread(()->startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*"),433));
            return;
        }
        if(key==22 && index>=0 && index<controls.choices.getOrDefault(22,Collections.emptyList()).size()){
            setZoomTarget(controls.choices.get(22).get(index)/10f,true);
            return;
        }
        if(key==43 && index==2 && preview.custom==null){warning="Import a LUT first";return;}
        if(key==38 && index<cameraCount && phase!=3){
            cameraIndex=index;
            controls.prefs.edit().putInt("cameraIndex",index).apply();
            open(getDisplay().getRotation()*90);
            return;
        }
        
        if(phase==3 && (key<=15 || key==20 || key==25 || key==26 || key==31 || key==34))return;
        List<Integer> list=controls.choices.get(key);
        if(list==null || index>=list.size())return;
        int old=controls.get(key),v=list.get(index);
        int priorHeldIso=heldIso;
        int priorKelvin=controls.get(64);
        if(key==46 && controls.mode()==Profile.LOG && controls.get(73)>=1 && controls.get(73)<=3){warning="Color space fixed by transfer";return;}
        if(key==52){
            backgroundEnabled=v==1;
            if(backgroundEnabled)runOnUiThread(this::explainBackground);
        }
        if(key==72)restoreBackground(v);
        if(key==44 && v==0){controls.values.put(61,0);controls.values.put(50,0);if(controls.get(45)==2)controls.values.put(45,0);}
        if(key==57 && controls.get(43)>=6 && v!=0){warning="Built-in conversions produce Rec.709";return;}
        if(key==43 && v>=6){
            int expected=v==6?0:v==7?1:5;
            if(controls.mode()!=Profile.LOG || controls.get(73)!=expected){warning="Select the matching Direct Log transfer";return;}
            controls.values.put(57,0);controls.prefs.edit().putInt("c57",0).apply();
        }
        if(key==43 && v!=2 && v<6)controls.values.put(56,0);
        controls.values.put(key,v);
        if(key==72){videoCounters=false;controls.defaultRate();}
        if(key==10 || key==12 || key==13 || key==66 || key==44 || key==71 || key==72)refreshCadence();
        if(key==10 || key==11 || key==72){int priorCodec=controls.get(12);defaultUhdCodec();if(key!=11 && priorCodec!=controls.get(12))refreshCadence();}
        if(key==11)refreshPlayback();
        if(key==11 || key==71)controls.defaultNoise();
        if(key==73){
            int gamut=Profile.suggested(v);
            controls.values.put(46,gamut);
            controls.prefs.edit().putInt("c46",gamut).apply();
        }
        warning="";
        try{
            if(key==11 && manualUs>1000000/v && !controls.highSpeed())throw new IllegalArgumentException();
            if(key<=13 && (controls.mode()==Profile.VIDEO || controls.mode()==Profile.LOG || controls.mode()==Profile.INTERVAL) && controls.get(66)!=0){
                boolean rawVideo=rawSize!=null && controls.get(36)==1 && controls.output()>=2;
                boolean supported=rawVideo?RawEncoder.outputCodec(RawEncoder.outputWidth(controls.get(71),rawSize.getWidth()),RawEncoder.outputHeight(controls.get(71),rawSize.getHeight()),controls.get(11),controls.get(13))!=null:
                    Controls.encoder(controls.get(12)==1?"video/hevc":"video/avc",recordWidth(),controls.get(10),controls.get(11),controls.get(13));
                if(!supported)throw new IllegalArgumentException();
            }
            if(key==10 || key==11 || key==12 || key==71 || key==72)refreshRateModes();
            if(key==11 || key==27 || key==67)settledIso=0;
            // The preference arms a hold at record press. Leave preview autofocus active.
            if(key==73 && ((controls.get(43)==6 && v!=0) || (controls.get(43)==7 && v!=1) || (controls.get(43)==8 && v!=5))){
                controls.values.put(43,0);controls.values.put(56,0);
                controls.prefs.edit().putInt("c43",0).putInt("c56",0).apply();
                warning="Incompatible conversion LUT switched off";
            }
            if(key==27 && takingVideo() && manualIso==0 && heldIso>0 && !fallbackLock){
                heldIso=(int)Math.max(lowIso,Math.min(highIso,Math.round(heldBaseIso*Math.pow(2,v-heldBaseBias))));
            }
            if(key==23){focusTriggerTag=null;focusUnlockedForTake=takingVideo();focusLock=false;focusRegion=null;focusState=0;heldDistance=null;rampFocus(v);}
            if(key==21 && priorKelvin>0)controls.values.put(64,0);
            if(key==67 || key==72 || key==11 || (key>=21 && key<=27) || key==39 || key==64 || key==65)updateLiveRequest();
            if(key==21 && priorKelvin>0)controls.prefs.edit().putInt("c64",0).apply();
            if(key==22)controls.prefs.edit().putInt("zoom."+device.getId(),v).apply();
            else if(key==13 && controls.mode()==Profile.LOG)controls.prefs.edit().putInt("logMbps",v).apply();
            else {
                android.content.SharedPreferences.Editor edit=controls.prefs.edit().putInt("c"+key,v);
                if(key==99)edit.putInt("breathing."+cameraIndex+"."+physicalLens,v);
                if(key==11)edit.putInt("fps."+controls.mode(),v);
                if(key==44 && v==0)edit.putInt("c61",0).putInt("c50",0).putInt("c45",controls.get(45));
                if(key==43)edit.putInt("c56",controls.get(56));
                edit.apply();
            }
        }catch(Exception e){
            controls.values.put(key,old);
            refreshCadence();
            heldIso=priorHeldIso;
            if(key==21 && priorKelvin>0)controls.values.put(64,priorKelvin);
            if(key==72)controls.defaultRate();
            if(key==11 || key==71)controls.defaultNoise();
            warning="Unsupported combination";
            try{updateLiveRequest();}catch(Exception ignored){Log.w("TurtleCam","Restore request",ignored);}
        }
        updateMenu();
        if(key==72 && old!=controls.mode() && (old==Profile.LOG || controls.mode()==Profile.LOG)){
            idleUnsupported=false;
            configure(false,false);
        }else if(idleReader!=null && (key==43 || key==46 || key==47 || key==71 || key==73 || key==76 || key>=89 || key>=55 && key<=60)){
            closeIdleRenderer();
        }
    }
    private String colorKey(){return "matrix."+cameraIndex+"."+physicalLens;}
    private static float[] parseMatrix(String text){
        String[] fields=text.trim().split("[,\\s]+");
        if(fields.length!=9)throw new IllegalArgumentException();
        float[] m=new float[9];
        for(int i=0;i<9;i++){
            float v=Float.parseFloat(fields[i]);
            if(!Float.isFinite(v) || Math.abs(v)>16)throw new IllegalArgumentException();
            m[(i%3)*3+i/3]=v;
        }
        float determinant=m[0]*(m[4]*m[8]-m[5]*m[7])-m[3]*(m[1]*m[8]-m[2]*m[7])+m[6]*(m[1]*m[5]-m[2]*m[4]);
        if(Math.abs(determinant)<1e-5f)throw new IllegalArgumentException();
        return m;
    }
    private float[] lensMatrix(){
        String saved=controls.prefs.getString(colorKey(),"");
        return saved.isEmpty()?null:parseMatrix(saved);
    }
    private void noiseControls(){
        String[] keys={"nr.green","nr.rb","nr.shadow","nr.edge"};
        String[] names={"Green sites","Red and blue sites","Shadows","Edge threshold"};
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        SeekBar[] sliders=new SeekBar[4];
        for(int i=0;i<4;i++){
            int slot=i;
            TextView title=new TextView(this);box.addView(title);
            SeekBar bar=new SeekBar(this);sliders[i]=bar;
            bar.setMax(100);bar.setMin(i==3?10:0);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onStartTrackingTouch(SeekBar v){}
                public void onStopTrackingTouch(SeekBar v){}
                public void onProgressChanged(SeekBar v,int value,boolean user){title.setText(names[slot]+" · "+value+"%");}
            });
            bar.setProgress(controls.prefs.getInt(keys[i],100));
            title.setText(names[i]+" · "+bar.getProgress()+"%");
            box.addView(bar);
        }
        ScrollView scroll=new ScrollView(this);scroll.addView(box);
        new android.app.AlertDialog.Builder(this).setView(scroll).setTitle("Spatial noise reduction")
            .setMessage("Percent of selected noise reduction. Lower edge thresholds protect detail.")
            .setNegativeButton("Cancel",null).setPositiveButton("Apply",(d,w)->{
                android.content.SharedPreferences.Editor edit=controls.prefs.edit();
                for(int i=0;i<4;i++)edit.putInt(keys[i],sliders[i].getProgress());
                edit.apply();queue.post(()->{if(idleReader!=null)closeIdleRenderer();});
            }).show();
    }
    private void matrixEditor(){
        String key=colorKey();
        android.widget.EditText input=new android.widget.EditText(this);
        input.setText(controls.prefs.getString(key,"1 0 0\n0 1 0\n0 0 1"));
        new android.app.AlertDialog.Builder(this).setTitle("Direct Log · lens correction").setView(input)
            .setMessage("Enter a 3 × 3 linear RGB correction after the camera matrix, in row order. This changes the recording.")
            .setNegativeButton("Cancel",null).setNeutralButton("Reset",(a,b)->setMatrix(key,""))
            .setPositiveButton("Apply",(a,b)->setMatrix(key,input.getText().toString())).show();
    }
    private void setMatrix(String key,String text){
        try{if(!text.isEmpty())parseMatrix(text);}
        catch(Exception e){warning="Expected nine finite values and an invertible matrix";return;}
        queue.post(()->{
            if(!key.equals(colorKey()) || takingVideo())return;
            controls.prefs.edit().putString(key,text).apply();
            if(idleReader!=null)closeIdleRenderer();
            warning=text.isEmpty()?"Lens correction reset":"Custom lens correction active";
        });
    }
    private void saveLook(Lut lut)throws IOException{
        java.io.File root=new java.io.File(getFilesDir(),"looks");
        if(!root.isDirectory() && !root.mkdirs())throw new IOException("Cannot open LUT library");
        String label=lut.name.replaceAll("[^A-Za-z0-9 _.-]","_").trim();
        if(label.isEmpty() || label.equals("Imported LUT"))label="Look "+System.currentTimeMillis();
        label=label.substring(0,Math.min(80,label.length()));
        lut.name=label;
        lut.save(new java.io.File(root,label+".lut"));
        lut.save(new java.io.File(getFilesDir(),"monitor.lut"));
    }
    private void lutLibrary(){
        java.io.File root=new java.io.File(getFilesDir(),"looks");
        String[] names=root.list((f,n)->n.endsWith(".lut"));
        if(names==null || names.length==0){warning="Import a LUT first";return;}
        Arrays.sort(names);
        new android.app.AlertDialog.Builder(this).setTitle("LUT library").setItems(names,(d,i)->{
            java.io.File file=new java.io.File(root,names[i]);
            new android.app.AlertDialog.Builder(this).setTitle(names[i])
                .setMessage("Apply uses the current strength. Set the output space before baking.")
                .setPositiveButton("Apply",(a,b)->new Thread(()->{
                    try{
                        Lut lut=Lut.restore(file);
                        if(lut==null)throw new IOException("Missing look");
                        queue.post(()->{
                            if(takingVideo() || (status&255)!=1 && (status&255)!=5){warning="Stop before changing look";return;}
                            try{lut.save(new java.io.File(getFilesDir(),"monitor.lut"));}
                            catch(IOException e){warning="Cannot save selected look";return;}
                            preview.custom=lut;
                            if(idleReader!=null)closeIdleRenderer();
                            controls.values.put(43,2);controls.values.put(56,0);
                            controls.prefs.edit().putInt("c43",2).putInt("c56",0).apply();
                            updateMenu();warning=lut.name;
                        });
                    }catch(Exception e){warning="Cannot load LUT";}
                },"Load look").start())
                .setNeutralButton("Remove from library",(a,b)->{
                    if(!file.delete())warning="Cannot remove LUT";
                }).setNegativeButton("Cancel",null).show();
        }).show();
    }
    void importRemoteLut(byte[] bytes)throws IOException{
        int phase=status&255;
        if(phase!=1 && phase!=5)throw new IOException("Camera must be idle");
        Lut lut=Lut.read(new java.io.ByteArrayInputStream(bytes));
        saveLook(lut);
        queue.post(()->{if(idleReader!=null)closeIdleRenderer();preview.custom=lut;controls.prefs.edit().putInt("c43",2).apply();controls.values.put(43,2);updateMenu();});
    }
    @Override protected void onActivityResult(int code,int result,android.content.Intent data){
        super.onActivityResult(code,result,data);
        if(code==922){notificationPending=false;return;}
        if(code==931){
            resumeInstall=getPackageManager().canRequestPackageInstalls();
            return;
        }
        if(result!=RESULT_OK || data==null || data.getData()==null)return;
        if(code==450){
            try(java.io.InputStream in=getContentResolver().openInputStream(data.getData())){
                String token=new String(in.readNBytes(128),java.nio.charset.StandardCharsets.UTF_8).trim();
                if(!token.matches("[a-f0-9]{64}"))throw new java.io.IOException("Invalid pairing file");
                java.nio.file.Files.writeString(new java.io.File(getFilesDir(),"remote-token").toPath(),token);
                queue.post(()->{try{if(remoteLink!=null)remoteLink.close();remoteLink=new RemoteLink(this,token);remoteLink.start();controls.add(50,0,1,2);updateMenu();warning="Laptop pairing loaded";}catch(Exception e){warning="Remote pairing failed";}});
            }catch(Exception e){warning="Invalid laptop pairing file";}
            return;
        }
        if(code==434){
            if(dcpSource!=null && dcpReport!=null)exportSequence(dcpSource,dcpReport,data.getData());
            dcpSource=dcpReport=null;return;
        }
        if(code!=433)return;
        new Thread(()->{
            try(java.io.InputStream in=getContentResolver().openInputStream(data.getData())){
                Lut lut=Lut.read(in);
                saveLook(lut);
                queue.post(()->{
                    if(idleReader!=null)closeIdleRenderer();
                    preview.custom=lut;
                    controls.prefs.edit().putInt("c43",2).apply();
                    controls.values.put(43,2);
                    if(input!=null)updateMenu();
                });
            }catch(Exception e){warning="Invalid LUT · use 2–65 point cube or PNG strip";}
        },"LUT import").start();
    }
    private void lowerSensorRate(String format){
        int next=Profile.lowerNativeRate(controls.choices.get(11),takeFps,controls.convert25);
        if(next==0){warning="Saved · no smaller "+format+" or lower native FPS";return;}
        controls.values.put(11,next);
        controls.prefs.edit().putInt("fps."+controls.mode(),next).apply();
        refreshRateModes();updateMenu();
        warning="Saved · next take "+next+" fps";
    }
    private void refreshCadence(){
        android.hardware.camera2.params.StreamConfigurationMap streams=characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        List<Integer> rates=new ArrayList<>(controls.nativeRates);
        controls.fastRates.clear();
        int mode=controls.mode();
        Size output=new Size(recordWidth(),controls.get(10));
        if(mode==Profile.VIDEO){
            long minNs=Arrays.asList(streams.getOutputSizes(android.media.MediaCodec.class)).contains(output)
                ?streams.getOutputMinFrameDuration(android.media.MediaCodec.class,output):0;
            if(minNs>0)rates.removeIf(n->(n==25 && controls.convert25?30:n)*minNs>1010000000L);
        }
        if(mode==Profile.VIDEO && physicalLens==null &&
                Controls.has(characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES),
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)){
            try{
                for(Range<Integer> r:streams.getHighSpeedVideoFpsRangesFor(output)){
                    int n=r.getUpper();
                    if(r.getLower()!=n || rates.contains(n) || n<60)continue;
                    if(!Controls.encoder(controls.get(12)==1?"video/hevc":"video/avc",output.getWidth(),output.getHeight(),n,controls.get(66)==0?0:controls.get(13)))continue;
                    rates.add(n);controls.fastRates.add(n);
                }
            }catch(IllegalArgumentException ignored){}
        }else if(rawSize!=null && (mode==Profile.RAW || mode==Profile.LOG)){
            long ns=streams.getOutputMinFrameDuration(mode==Profile.RAW && controls.get(44)==1?ImageFormat.RAW10:ImageFormat.RAW_SENSOR,rawSize);
            if(ns>0)rates.removeIf(n->(n==25 && controls.convert25?30:n)*ns>1010000000L);
            if(mode==Profile.LOG){
                int height=controls.get(71);
                int w=RawEncoder.outputWidth(height,rawSize.getWidth());
                int h=RawEncoder.outputHeight(height,rawSize.getHeight());
                rates.removeIf(n->RawEncoder.outputCodec(w,h,n,0)==null);
            }
        }
        if(rates.isEmpty())rates.addAll(controls.nativeRates);
        int chosen=controls.prefs.getInt("fps."+mode,controls.prefs.getInt("c11",30));
        controls.choices.put(11,rates);
        controls.values.put(11,rates.contains(chosen)?chosen:rates.get(0));
        refreshPlayback();
        controls.prefs.edit().putString("caps3."+Build.FINGERPRINT+"."+cameraIndex+"."+mode+"."+output+"."+controls.get(12),
            "AE "+Arrays.toString(characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES))+" high speed "+controls.fastRates+" offered "+rates).apply();
    }
    private void refreshPlayback(){
        List<Integer> values=new ArrayList<>();
        values.add(0);
        for(int rate:new int[]{24,25,30,60})if(controls.mode()==Profile.VIDEO && rate<controls.get(11))values.add(rate);
        controls.add(86,values);
    }
    private int recordWidth(){return size.getWidth()*controls.get(10)/size.getHeight();}
    private final Runnable telemetry=new Runnable(){
        public void run(){
            if(device==null)return;
            if(SystemClock.elapsedRealtime()>=nextStorage){
                long free=Environment.getExternalStorageDirectory().getUsableSpace();
                boolean laptop=controls.mode()==Profile.RAW && controls.get(50)==1;
                long rate=videoBytesPerSecond();
                if(controls.mode()==Profile.RAW && rawSize!=null){
                    int scale=1<<controls.get(45);
                    int crop=controls.get(44)==1?controls.get(61):0;
                    int height=crop==0?rawSize.getHeight():Math.min(rawSize.getHeight(),
                        crop==2?rawSize.getWidth()*100/239:rawSize.getWidth()*9/16)/8*8;
                    long pixels=(long)rawSize.getWidth()*height/scale/scale;
                    rate=((controls.get(44)==1?pixels*5/4:pixels*2)+24)*(laptop && controls.get(51)>0?controls.get(51):controls.get(11))+256000L;
                }
                long margin=takingVideo()?safetyMargin:rate*2;
                long budget=laptop?(remoteLink==null?-1:remoteLink.usableBytes()):Math.max(0,free-reserve());
                freeMinutes=budget<0?-1:(int)Math.min(Integer.MAX_VALUE,Math.max(0,budget-margin)/Math.max(1,rate)/60);
                boolean hot=getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE;
                if(recording && (hot || free<reserve()+safetyMargin)){
                    warning=hot?"Video stopped · device hot":"Low storage · stopping";
                    stopCause=hot?RecordingWatch.HEAT:RecordingWatch.STORAGE;
                    manualStop=false;
                    finishTake(true);
                }
                nextStorage=SystemClock.elapsedRealtime()+1000;
            }
            updateHeat();
            level=audio!=null?audio.peak():encoder!=null?encoder.peak():0;
            if(encoder!=null)measuredRate=encoder.measuredMbps();
            else if(reader==null)measuredRate=videoMbps();
            if(recording && controls.get(14)==1 && controls.get(34)==0){
                try{level=recorder.getMaxAmplitude();}catch(RuntimeException ignored){}
            }
            queue.postDelayed(this,recording || reader!=null?150:1000);
        }
    };
    private volatile Uri testVideo;
    private volatile String clipThumbnail="";
    private final java.util.concurrent.atomic.AtomicInteger thumbnailRevision=new java.util.concurrent.atomic.AtomicInteger();
    private void updateClipThumbnail(Uri uri){
        int revision=thumbnailRevision.incrementAndGet();
        String previous=clipThumbnail;
        clipThumbnail="";
        if(!previous.isEmpty())new File(previous).delete();
        if(uri==null)return;
        new Thread(()->{
            File path=new File(getCacheDir(),"last-clip-"+revision+".png");
            try{
                android.graphics.Bitmap image=getContentResolver().loadThumbnail(uri,new Size(144,144),null);
                try(FileOutputStream file=new FileOutputStream(path)){
                    if(!image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,file))throw new IOException("Thumbnail encoding failed");
                }finally{image.recycle();}
                queue.post(()->{
                    if(thumbnailRevision.get()==revision)clipThumbnail=path.getAbsolutePath();
                    else path.delete();
                });
            }catch(IOException | RuntimeException e){
                path.delete();
                Log.w("TurtleCam","Clip thumbnail unavailable",e);
            }
        },"ClipThumbnail").start();
    }
    private boolean videoPilot;
    private final Runnable completePilot=()->{if(this.recording && videoPilot)finishTake(true);};
    private boolean segmentCheck;
    private boolean testing,qualification;
    private boolean halfRaw,quarterRaw,compressedRaw;
    private String takeStem;
    private Image pendingRawImage;
    private final TreeMap<Long,TotalCaptureResult> rawMetadata=new TreeMap<>();
    private RawWriter writer;
    private void flushWriter(){
        if(writer==null)return;
        int completed=writer.finish(this::savingProgress);
        if(completed<0){
            RawWriter draining=writer;
            writer=null;remoteSink=null;
            final ParcelFileDescriptor file=rawFd;rawFd=null;
            final ImageReader images=reader;reader=null;
            final Uri partial=rawUri;rawUri=null;
            manualStop=false;
            warning="RAW write stalled · recovering partial file";
            new Thread(()->{
                while(draining.finish(()->{})<0)SystemClock.sleep(200);
                if(images!=null)images.close();
                try{
                    if(file!=null)file.close();
                    if(partial!=null)retainPending(partial);
                }catch(Exception e){Log.e("TurtleCam","Partial RAW left pending",e);}
            },"Recover RAW").start();
            return;
        }
        boolean writerFailed=writer.failed();long committed=writer.committedTimestamp();writer=null;remoteSink=null;
        if(completed!=rawCount || writerFailed){
            warning=remoteRaw?"Laptop recording incomplete · received frames retained":"Disk error · partial RAW";
            rawCount=completed;
            if(committed>0)lastTimestamp=committed;
        }
    }
    private volatile RawEncoder encoder;
    private volatile SyncAudio audio;
    private Uri wavUri;
    private void closeAudio(){
        if(audio==null)return;
        try{
            if(rawCount>0)audio.pump(firstTimestamp,lastTimestamp+1000000000L/takeFps,true);
        }catch(Exception e){Log.e("TurtleCam","WAV interrupted",e);warning="Check audio";}
        finally{audio.close();audio=null;}
        if(wavUri!=null){
            try{
                if(rawCount==0)getContentResolver().delete(wavUri,null,null);
                else{
                    ContentValues values=new ContentValues();
                    values.put(MediaStore.Downloads.IS_PENDING,0);
                    getContentResolver().update(wavUri,values,null,null);
                }
            }catch(Exception e){Log.e("TurtleCam","WAV publication",e);}
            wavUri=null;
        }
    }
    private ShotReport report;
    private volatile int rawSeconds,remainingSeconds,rawDropped,measuredRate;
    private void discardReport(Exception e){
        Log.w("TurtleCam","Report disabled",e);
        warning="Shot report unavailable";
        report.finish(false);report=null;
    }
    private int benchMode,encoderMode;
    private int peakQueue;
    private final CaptureTrace trace=new CaptureTrace();
    private String routeKey(){
        StringBuilder key=new StringBuilder("v5.020.").append(android.os.Build.FINGERPRINT).append('.').append(device.getId()).append('.').append(physicalLens).append('.').append(controls.mode()).append('.').append(controls.get(73));
        for(int k:new int[]{10,11,12,13,14,25,26,39,43,44,45,46,49,50,53,54,55,56,57,58,59,60,61,66,70,71,76,86,15,48,51,52,64,65,89,90,91,92,93,94,95,96,97,98,99,100,101,102,103})
            key.append('.').append(controls.get(k));
        key.append('.').append(controls.prefs.getInt("samplingQuality",0)).append('.').append(controls.prefs.getBoolean("fragments",false));
        for(String param:new String[]{"nr.green","nr.rb","nr.shadow","nr.edge"})key.append('.').append(controls.prefs.getInt(param,100));
        return key.toString();
    }
    private String benchKey(){return "bench."+routeKey()+"."+encoderMode+"."+takeFps+"."+controls.get(45)+"."+controls.get(13)+"."+controls.get(49)+"."+controls.get(61)+"."+controls.get(71)+"."+controls.get(14);}
    private boolean userBenchmark;
    private int benchSeconds;
    private int benchFps=24;
    private long rawStart,rawProgress;
    private void awaitQualification(){
        if(!isDebuggableBuild())return;
        queue.post(()->{
            Log.i("TurtleCam","Profile complete");
            int token=generation;
            long deadline=SystemClock.elapsedRealtime()+90000;
            queue.postDelayed(new Runnable(){
                public void run(){
                    if(token!=generation || !foreground || !hasSurface || !qualification)return;
                    if((status&255)==5 && new java.io.File(getFilesDir(),"qualify-take").isFile()){
                        testing=false;
                        qualification=false;
                        runHardwareCheck();
                    }else if(SystemClock.elapsedRealtime()<deadline && ((status&255)==5 || (status&255)==4))
                        queue.postDelayed(this,500);
                }
            },500);
        });
    }
    private void runHardwareCheck(){
        if(isDebuggableBuild() && !testing){
            java.io.File script=new java.io.File(getFilesDir(),"qualify-take");
            if(script.isFile()){
                try{
                    String[] args=new String(java.nio.file.Files.readAllBytes(script.toPath()),java.nio.charset.StandardCharsets.US_ASCII).trim().split(",");
                    if((args.length!=4 && args.length!=5) || !script.delete())return;
                    int mode=Integer.parseInt(args[0]),seconds=Integer.parseInt(args[1]);
                    if(mode<0 || mode>Profile.CURVE.length+1 || seconds<10 || seconds>1800 || rawSize==null)return;
                    int checkHeight=args.length==5?Integer.parseInt(args[4]):0;
                    if(checkHeight!=0 && (mode!=2 || !controls.choices.getOrDefault(71,Collections.emptyList()).contains(checkHeight))){
                        Log.w("TurtleCam","Unsupported Direct Log height "+checkHeight);return;
                    }
                    controls.values.put(71,checkHeight);
                    if(checkHeight!=0)controls.values.put(46,2);
                    benchMode=mode;benchSeconds=seconds;benchFps=24;
                    controls.values.put(52,Integer.parseInt(args[2])==1?1:0);
                    controls.values.put(45,0);
                    controls.values.put(49,mode==1?1:0);
                    qualification=true;
                    if(mode>=2)controls.values.put(13,Integer.parseInt(args[3]));
                    controls.values.put(38,cameraIndex);
                    controls.values.put(37,1);
                    controls.values.put(61,0);
                    controls.values.put(14,granted(Manifest.permission.RECORD_AUDIO)?1:0);
                    testing=true;
                    Log.i("TurtleCam","Profile mode="+mode+" seconds="+seconds+" offscreen="+controls.get(52)+" target="+controls.get(13));
                    queue.postDelayed(()->{if((status&255)==1 || (status&255)==5)startRaw();},1000);
                }catch(Exception e){Log.e("TurtleCam","Invalid qualification setup",e);}
                return;
            }
            if(new java.io.File(getFilesDir(),"segment-check").delete()){
                testing=true;
                segmentCheck=true;
                queue.postDelayed(()->{if((status&255)==1)startTake();},1000);
                queue.postDelayed(()->{if(recording)finishTake(true);},12000);
                return;
            }
            if(new java.io.File(getFilesDir(),"impulse-check").delete()){
                testing=true;
                new Thread(()->{
                    java.io.File file=new java.io.File(getCacheDir(),"impulse.m4a");
                    try{SyncAudio.impulseCheck(file);}catch(Exception e){Log.e("TurtleCam","Impulse failed",e);}
                    finally{file.delete();}
                }).start();
                return;
            }
            if(new java.io.File(getFilesDir(),"verify-check").delete()){
                testing=true;
                new Thread(()->RawCheck.verify(new java.io.File(getCacheDir(),"raw-check.traw"))).start();
                return;
            }
            for(int mode=2;mode<=Profile.CURVE.length+1;mode++){
                if(new java.io.File(getFilesDir(),"encode-check-"+mode).delete()){
                    testing=true;benchSeconds=new java.io.File(getFilesDir(),"long-check").delete()?180:10;benchMode=mode;
                    queue.postDelayed(()->{if((status&255)==1)startRaw();},1000);
                    return;
                }
            }
            for(int seconds:new int[]{3,15,60,120,180}){
                if(new java.io.File(getFilesDir(),"raw-check-"+seconds).delete() && rawSize!=null){
                    testing=true;
                    benchSeconds=seconds;benchMode=1;benchFps=new java.io.File(getFilesDir(),"15fps-check").delete()?15:24;
                    queue.postDelayed(()->{if((status&255)==1)startRaw();},1000);
                    return;
                }
            }
        }
        java.io.File flag=new java.io.File(getFilesDir(),"hardware-check");
        if(testing || !isDebuggableBuild() || !flag.delete())return;
        testing=true;
        new Thread(()->{
            try{
                Thread.sleep(1500);
                if((status&255)!=1)return;
                exchange(100200);exchange(216667);
                Thread.sleep(1500);
                Log.i("TurtleCam","CHECK applied ISO="+iso+" exposureUs="+shutterUs);
                exchange(100000);
                Thread.sleep(1000);
                if((status&255)!=1)return;
                exchange(1);
                waitPhase(3,8);
                for(int i=0;i<3;i++){
                    Thread.sleep(5000);
                    if((status&255)!=3)return;
                    exchange(6);
                    Log.i("TurtleCam","CHECK monitor="+preview.monitor);
                }
                exchange(2);
                waitPhase(5,10);
                if(testVideo!=null)inspect(testVideo);
                if((status&255)==5 && rawSize!=null){
                    exchange(4);
                    waitPhase(8,3);
                    waitPhase(5,25);
                    Log.i("TurtleCam","CHECK rawResult="+rawResult);
                }
                Log.i("TurtleCam","CHECK complete");
            }catch(Exception e){Log.e("TurtleCam","CHECK failed",e);}
            finally{if((status&255)==3)exchange(2);}
        },"HardwareCheck").start();
    }
    private boolean isDebuggableBuild(){
        return (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0;
    }
    private void waitPhase(int phase,int seconds)throws Exception{
        for(int i=0;i<seconds*50;i++){
            if((status&255)==phase)return;
            if((status&255)==6)break;
            Thread.sleep(20);
        }
        throw new IllegalStateException("Expected "+phase+" got "+(status&255));
    }
    private void inspect(Uri clip)throws Exception{
        for(int i=0;i<2;i++){
            android.media.MediaExtractor m=new android.media.MediaExtractor();
            try{
                m.setDataSource(this,clip,null);
                if(i>=m.getTrackCount())break;
                android.media.MediaFormat f=m.getTrackFormat(i);
                m.selectTrack(i);
                int count=0;long first=m.getSampleTime(),prev=first,max=0;
                java.util.TreeSet<Long> pts=new java.util.TreeSet<>();
                while(m.getSampleTime()>=0){
                    long t=m.getSampleTime();
                    pts.add(t);
                    max=Math.max(max,t-prev);prev=t;count++;
                    if(!m.advance())break;
                }
                long gap=0,prior=pts.first();
                for(long t:pts){gap=Math.max(gap,t-prior);prior=t;}
                Log.i("TurtleCam","CHECK "+f.getString("mime")+" width="+f.getInteger("width",0)+" height="+f.getInteger("height",0)+" Hz="+f.getInteger("sample-rate",0)+" samples="+count+" firstUs="+first+" lastUs="+prev+" maxGapUs="+max+" displayGapUs="+gap+" durationUs="+f.getLong("durationUs",0));
            }finally{m.release();}
        }
    }
    // The following resources belong exclusively to the capture thread.
    private int generation;
    private CameraDevice device;
    private CameraCaptureSession session;
    private volatile SurfaceVideo recorder;
    private ParcelFileDescriptor fd;
    private Uri pending;

    private int videoSegment;
    private JoinService.Take videoJoin,logJoin;
    private long videoStartMs,closedBytes;
    private int videoMbps(){
        long elapsed=SystemClock.elapsedRealtime()-videoStartMs;
        if(!recording || fd==null || elapsed<1000)return 0;
        return (int)((closedBytes+Math.max(0,fd.getStatSize()))*8/elapsed/1000);
    }
    private static final long VIDEO_SEGMENT_BYTES=2L*1024*1024*1024;
    private Size size,viewSize;
    private int rotation;
    private volatile boolean showLevel,correctHorizon;
    private boolean gravityActive;
    private final android.hardware.SensorEventListener levelSensor=new android.hardware.SensorEventListener(){
        public void onAccuracyChanged(android.hardware.Sensor sensor,int accuracy){}
        public void onSensorChanged(android.hardware.SensorEvent event){
            float x=event.values[0],y=event.values[1],z=event.values[2];
            float xy=(float)Math.hypot(x,y);
            if(xy<.01f && Math.abs(z)<.01f)return;
            double flatAngle=Math.toDegrees(Math.atan2(xy,Math.abs(z)));
            preview.bubble=flatAngle<(preview.bubble?28:23);
            if(preview.bubble){
                double rotation=Math.toRadians(getDisplay().getRotation()*90);
                float factor=(float)(Math.min(1,flatAngle/15)/Math.max(xy,.001f));
                preview.bubbleX=factor*(float)(x*Math.cos(rotation)-y*Math.sin(rotation));
                preview.bubbleY=factor*(float)(x*Math.sin(rotation)+y*Math.cos(rotation));
                preview.tilt=(int)Math.round(flatAngle);
            }else{
                int angle=(int)Math.round(Math.toDegrees(Math.atan2(-x,y)));
                preview.tilt=(angle+405)%90-45;
            }
            if(showLevel)preview.requestRender();
        }
    };
    private void updateLevelSensor(){
        android.hardware.SensorManager sensors=getSystemService(android.hardware.SensorManager.class);
        sensors.unregisterListener(levelSensor);
        gravityActive=false;
        if(!foreground || !(showLevel || correctHorizon))return;
        android.hardware.Sensor sensor=sensors.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY);
        if(sensor==null)sensor=sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER);
        gravityActive=sensor!=null && sensors.registerListener(levelSensor,sensor,50000);
    }
    private void displayTilt(int angle){
        if(preview==null)return;
        int tilt=angle<0?90:(angle+45)%90-45;
        if(preview.tilt!=tilt){
            preview.tilt=tilt;
            if(showLevel)preview.requestRender();
        }
    }
    private volatile int physicalAngle,angleAtRecord;
    private android.view.OrientationEventListener orientationSensor;
    private volatile int batteryPercent=-1;

    private volatile boolean orientationHeld;

    // Keep the preview surface and muxer rotation stable through startup and drain.
    private void holdOrientation(boolean hold){
        if(orientationHeld==hold)return;
        if(hold)angleAtRecord=physicalAngle;
        orientationHeld=hold;
        runOnUiThread(()->{
            if(isDestroyed() || isFinishing() || orientationHeld!=hold)return;
            try{
                setRequestedOrientation(hold?android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED:
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
                Log.i("TurtleCam","Take orientation held="+hold);
            }catch(RuntimeException e){Log.w("TurtleCam","Orientation request rejected",e);}
            if(!hold)queue.post(()->{
                Display display=getDisplay();
                if(display!=null)displayListener.onDisplayChanged(display.getDisplayId());
            });
        });
    }
    private final android.hardware.display.DisplayManager.DisplayListener displayListener=new android.hardware.display.DisplayManager.DisplayListener(){
        public void onDisplayAdded(int id){}
        public void onDisplayRemoved(int id){}
        public void onDisplayChanged(int id){
            if(orientationHeld)return;
            Display display=getDisplay();
            if(display==null || display.getDisplayId()!=id || characteristics==null)return;
            boolean front=Objects.equals(characteristics.get(CameraCharacteristics.LENS_FACING),CameraCharacteristics.LENS_FACING_FRONT);
            int angle=display.getRotation()*90;
            int next=(characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION)+(front?angle:-angle)+360)%360;
            if(next==rotation)return;
            rotation=next;
            preview.degrees=(rotation+extraRotation())%360;
            resizePreview();
        }
    };
    private boolean recording;
    private boolean probed;
    private CaptureRequest.Builder active;
    private volatile int iso,shutterUs,manualIso,manualUs;
    private volatile int lowIso,highIso,lowUs,highUs;
    private volatile int videoHeight;
    private CameraCharacteristics characteristics;
    private volatile Size rawSize;
    private ImageReader reader;
    private volatile int rawCount;
    private long firstTimestamp,lastTimestamp,maxGap;
    private TotalCaptureResult metadata;
    private Image still;
    private volatile boolean inverted;
    private final CameraCaptureSession.CaptureCallback meter=new CameraCaptureSession.CaptureCallback(){
        @Override public void onCaptureCompleted(CameraCaptureSession s,CaptureRequest req,TotalCaptureResult result){
            if(s!=session)return;
            Integer gain=result.get(CaptureResult.SENSOR_SENSITIVITY);
            Long exposure=result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            meteredDistance=result.get(CaptureResult.LENS_FOCUS_DISTANCE);
            measureFrame(result);
            if(idleReader!=null){
                TotalCaptureResult meta=physicalLens==null?result:result.getPhysicalCameraTotalResults().getOrDefault(physicalLens,result);
                Long timestamp=meta.get(CaptureResult.SENSOR_TIMESTAMP);
                if(timestamp!=null){
                    idleResults.put(timestamp,meta);
                    while(idleResults.size()>6)idleResults.pollFirstEntry();
                    renderIdle();
                }
            }
            focusResult(result);
            iso=gain==null?0:gain;
            shutterUs=exposure==null?0:(int)(exposure/1000);
        }
    };
    private Surface surface;

    private final Handler watchdog=new Handler(Looper.getMainLooper());
    private volatile boolean signalArmed,manualStop;
    private volatile int stopCause;
    private long watchId,lastSaved;
    private int stallMs;
    private volatile String watchState="0 idle 0 0";
    String heartbeat(){return watchState;}
    private WatchClient monitor;
    // The service links to this per-take Binder, never a shared process-global endpoint.
    private final class WatchClient {
        final long id=watchId;
        private Messenger target;
        private int pending=RecordingWatch.PROGRESS;
        final Messenger client=new Messenger(new Handler(Looper.getMainLooper(),m->{
            if(m.what==RecordingWatch.PREVIEW){
                queue.post(()->{if(watchId==id && !signalArmed && !recording && reader==null)previewPulse(2,id);});
                return true;
            }
            synchronized(this){target=m.replyTo;send(pending);}
            return true;
        }));
        synchronized boolean send(int code){
            pending=code;
            if(target==null)return true;
            Message m=Message.obtain();m.what=code;
            try{target.send(m);return true;}
            catch(RemoteException e){Log.e("TurtleCam","Watch process unavailable",e);return false;}
        }
    }
    private synchronized void beat(long saved){
        if(!signalArmed || saved==lastSaved || (status&255)==4)return;
        lastSaved=saved;
        watchState=watchId+" active "+saved+" "+stallMs;
        if(monitor!=null && !monitor.send(RecordingWatch.PROGRESS)){
            warning="Phone watchdog disconnected";monitor=null;
        }
    }
    private synchronized void armSignal(){
        manualStop=false;
        stopCause=RecordingWatch.FAILURE;
        signalArmed=true;
        watchId=SystemClock.elapsedRealtimeNanos();
        lastSaved=0;
        stallMs=Math.max(6000,controls.get(34)*3000+3000);
        watchState=watchId+" active 0 "+stallMs;
        if(controls.get(75)==0)return;
        int[] patterns=new int[6];
        for(int i=0;i<patterns.length;i++)patterns[i]=controls.get(77+i);
        monitor=new WatchClient();
        try{
            startForegroundService(new android.content.Intent(this,RecordingWatch.class)
                .putExtra("client",monitor.client).putExtra("take",watchId).putExtra("patterns",patterns)
                .putExtra("timeout",stallMs).putExtra("vibrate",controls.get(83)==1)
                .putExtra("notify",controls.get(84)==1));
        }catch(RuntimeException e){
            monitor=null;warning="Phone watchdog unavailable";Log.e("TurtleCam",warning,e);
        }
    }
    private void vibrateStop(){
        try{
            Vibrator motor=getSystemService(VibratorManager.class).getDefaultVibrator();
            if(motor.hasVibrator()){
                motor.vibrate(VibrationEffect.createWaveform(new long[]{0,230,150,230},-1),
                    new VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_NOTIFICATION).build());
                Log.i("TurtleCam","Stop vibration requested");
            }
        }catch(RuntimeException e){Log.w("TurtleCam","Stop vibration unavailable",e);}
    }
    private void signalStop(int phase){
        if(!signalArmed)return;
        signalArmed=false;
        int cause=manualStop && phase!=6?RecordingWatch.NORMAL:stopCause;
        watchState=watchId+" end "+cause+" 0";
        if(controls.get(75)==0)return;
        int pattern=controls.get(77+cause);
        boolean viaPreview=pattern!=0 && previewPulse(pattern,watchId);
        WatchClient watcher=monitor;monitor=null;
        if((watcher==null || !watcher.send(cause+(viaPreview?RecordingWatch.PREVIEW:0))) &&
                pattern!=0 && controls.get(83)==1)vibrateStop();
    }
    private boolean previewPulse(int pattern,long id){
        // CameraManager cannot drive a torch owned by the active preview session.
        try{
            if(device==null || session==null || active==null || !foreground || ((status&255)!=4 && (status&255)!=5) ||
               !Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)))return false;
            CaptureRequest.Builder pulse=device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            pulse.addTarget(surface);
            pulse.set(CaptureRequest.FLASH_MODE,controls.get(24)==1?0:2);
            List<CaptureRequest> frames=Collections.nCopies(4,pulse.build());
            CameraCaptureSession ready=session;
            ready.captureBurst(frames,null,queue);
            if(pattern!=1)for(int j=1;j<3;j++)queue.postDelayed(()->{
                if(session!=ready || watchId!=id || !foreground || recording || reader!=null)return;
                try{ready.captureBurst(frames,null,queue);}catch(Exception e){Log.w("TurtleCam","Pulse unavailable",e);}
            },j*450);
            Log.i("TurtleCam","Stop pulse requested pattern="+pattern);
            return true;
        }catch(Exception e){Log.w("TurtleCam","Preview pulse unavailable",e);return false;}
    }
    private long savingDeadline;
    private synchronized void savingProgress(){
        if((status&255)!=4 || SystemClock.elapsedRealtime()>=savingDeadline)return;
        watchdog.removeCallbacksAndMessages(null);
        watchdog.postDelayed(()->timeout(4),Math.min(12000,savingDeadline-SystemClock.elapsedRealtime()));
        if(signalArmed){
            watchState=watchId+" saving "+(++lastSaved)+" 12000";
            if(monitor!=null)monitor.send(RecordingWatch.SAVING);
        }
    }
    private synchronized void publish(int phase) {
        if(phase==4 && (status&255)!=4)savingDeadline=SystemClock.elapsedRealtime()+45000;
        holdOrientation(phase==2 || phase==3 || phase==4 || phase==8);
        if(phase==4 && signalArmed && (status&255)!=4){
            watchState=watchId+" saving "+lastSaved+" 12000";
            if(monitor!=null)monitor.send(RecordingWatch.SAVING);
        }
        if(phase==0 || phase==1 || phase==5 || phase==6)signalStop(phase);
        int previous=status&255;
        if((phase==3 || (phase==8 && continuous)) && previous!=phase || (phase==5 && previous==4)){
            runOnUiThread(()->getWindow().getDecorView().performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK));
        }
        if(previous!=phase){
            watchdog.removeCallbacksAndMessages(null);
            if(!isDestroyed() && (phase==2 || phase==4))watchdog.postDelayed(()->timeout(phase),phase==4?12000:8000);
        }
        status = ((status & ~255) + 256) | phase;
        if(phase==1 || phase==5 || phase==6)runOnUiThread(this::showUpdate);
        Log.i("TurtleCam","phase="+phase+" seq="+(status>>>8)+(phase==1 && !warning.isEmpty()?" reason="+warning:""));
    }
    private synchronized void timeout(int phase){
        if((status&255)!=phase || isDestroyed())return;
        Throwable stack=new Throwable("Capture worker");
        stack.setStackTrace(worker.getStackTrace());
        if(signalArmed)stopCause=RecordingWatch.FREEZE;
        warning=(phase==2?"Starting":"Saving")+" timed out · Retry";
        Log.e("TurtleCam",warning,stack);
        publish(6);
        queue.postAtFrontOfQueue(()->{if((status&255)==6){closeCamera();publish(6);}});
    }
    private boolean granted(String permission) { return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED; }
    @Override public boolean onKeyDown(int key,android.view.KeyEvent event){
        int phase=status&255;
        if(key==android.view.KeyEvent.KEYCODE_VOLUME_UP || key==android.view.KeyEvent.KEYCODE_VOLUME_DOWN){
            if(event.getRepeatCount()==0){
                if(phase==1 || phase==5)exchange(1);
                else if(phase==3)exchange(2);
                else if(phase==8)exchange(9);
            }
            return true;
        }
        return super.onKeyDown(key,event);
    }
    private volatile long recordDeadline;
    private final Runnable countdownStart=()->{
        if(recordDeadline==0)return;
        recordDeadline=0;
        int phase=status&255;
        if(foreground && (phase==1 || phase==5) && focusReady())beginRequestedTake(phase);
    };
    private void beginRequestedTake(int phase){
        if(session==null || device==null){
            warning="Waiting for camera preview";
            publish(status&255);
            return;
        }
        displayInterrupted=false;
        try{
            if(controls.mode()==Profile.VIDEO || controls.mode()==Profile.INTERVAL)startTake();
            else{startRaw();if((status&255)==phase)publish(phase);}
        }catch(Exception e){fail(e);}
    }
    private void recordPressed(int phase){
        if(recordDeadline!=0){
            recordDeadline=0;
            queue.removeCallbacks(countdownStart);
            warning="Countdown cancelled";
            publish(phase);
            return;
        }
        int delay=controls.get(85);
        boolean confirming=confirmUntil>SystemClock.elapsedRealtime();
        if(delay<=0 || confirming){
            beginRequestedTake(phase);
            return;
        }
        warning="";
        recordDeadline=SystemClock.elapsedRealtime()+delay*1000L;
        queue.postDelayed(countdownStart,delay*1000L);
        publish(phase);
    }
    private void restoreBackground(int mode){
        backgroundEnabled=mode!=Profile.PHOTO && mode!=Profile.BURST && controls.prefs.getInt("c52",0)==1;
        controls.values.put(52,backgroundEnabled?1:0);
    }
    public int exchange(int command) {
        if(command>=1000 && command<10400)queue.post(()->option(command/100,command%100));
        switch(command){
            case 15:runOnUiThread(()->{
                showLevel=!showLevel;
                controls.prefs.edit().putBoolean("showLevel",showLevel).apply();
                preview.levelEnabled=showLevel;
                updateLevelSensor();
                preview.requestRender();
            });break;
            case 14:queue.post(()->{
                if(preview.clean && preview.gradeOutput && (preview.look==2?preview.custom:preview.displayLut)!=null && !preview.graded){
                    preview.graded=true;
                    preview.requestRender();
                    return;
                }
                preview.graded=false;
                preview.clean=!preview.clean;
                if(!preview.clean && idleReader!=null)closeIdleRenderer();
                controls.values.put(29,0);
                updateMenu();
                controls.prefs.edit().putBoolean("outputPreview",preview.clean).apply();
                int phase=status&255;
                if(controls.mode()==Profile.LOG && device!=null && (phase==1 || phase==5)){
                    idleUnsupported=false;
                    configure(false,phase==5);
                }
                preview.requestRender();
            });break;
            case 10:queue.post(()->{if(takingVideo())toggleFocusLock();else option(69,controls.get(69)==1?0:1);});break;
            case 7:runOnUiThread(()->{WindowManager.LayoutParams p=getWindow().getAttributes();p.screenBrightness=0f;getWindow().setAttributes(p);});break;
            case 8:runOnUiThread(()->{WindowManager.LayoutParams p=getWindow().getAttributes();p.screenBrightness=-1f;getWindow().setAttributes(p);});break;
            case 9:queue.post(()->{
                if((status&255)!=8 || reader==null)return;
                manualStop=true;
                publish(4);
                try{
                    if(reader!=null && session!=null && rawCount>0)saveRaw();
                    else{
                        if(session!=null){session.close();session=null;}
                        // No submitted frame exists to drain on a pre-roll cancel.
                        if(rawCount==0 && encoder!=null){encoder.close();encoder=null;}
                        releaseRaw();
                        rawResult=0;
                        warning="Capture cancelled";
                        if(device!=null && foreground && hasSurface)configure(false,false);
                        else publish(1);
                    }
                }catch(Exception e){fail(e);}
            });break;
            case -1:return iso;
            case -2:return shutterUs;
            case -3:return lowIso;
            case -4:return highIso;
            case -5:return lowUs;
            case -6:return highUs;
            case -7:return manualIso;
            case -8:return manualUs;
            case -9:return videoHeight;
            case -10:return granted(Manifest.permission.RECORD_AUDIO)?1:0;
            case -11:return rawSize==null?-1:rawCount;
            case -12:return inverted?1:0;
            case -16:{
                if(!foreground)return 0;
                SyncAudio a=audio;
                RawEncoder e=encoder;
                SurfaceVideo v=recorder;
                return a!=null?a.meter():e!=null?e.meter():v!=null?v.meter():0;
            }
            case -15:return preview==null?0:preview.monitor;
            case 6:preview.monitor=(preview.monitor+1)%3;preview.requestRender();break;
            case -13:return rawResult;
            case -14:return burstLength;
            case 13:queue.post(()->{
                if(controls.mode()!=Profile.LOG)return;
                option(73,0);option(46,2);
            });break;
            case 4:queue.post(()->{
                if(((status&255)==1 || (status&255)==5) && rawSize!=null && controls.mode()!=0 && controls.mode()!=3)startRaw();
            });break;
            case 5:queue.post(()->{
                if((status&255)==1 || (status&255)==5){
                    inverted=!inverted;
                    controls.prefs.edit().putBoolean("inverted",inverted).apply();
                    preview.inverted=inverted;
                    preview.requestRender();
                }
            });break;
        }
        if(command>=100000)queue.post(()->{
            if(!focusReady() || lowIso==0)return;
            temporaryExposure=false;
            // Zero releases only the requested axis. 100000 remains legacy full auto.
            if(command==100000){manualIso=manualUs=0;}
            else if(command==100001)manualIso=0;
            else if(command==200000)manualUs=0;
            else if(command>200000)manualUs=Math.min(highUs,Math.max(lowUs,command-200000));
            else manualIso=Math.min(highIso,Math.max(lowIso,command-100000));
            autoAxis=0;
            manualUs=Math.min(manualUs,1000000/(controls.convert25 && controls.get(11)==25?30:controls.get(11)));
            if(takingVideo() || heldIso>0 || fallbackLock){
                fallbackLock=false;
                heldIso=manualIso>0 && manualUs>0?manualIso:0;
                heldNs=heldIso>0?manualUs*1000L:0;
            }
            try{
                updateLiveRequest();
                controls.prefs.edit().putInt("manualIso",manualIso).putInt("manualUs",manualUs).apply();
            }catch(Exception e){warning="Exposure change unavailable";Log.w("TurtleCam",warning,e);}
        });
        if(command==3) runOnUiThread(()->{ prompted=false; openIfReady(); });
        if(command==1 || command==2) queue.post(()->{
            int phase=status & 255;
            if(command==1 && (phase==1 || phase==5))recordPressed(phase);
            else if(command==1)publish(phase);
            if(command==2 && recording) requestVideoStop();
        });
        return status;
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        orientationSensor=new android.view.OrientationEventListener(this){
            @Override public void onOrientationChanged(int angle){
                if(!gravityActive)displayTilt(angle);
                if(angle!=ORIENTATION_UNKNOWN)physicalAngle=Profile.snapAngle(physicalAngle,angle);
            }
        };
        worker.start();
        previewWorker.start();
        previewQueue=new Handler(previewWorker.getLooper());
        relayWorker.start();relay=new Handler(relayWorker.getLooper());

        controls=new Controls(getSharedPreferences("camera",MODE_PRIVATE));
        inverted=controls.prefs.getBoolean("inverted",false);
        cameraIndex=controls.prefs.getInt("cameraIndex",0);
        queue=new Handler(worker.getLooper());
        try{
            String token=new String(java.nio.file.Files.readAllBytes(new java.io.File(getFilesDir(),"remote-token").toPath()),java.nio.charset.StandardCharsets.UTF_8).trim();
            if(token.matches("[a-f0-9]{64}")){remoteLink=new RemoteLink(this,token);remoteLink.start();}
        }catch(Exception e){Log.i("TurtleCam","Remote not paired");}
        queue.post(this::recoverPending);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        getWindow().setFormat(android.graphics.PixelFormat.TRANSLUCENT);
        preview=new GpuPreview(this);
        cropMotion=new MotionCrop(getSystemService(android.hardware.SensorManager.class),queue);
        preview.clean=controls.prefs.getBoolean("outputPreview",false);
        try{preview.custom=Lut.restore(new java.io.File(getFilesDir(),"monitor.lut"));}
        catch(java.io.IOException e){if(controls.prefs.getInt("c43",0)==2)controls.prefs.edit().remove("c43").apply();}
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-1);
        addContentView(preview,lp);
        showLevel=controls.prefs.getBoolean("showLevel",false);
        preview.levelEnabled=showLevel;
        getSystemService(android.hardware.display.DisplayManager.class).registerDisplayListener(displayListener,queue);
        getWindow().getDecorView().addOnLayoutChangeListener((v,l,t,r,bottom,ol,ot,or,ob)->{
            if(r-l!=or-ol || bottom-t!=ob-ot)queue.post(this::resizePreview);
        });
    }
    void gpuReady(android.graphics.SurfaceTexture next){
        if(!foreground){if(next!=null && next!=input)next.release();return;}
        if(!backgroundTake)hasSurface=next!=null;
        queue.post(()->{
            if(backgroundTake){
                synchronized(relayLock){
                if(next!=null && next==input && surface!=null && surface.isValid()){hasSurface=foreground;return;}
                detachViewfinder();
                if(surface!=null)surface.release();
                if(input!=null && input!=next)input.release();
                input=next;
                if(next!=null)next.setDefaultBufferSize(viewSize.getWidth(),viewSize.getHeight());
                surface=next==null?null:new Surface(next);
                hasSurface=foreground && next!=null;
                }
                return;
            }
            hasSurface=foreground && next!=null;
            if(input!=next){
                boolean interrupted=takingVideo();
                if(interrupted){
                    stopCause=RecordingWatch.FAILURE;
                    manualStop=false;
                    warning="Recording interrupted by a display change";
                    displayInterrupted=true;
                }
                releaseInput();
                if(interrupted)warning="Recording interrupted by a display change · check clip library";
            }
            input=next;
            if(next==null)publish(6);
        });
        if(!backgroundTake)openIfReady();
    }
    private void releaseInput(){
        closeCamera();
        if(input!=null){input.release();input=null;}
    }
    boolean checkedUpdates;
    private String pendingUpdate;
    private boolean resumeInstall;
    boolean canUpdate(){
        int phase=status&255;
        return foreground && !isDestroyed() && !isFinishing() && recordDeadline==0
            && (phase==1 || phase==5 || phase==6) && getSharedPreferences("join-v1",MODE_PRIVATE).getAll().isEmpty();
    }
    void updateReady(String version){
        pendingUpdate=version;
        showUpdate();
    }
    private void showUpdate(){
        if(!canUpdate())return;
        if(resumeInstall){
            resumeInstall=false;
            Updater.install(this);
        }else if(pendingUpdate!=null){
            String version=pendingUpdate;
            pendingUpdate=null;
            Updater.prompt(this,version);
        }
    }
    private boolean notificationChecked,notificationPending;
    @Override public void onStop(){
        if(!notificationPending && !isChangingConfigurations())notificationChecked=false;
        super.onStop();
    }
    private boolean requestLaunchNotifications(){
        if(Build.VERSION.SDK_INT<33 || notificationChecked || backgroundTake)return false;
        notificationChecked=true;
        String permission=Manifest.permission.POST_NOTIFICATIONS;
        if(granted(permission))return false;
        android.content.SharedPreferences prefs=getSharedPreferences("launch",MODE_PRIVATE);
        if(prefs.getBoolean("asked",false) && !shouldShowRequestPermissionRationale(permission)){
            new android.app.AlertDialog.Builder(this)
                .setTitle("Allow TurtleCam notifications?")
                .setMessage("Show the recording status, Stop button and recording alerts.")
                .setNegativeButton("Not now",null)
                .setPositiveButton("Open settings",(d,w)->{
                    android.content.Intent intent=new android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName());
                    notificationPending=true;
                    try{startActivityForResult(intent,922);}
                    catch(android.content.ActivityNotFoundException e){notificationPending=false;}
                }).show();
            return false;
        }
        prefs.edit().putBoolean("asked",true).apply();
        notificationPending=true;
        requestPermissions(new String[]{permission},22);
        return true;
    }
    @Override public void onResume(){super.onResume();orientationSensor.enable();foreground=true;updateLevelSensor();preview.onResume();showUpdate();
        if(!checkedUpdates && (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0)
            Updater.check(this);
    }
    @Override public void onPause(){orientationSensor.disable();WindowManager.LayoutParams p=getWindow().getAttributes();p.screenBrightness=-1f;getWindow().setAttributes(p);foreground=false;updateLevelSensor();hasSurface=false;preview.setPreserveEGLContextOnPause(backgroundTake);preview.onPause();queue.post(()->{if(!backgroundTake)releaseInput();});super.onPause();}
    @Override public void onDestroy(){getSystemService(android.hardware.display.DisplayManager.class).unregisterDisplayListener(displayListener);watchdog.removeCallbacksAndMessages(null);if(remoteLink!=null)remoteLink.close();queue.post(()->{closeCamera();previewWorker.quitSafely();});worker.quitSafely();relayWorker.quitSafely();super.onDestroy();}
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] r){
        super.onRequestPermissionsResult(code,p,r);
        if(code==22)notificationPending=false;
        if(code==21 && backgroundEnabled && granted(Manifest.permission.POST_NOTIFICATIONS))explainBackground();
        openIfReady();
    }
    private void openIfReady(){
        if(!foreground || !hasSurface || backgroundTake)return;
        if(!granted(Manifest.permission.CAMERA)){
            if(!prompted){
                prompted=true;
                requestPermissions(new String[]{Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO},10);
            }else queue.post(()->publish(7));
            return;
        }
        if(requestLaunchNotifications())return;
        int displayRotation=getDisplay().getRotation()*90;
        queue.post(()->open(displayRotation));
    }
    private void open(int displayRotation){
        closeCamera();
        int token=generation;
        try{
            CameraManager manager=getSystemService(CameraManager.class);
            if(!probed){
                try{Probe.save(manager,getFilesDir());probed=true;}
                catch(Exception e){Log.w("TurtleCam","Probe incomplete",e);}
            }
            String id=null;
            List<String> cameras=new ArrayList<>();int rear=0;
            for(String candidate:manager.getCameraIdList()){
                CameraCharacteristics info=manager.getCameraCharacteristics(candidate);
                Log.i("TurtleCam","Lens "+candidate+" ISO "+info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                    +" capabilities "+Arrays.toString(info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)));
                if(Objects.equals(info.get(CameraCharacteristics.LENS_FACING),CameraCharacteristics.LENS_FACING_BACK))cameras.add(rear++,candidate);
                else cameras.add(candidate);
            }
            int logicalCount=cameras.size();
            Map<String,String> owners=new HashMap<>();
            for(String logical:new ArrayList<>(cameras)){
                for(String physical:new TreeSet<>(manager.getCameraCharacteristics(logical).getPhysicalCameraIds())){
                    if(cameras.contains(physical) || unavailableLenses.contains(physical))continue;
                    try{
                        CameraCharacteristics lens=manager.getCameraCharacteristics(physical);
                        if(lens.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)==null)continue;
                        cameras.add(physical);
                        owners.put(physical,logical);
                    }catch(CameraAccessException | IllegalArgumentException e){Log.w("TurtleCam","Lens unavailable "+physical,e);}
                }
            }
            cameraCount=cameras.size();
            if(cameraIndex>=cameraCount)cameraIndex=0;
            if(cameraCount>0)id=cameras.get(cameraIndex);
            if(id==null)throw new IllegalStateException("Rear camera unavailable");
            CameraCharacteristics info=manager.getCameraCharacteristics(id);
            characteristics=info;
            physicalLens=cameraIndex>=logicalCount?id:null;
            String parent=owners.getOrDefault(id,id);
            Log.i("TurtleCam","Lens route "+parent+" / "+physicalLens);
            Range<Integer> gain=info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            Range<Long> time=info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
            lowIso=highIso=lowUs=highUs=0;
            if(gain!=null && time!=null && Arrays.stream(info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES))
                .anyMatch(x->x==CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)){
                lowIso=gain.getLower();highIso=Math.min(gain.getUpper(),99999);
                lowUs=(int)((time.getLower()+999)/1000);highUs=(int)(Math.min(33333000L,time.getUpper())/1000);
                if(lowUs>highUs)lowIso=0;
            }
            boolean front=Objects.equals(info.get(CameraCharacteristics.LENS_FACING),CameraCharacteristics.LENS_FACING_FRONT);
            rotation=(info.get(CameraCharacteristics.SENSOR_ORIENTATION)+(front?displayRotation:-displayRotation)+360)%360;
            Log.i("TurtleCam","sensor="+info.get(CameraCharacteristics.SENSOR_ORIENTATION)+" display="+displayRotation+" timebase="+info.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE));
            android.hardware.camera2.params.StreamConfigurationMap map=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size[] raw=map.getOutputSizes(ImageFormat.RAW_SENSOR);
            rawSize=raw==null?null:Arrays.stream(raw).max(Comparator.comparingLong(s->(long)s.getWidth()*s.getHeight())).orElse(null);
            List<Size> supported=Arrays.asList(map.getOutputSizes(android.graphics.SurfaceTexture.class));
            size=null;
            for(Size s:map.getOutputSizes(android.media.MediaCodec.class)){
                if(s.getWidth()<=1920 && s.getHeight()<=1080 && supported.contains(s)
                    && (size==null || s.getWidth()*s.getHeight()>size.getWidth()*size.getHeight()))size=s;
            }
            if(size==null)throw new IllegalStateException("No compatible video size");
            Size selected=size;
            // Keep the sensor field available independently of video resolution.
            viewSize=size;
            if(rawSize!=null){
                double aspect=(double)rawSize.getWidth()/rawSize.getHeight();
                viewSize=supported.stream().filter(v->v.getWidth()<=1920 && v.getHeight()<=1080
                    && Math.abs((double)v.getWidth()/v.getHeight()-aspect)<.015)
                    .max(Comparator.comparingInt(Size::getWidth)).orElse(size);
            }
            preview.width=viewSize.getWidth();
            preview.height=viewSize.getHeight();
            input.setDefaultBufferSize(viewSize.getWidth(),viewSize.getHeight());
            videoHeight=selected.getHeight();
            controls.init(info,size,map.getOutputSizes(android.media.MediaCodec.class),granted(Manifest.permission.RECORD_AUDIO));
            controls.values.put(29,0);
            zoomRatio=zoomTarget=1;
            preview.meterMode=controls.prefs.getInt("meterMode",0);
            cropMotion.load(controls.prefs);
            logTarget=cropMotion.zoom=Math.max(1,Math.min(4,controls.prefs.getFloat("logZoom."+cameraIndex,1)));
            if(controls.choices.containsKey(22)){
                List<Integer> ratios=new ArrayList<>();
                Range<Float> limits=info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                if(limits!=null){
                    for(int i=1;i<=Math.min(100,Math.round(limits.getUpper()*10));i++)
                        if(limits.contains(i/10f))ratios.add(i);
                    if(!ratios.isEmpty()){
                        controls.add(22,ratios);
                        int saved=controls.prefs.getInt("zoom."+id,10);
                        controls.values.put(22,ratios.contains(saved)?saved:ratios.contains(10)?10:ratios.get(0));
                        // Read the legacy tenths preference once if no continuous value exists.
                        zoomRatio=zoomTarget=limits.clamp(controls.prefs.getFloat("continuousZoom."+id,saved/10f));
                    }
                }
            }
            controls.add(63,0,1,2,3,4,5,6);
            controls.add(62,0,1);
            controls.add(38,java.util.stream.IntStream.range(0,cameraCount).toArray());
            controls.values.put(38,cameraIndex);
            controls.add(49,0,1);
            controls.add(50,remoteLink==null?new int[]{0,2}:new int[]{0,1,2});
            controls.add(51,0,1,2,3,4,5);
            controls.add(52,0,1);
            controls.add(75,1,0);
            controls.add(85,0,3,10);
            controls.add(87,0,250,500,1000,2000,4000);
            controls.add(88,2500,750,1500,4000,6000);
            controls.add(89,0,4096,16384);
            controls.add(91,75,25,50,100);
            controls.add(92,10,5,15,20,25,30);
            controls.add(93,350,100,200,500,800,1200);
            controls.add(94,0,1,2);
            controls.add(95,0,1);
            controls.add(96,0,15,30,45);
            controls.add(97,800,200,400,640,1000,1250,1600,3200);
            controls.add(98,18,12,15,20,22,25);
            controls.add(100,0,1,2);
            controls.add(101,0,1,2,3);
            controls.add(102,0,1,2);
            controls.add(103,0,1);
            boolean gyroAvailable=getSystemService(android.hardware.SensorManager.class).getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE)!=null &&
                Objects.equals(info.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE),1);
            controls.add(90,gyroAvailable?new int[]{0,1}:new int[]{0});
            Float nearest=info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            controls.add(99,nearest!=null && nearest>0?new int[]{0,1,2,3,4,5,6,8,10}:new int[]{0});
            int breathing=controls.prefs.getInt("breathing."+cameraIndex+"."+physicalLens,0);
            if(controls.choices.get(99).contains(breathing))controls.values.put(99,breathing);
            controls.add(77,1,0,2,3);
            for(int key=78;key<=80;key++)controls.add(key,2,0,1,3);
            for(int key=81;key<=82;key++)controls.add(key,3,0,1,2);
            controls.add(83,1,0);controls.add(84,1,0);
            controls.add(66,1,2,0);
            controls.add(35,1024,256,512,2048,4096,8192,0);
            if(!controls.choices.containsKey(54))controls.add(54,2,0,1);

            controls.add(43,0,1,2,3,4,5,6,7,8);
            controls.add(57,0,1,2,3);
            controls.range(48,0,-18,12,1);
            Size[] ten=map.getOutputSizes(ImageFormat.RAW10);
            if(rawSize!=null){
                List<Integer> formats=new ArrayList<>(Collections.singletonList(0));
                if(ten!=null && Arrays.asList(ten).contains(rawSize))formats.add(1);
                Integer cfa=info.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
                if(cfa!=null && cfa>=0 && cfa<=3 && rawSize.getWidth()%4==0 && rawSize.getHeight()%4==0
                    && RawEncoder.supported(rawSize.getWidth(),rawSize.getHeight(),24)!=null){
                    formats.add(2);formats.add(3);formats.add(4);formats.add(5);formats.add(6);
                    for(int profile=7;profile<=Profile.CURVE.length+1;profile++)formats.add(profile);
                    controls.add(46,java.util.stream.IntStream.range(0,Profile.GAMUT.length).toArray());controls.add(76,0,50,100);
                    int oldNr=controls.prefs.getInt("c76",0);
                    controls.values.put(76,oldNr==0?0:oldNr<75?50:100);
                    controls.add(59,0,1,2,3);controls.add(60,0,1,2,3);controls.add(58,0,1,2,3,4);controls.range(47,0,-10,10,1);
                    controls.add(54,2,0,1);controls.add(56,0,1);
                }
                if(formats.contains(2)){
                    List<Integer> heights=new ArrayList<>(Collections.singletonList(0));
                    for(int h:new int[]{1080,720,2160,2072,1920,1632,1616,1600}){
                        int w=RawEncoder.outputWidth(h,rawSize.getWidth());
                        int scale=h<=1080?2:1;
                        if(w*scale<=rawSize.getWidth() && h*scale<=rawSize.getHeight() &&
                            RawEncoder.outputCodec(w,h,24,0)!=null)heights.add(h);
                    }
                    if(RawEncoder.outputCodec(rawSize.getWidth(),rawSize.getHeight(),24,0)!=null)heights.add(1);
                    controls.add(71,heights);
                    if(!controls.prefs.contains("c71") && heights.contains(1080) && "SM7635".equalsIgnoreCase(Build.SOC_MODEL))
                        controls.values.put(71,1080);
                    controls.defaultNoise();
                }
                
                
                controls.add(61,0,1,2,3);
                controls.add(62,0,1);
                if(rawSize.getWidth()%8==0 && rawSize.getHeight()%4==0)controls.add(45,0,1,2);
                Log.i("TurtleCam","RAW video modes "+formats);
            }
            controls.profiles(rawSize!=null,rawSize!=null && ten!=null && Arrays.asList(ten).contains(rawSize),controls.choices.containsKey(46),lowIso>0);
            refreshCadence();
            restoreBackground(controls.mode());
            int savedIso=controls.prefs.getInt("manualIso",0);
            int savedUs=controls.prefs.getInt("manualUs",0);
            if(lowIso>0 && (savedIso>0 || savedUs>0)){
                manualIso=savedIso==0?0:Math.max(lowIso,Math.min(highIso,savedIso));
                int fps=controls.convert25 && controls.get(11)==25?30:controls.get(11);
                manualUs=savedUs==0?0:Math.max(lowUs,Math.min(Math.min(highUs,1000000/fps),savedUs));
            }
            StringBuilder labels=new StringBuilder();
            for(int i=0;i<cameras.size();i++){
                CameraCharacteristics lens=manager.getCameraCharacteristics(cameras.get(i));
                float[] mm=lens.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                labels.append(-100-i).append(',').append(mm==null || mm.length==0?0:Math.round(mm[0]*100))
                    .append(',').append(Objects.equals(lens.get(CameraCharacteristics.LENS_FACING),0)?1:0).append(';');
            }
            lensLabels=labels.toString();
            defaultUhdCodec();
            refreshRateModes();
            warning="";
            updateMenu();
            manager.openCamera(parent,new CameraDevice.StateCallback(){
                public void onOpened(CameraDevice d){
                    if(generation!=token){d.close();return;}
                    device=d;
                    queue.post(telemetry);
                    surface=new Surface(input);
                    configure(false,false);
                }
                public void onDisconnected(CameraDevice d){onError(d,-1);}
                public void onError(CameraDevice d,int code){
                    d.close();
                    if(generation==token)fail(new IllegalStateException("Camera error "+code));
                }
            },queue);
        }catch(Exception e){fail(e);}
    }
    private int settledIso,sceneFlicker;
    private long settledNs;
    private boolean temporaryExposure;
    private volatile int heldIso;
    private long heldNs;
    private int heldBaseIso,heldBaseBias;
    private int exposureChecks;
    private volatile boolean fallbackLock;
    private boolean waitingForAe;
    private long aeDeadline;
    private static native int adjustExposure(int value,float luma,float ev,int elapsed);
    private long lastMeter;
    private int autoAxis;
    private boolean priority(){return (manualIso>0)!=(manualUs>0);}
    private int frameUs(){return 1000000/(controls.convert25 && controls.get(11)==25?30:controls.get(11));}
    private int boundAxis(int v){
        return manualIso==0?Math.max(lowIso,Math.min(highIso,v)):Math.max(lowUs,Math.min(Math.min(frameUs(),highUs),v));
    }
    private void meterPriority(){
        if(!priority() || heldIso>0 || !focusReady())return;
        long time=preview.lumaTime;
        if(time<=lastMeter || SystemClock.elapsedRealtime()-time>500)return;
        int ms=(int)Math.min(400,time-lastMeter);
        lastMeter=time;
        int next=boundAxis(adjustExposure(autoAxis,preview.displayLuma,controls.get(27),ms));
        if(next==autoAxis)return;
        autoAxis=next;
        try{updateLiveRequest();}catch(Exception e){warning="Priority metering interrupted";}
    }
    private void measureFrame(TotalCaptureResult result){
        meterPriority();
        if(heldIso>0 && exposureChecks<5 && result.getRequest().get(CaptureRequest.SENSOR_SENSITIVITY)!=null){
            Integer actual=result.get(CaptureResult.SENSOR_SENSITIVITY);
            Long ns=result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            if(actual!=null && ns!=null){
                exposureChecks++;
                if(actual!=heldIso || Math.abs(ns-heldNs)>heldNs/100)
                    Log.w("TurtleCam","Exposure mismatch frame="+result.getFrameNumber()+" requested="+heldIso+"/"+heldNs+" actual="+actual+"/"+ns);
            }
        }
        Long ts=result.get(CaptureResult.SENSOR_TIMESTAMP);
        if(ts!=null){
            if(ts<=fpsStart || fpsStart==0){fpsStart=ts;fpsFrames=0;}
            else if(++fpsFrames>0 && ts-fpsStart>=500000000L){
                measuredFps=(int)Math.round(fpsFrames*1e10/(ts-fpsStart));
                fpsStart=ts;fpsFrames=0;
            }
        }
        Integer gain=result.get(CaptureResult.SENSOR_SENSITIVITY);
        Long ns=result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        if(gain==null || ns==null)return;
        if(recording || (status&255)==8){
            iso=gain;shutterUs=(int)(ns/1000);

            return;
        }
        Integer ae=result.get(CaptureResult.CONTROL_AE_STATE);
        if(manualIso==0 && (ae==null || ae==2 || ae==3 || ae==4)){
            settledIso=gain;settledNs=ns;
            Integer flicker=result.get(CaptureResult.STATISTICS_SCENE_FLICKER);
            sceneFlicker=flicker==null?0:flicker;
        }
    }
    private boolean lockForTake(boolean raw){
        if(temporaryExposure)return true;
        if(controls.get(67)!=1 || (benchSeconds>0 && !userBenchmark))return true;
        if(raw && (controls.mode()==Profile.PHOTO || controls.mode()==Profile.BURST))return true;
        if(priority()){
            heldIso=manualIso==0?Math.max(lowIso,iso):manualIso;
            heldNs=(manualUs==0?Math.max(lowUs,Math.min(frameUs(),shutterUs)):manualUs)*1000L;
            fallbackLock=false;
            return true;
        }
        if(manualIso==0 && settledIso==0){
            if(!waitingForAe){waitingForAe=true;aeDeadline=SystemClock.elapsedRealtime()+1800;}
            if(SystemClock.elapsedRealtime()>=aeDeadline){
                waitingForAe=false;warning="Exposure unsettled · try again";publish(1);return false;
            }
            int token=generation;
            publish(2);
            queue.postDelayed(()->{
                if(token!=generation || (status&255)!=2)return;
                if(raw)startRaw();else startTake();
            },100);
            return false;
        }
        waitingForAe=false;
        fallbackLock=lowIso==0;
        exposureChecks=0;
        heldIso=manualIso==0?settledIso:manualIso;
        if(!fallbackLock)heldIso=Math.max(lowIso,Math.min(highIso,heldIso));
        heldNs=manualIso==0?settledNs:manualUs*1000L;
        if(!fallbackLock && manualIso==0 && heldNs>0){
            heldNs=Profile.autoShutter(controls.get(11),sceneFlicker,settledNs,settledIso,lowIso,highIso,lowUs*1000L,highUs*1000L);
            heldIso=(int)Math.max(lowIso,Math.min(highIso,Math.round(settledNs*(double)settledIso/heldNs)));
        }
        heldBaseIso=heldIso;
        heldBaseBias=controls.get(27);
        Log.i("TurtleCam","Exposure locked ISO="+heldIso+" ns="+heldNs+" AE="+fallbackLock);
        return true;
    }
    private void clearHold(){
        temporaryExposure=false;
        heldIso=settledIso=0;heldNs=settledNs=0;fallbackLock=waitingForAe=false;
        focusUnlockedForTake=false;focusRamp=null;
    }
    private Float focusRamp;
    private int focusRampId;
    private void rampFocus(int target){
        int id=++focusRampId;
        if(!takingVideo() || target<0 || meteredDistance==null){focusRamp=null;return;}
        float from=focusRamp==null?meteredDistance:focusRamp;
        focusRamp=from;
        CameraCaptureSession owner=session;
        int delay=Math.max(16,1000/controls.get(11));
        int steps=controls.get(87)==0?4:Math.max(1,controls.get(87)/delay);
        for(int i=1;i<=steps;i++){
            int step=i;
            float fraction=(float)step/steps;
            float weight=fraction*fraction*(3-2*fraction);
            queue.postDelayed(()->{
                if(id!=focusRampId || focusRamp==null || owner!=session || !takingVideo())return;
                focusRamp=step==steps?null:from+(target/10f-from)*weight;
                try{updateLiveRequest();}catch(CameraAccessException | IllegalStateException e){Log.w("TurtleCam","Focus ramp stopped",e);}
            },i*delay);
        }
    }
    private void applyExposure(CaptureRequest.Builder b){
        boolean pinned=heldIso>0 && !fallbackLock;
        preview.meterPriority=priority() && !pinned;
        if(priority())autoAxis=boundAxis(autoAxis>0?autoAxis:manualIso==0?iso:shutterUs);
        int actualIso=pinned?heldIso:manualIso==0 && priority()?autoAxis:manualIso;
        int actualUs=Math.min(frameUs(),manualUs==0?autoAxis:manualUs);
        controls.apply(b,characteristics,actualIso!=0);
        if(controls.mode()!=Profile.VIDEO && controls.mode()!=Profile.INTERVAL && controls.choices.containsKey(25))
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,0);
        if(controls.choices.containsKey(22)){
            boolean video=controls.mode()==Profile.VIDEO || controls.mode()==Profile.INTERVAL;
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO,video?zoomRatio:1f);
        }
        if(focusRamp!=null && controls.get(23)>=0 && takingVideo())b.set(CaptureRequest.LENS_FOCUS_DISTANCE,focusRamp);
        if(focusState>0 && focusState<4 && controls.get(23)<0){
            b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_AUTO);
            Integer max=characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
            if(max!=null && max>0)b.set(CaptureRequest.CONTROL_AF_REGIONS,focusRegion==null?null:new android.hardware.camera2.params.MeteringRectangle[]{focusRegion});
        }else if(focusRegion==null){Integer max=characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);if(max!=null && max>0)b.set(CaptureRequest.CONTROL_AF_REGIONS,null);}
        boolean taking=recording || (status&255)==2 || (status&255)==8;
        if(Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)))b.set(CaptureRequest.CONTROL_AE_LOCK,fallbackLock);
        if(controls.choices.containsKey(68))b.set(CaptureRequest.CONTROL_AWB_LOCK,taking && controls.get(68)==1 && controls.get(64)==0);
        if(!taking)heldDistance=null;
        if(taking && focusState==0 && controls.get(23)<0 && ((controls.get(69)==1 && !focusUnlockedForTake) || focusLock)){
            if(heldDistance==null)heldDistance=meteredDistance;
            if(heldDistance!=null){
                b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_OFF);
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE,heldDistance);
            }
        }
        b.set(CaptureRequest.CONTROL_AE_MODE,actualIso==0?CaptureRequest.CONTROL_AE_MODE_ON:CaptureRequest.CONTROL_AE_MODE_OFF);
        b.set(CaptureRequest.SENSOR_SENSITIVITY,actualIso==0?null:actualIso);
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME,actualIso==0?null:(pinned?heldNs:actualUs*1000L));
    }
    private void updateLiveRequest() throws CameraAccessException{
        if(!focusReady())return;
        if(takingSensorVideo()){
            applyExposure(sensorRequest);
            session.setRepeatingRequest(sensorRequest.build(),sensorCallback,queue);
        }else repeat();
    }
    private void repeat() throws CameraAccessException{
        if(session instanceof CameraConstrainedHighSpeedCaptureSession){
            CameraConstrainedHighSpeedCaptureSession fast=(CameraConstrainedHighSpeedCaptureSession)session;
            int fps=controls.get(11);
            active.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,new Range<>(fps,fps));
            fast.setRepeatingBurst(fast.createHighSpeedRequestList(active.build()),meter,queue);
            return;
        }
        applyExposure(active);
        CaptureRequest frame=active.build();
        if(controls.convert25 && controls.get(11)==25 && recorder!=null && intervalTarget==null && (recording || (status&255)==2)){
            Surface video=recorder.getSurface();
            active.removeTarget(video);
            CaptureRequest viewOnly=active.build();
            active.addTarget(video);
            session.setRepeatingBurst(Arrays.asList(frame,frame,frame,viewOnly,frame,frame),meter,queue);
        }else session.setRepeatingRequest(frame,meter,queue);
    }
    private Surface intervalTarget;
    private long nextSample;
    private final Runnable sample=new Runnable(){
        public void run(){
            if(!recording || intervalTarget==null)return;
            try{
                active.addTarget(intervalTarget);
                CaptureRequest shot=active.build();
                active.removeTarget(intervalTarget);
                session.capture(shot,meter,queue);
                nextSample+=controls.get(34)*1000L;
                queue.postAtTime(this,Math.max(nextSample,SystemClock.uptimeMillis()+100));
            }catch(Exception e){fail(e);}
        }
    };
    private int configurationId;
    private ImageReader idleReader;
    private RawEncoder idleRenderer;
    private final HandlerThread previewWorker=new HandlerThread("OutputGPU");
    private Handler previewQueue;
    private volatile long previewGeneration;
    private final java.util.concurrent.atomic.AtomicBoolean previewBusy=new java.util.concurrent.atomic.AtomicBoolean();
    private Image idleImage;
    private final TreeMap<Long,TotalCaptureResult> idleResults=new TreeMap<>();
    private long nextIdleFrame;
    private boolean idlePrepared;
    private boolean idleUnsupported;

    private void closeIdleRenderer(){
        idlePrepared=false;
        preview.idleEpoch=++previewGeneration;
        preview.resetMonitor();
        previewQueue.post(()->{
            if(idleRenderer!=null){
                idleRenderer.close();
                idleRenderer=null;
            }
        });
    }
    private void closeIdle(){
        if(idleImage!=null)idleImage.close();
        idleImage=null;
        if(idleReader!=null){
            ImageReader old=idleReader;
            old.setOnImageAvailableListener(null,null);
            previewQueue.post(old::close);
        }
        idleReader=null;
        idleResults.clear();
        closeIdleRenderer();
        nextIdleFrame=0;
    }
    private Runnable prepareIdle(long epoch){
        int output=controls.output();
        boolean rec709=output==5 || (output!=3 && output!=4 && controls.get(46)==1);
        boolean bake=controls.get(56)==1;
        Lut lut=controls.get(43)>=6?preview.displayLut:preview.custom;
        int baked=bake && lut!=null?new int[]{3,1,2,4}[controls.get(57)]:-1;
        RawEncoder gpu=new RawEncoder();
        gpu.lensMatrix=lensMatrix();
        gpu.processing(controls,cropMotion,preview);
        gpu.directHeight=controls.get(71);
        gpu.gamut=output==3 || output==4?0:controls.get(46);
        gpu.sharpness=controls.get(60);
        gpu.recover=controls.get(59);
        gpu.denoise=controls.get(76);
        gpu.stops=controls.get(58);
        CameraCharacteristics info=characteristics;
        Size sensor=rawSize;
        int fps=controls.get(11),tint=controls.get(47),strength=controls.get(55);
        return ()->{
            idleRenderer=gpu;
            try{
                gpu.start(null,info,sensor.getWidth(),sensor.getHeight(),fps,0,output-2,0,rec709,tint,0,0,baked);
                if(baked>=0)gpu.bake(lut,strength*.01f);
                if(epoch==previewGeneration)gpu.monitorIdle(preview,epoch,baked>=0);
            }catch(Exception e){throw new IllegalStateException(e);}
        };
    }
    private void fallbackIdle(){
        idleUnsupported=true;
        warning="RAW preview unavailable · camera feed";
        configure(false,false);
    }
    private void renderIdle(){
        if(idleImage==null || idleReader==null)return;
        long ts=idleImage.getTimestamp();
        TotalCaptureResult meta=idleResults.get(ts);
        if(meta==null)return;
        idleResults.headMap(ts,true).clear();
        Image frame=idleImage;
        idleImage=null;
        if(!preview.clean || ts<nextIdleFrame || !foreground || !preview.visibleForMonitor()
                || !previewBusy.compareAndSet(false,true)){
            frame.close();
            return;
        }
        nextIdleFrame=ts+50000000L;
        long epoch=previewGeneration;
        Runnable setup=idlePrepared?null:prepareIdle(epoch);
        idlePrepared=true;
        previewQueue.post(()->{
            try{
                if(epoch!=previewGeneration)return;
                if(setup!=null)setup.run();
                if(epoch==previewGeneration)idleRenderer.renderPreview(frame,meta);
            }catch(Exception e){
                Log.w("TurtleCam","Idle RAW preview",e);
                queue.post(()->{if(epoch==previewGeneration)fallbackIdle();});
            }finally{
                frame.close();
                previewBusy.set(false);
            }
        });
    }
    private void configure(boolean take,boolean saved){
        int id=++configurationId;
        if(!take){
            clearHold();
            // The previous preview is no longer usable. Only onConfigured may
            // advertise Ready after the new repeating request succeeds.
            int phase=status&255;
            if(phase==1 || phase==5)publish(0);
        }
        int token=generation;
        try{
            if(session!=null){session.close();session=null;}
            closeIdle();
            boolean fast=take && controls.highSpeed();
            if(input!=null)input.setDefaultBufferSize(fast?recordWidth():viewSize.getWidth(),fast?controls.get(10):viewSize.getHeight());
            CaptureRequest.Builder request=device.createCaptureRequest(take?CameraDevice.TEMPLATE_RECORD:CameraDevice.TEMPLATE_PREVIEW);
            List<Surface> outputs=new ArrayList<>();
            Surface view=take && offscreen!=null?offscreen.getSurface():surface;
            outputs.add(view);
            request.addTarget(view);
            if(!take && preview.clean && controls.mode()==Profile.LOG && !idleUnsupported){
                ImageReader source=ImageReader.newInstance(rawSize.getWidth(),rawSize.getHeight(),ImageFormat.RAW_SENSOR,4);
                idleReader=source;
                source.setOnImageAvailableListener(r->{
                    if(r!=idleReader)return;
                    Image frame=r.acquireLatestImage();
                    if(frame==null)return;
                    if(idleImage!=null)idleImage.close();
                    idleImage=frame;
                    renderIdle();
                },queue);
                outputs.add(source.getSurface());
                request.addTarget(source.getSurface());
                if(Controls.has(characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES),1))
                    request.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,1);
            }
            if(take){
                Surface encoder=recorder.getSurface();
                outputs.add(encoder);
                if(controls.get(34)>0)intervalTarget=encoder;
                else request.addTarget(encoder);
            }
            List<OutputConfiguration> streams=new ArrayList<>();
            for(Surface output:outputs){
                OutputConfiguration config=cameraOutput(output);
                // MediaCodec may otherwise receive monotonic timestamps, while
                // SyncAudio uses BOOTTIME and the sensor reports REALTIME.
                if(take && output==recorder.getSurface())
                    config.setTimestampBase(OutputConfiguration.TIMESTAMP_BASE_SENSOR);
                streams.add(config);
            }
            device.createCaptureSession(new SessionConfiguration(fast?SessionConfiguration.SESSION_HIGH_SPEED:SessionConfiguration.SESSION_REGULAR,
                streams,queue::post,new CameraCaptureSession.StateCallback(){
                public void onConfigured(CameraCaptureSession s){
                    if(id!=configurationId || generation!=token || (take && (status&255)!=2)){s.close();return;}
                    session=s;
                    try{
                        active=request;
                        if(take){recorder.start();beginStats();}
                        repeat();
                        if(take){
                            videoStartMs=SystemClock.elapsedRealtime();closedBytes=0;recording=true;if(!videoPilot)armSignal();queue.post(drainVideo);if(videoPilot)queue.postDelayed(completePilot,10000);publish(3);
                            if(intervalTarget!=null){nextSample=SystemClock.uptimeMillis();queue.post(sample);}
                        }
                        else {publish(saved?5:1);if(!saved)runHardwareCheck();}
                    }catch(Exception e){fail(e);}
                }
                public void onConfigureFailed(CameraCaptureSession s){
                    s.close();
                    if(id!=configurationId)return;
                    if(generation==token && idleReader!=null){fallbackIdle();return;}
                    if(generation==token && physicalLens!=null && !take){rejectLens(getDisplay().getRotation()*90);return;}
                    if(generation==token)fail(new IllegalStateException("Stream configuration failed"));
                }
            }));
        }catch(Exception e){fail(e);}
    }
    private Uri createVideoSegment(int segment){
        ContentValues row=new ContentValues();
        row.put(MediaStore.Video.Media.DISPLAY_NAME,takeStem+String.format(java.util.Locale.ROOT,"_%03d.mp4",segment));
        row.put(MediaStore.Video.Media.MIME_TYPE,"video/mp4");row.put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/TurtleCam");row.put(MediaStore.Video.Media.IS_PENDING,1);
        return getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,row);
    }
    private void publishVideoSegment(Uri uri)throws IOException{
        ContentValues row=new ContentValues();row.put(MediaStore.Video.Media.IS_PENDING,0);
        if(getContentResolver().update(uri,row,null,null)!=1)throw new IOException("Video segment publication failed");
    }
    private java.io.FileDescriptor rotateVideo(long pts)throws Exception{
        closedBytes+=Math.max(0,fd.getStatSize());
        fd.close();fd=null;
        publishVideoSegment(pending);
        pending=null;
        if(Environment.getExternalStorageDirectory().getUsableSpace()<reserve()+134217728L)
            {stopCause=RecordingWatch.STORAGE;throw new IOException("Storage reserve reached");}
        pending=createVideoSegment(++videoSegment);
        videoJoin.add(pending,pts);
        fd=getContentResolver().openFileDescriptor(pending,"rw");
        Log.i("TurtleCam","Video segment rollover "+videoSegment);
        return fd.getFileDescriptor();
    }
    private final Runnable drainVideo=new Runnable(){
        public void run(){
            if(!recording || recorder==null)return;
            try{
                recorder.drain(false);
                updateVideoCounters();
                queue.postDelayed(this,4);
            }catch(Exception e){
                Log.e("TurtleCam","Encoder interrupted",e);
                manualStop=false;warning="Encoder interrupted · check partial take";
                finishTake(true);
            }
        }
    };
    private long videoBytesPerSecond(){
        // CQ has no target bitrate. Use a conservative planning rate.
        int mbps=controls.get(66)==0?200:controls.get(13);
        if(recording || encoder!=null)mbps=Math.max(mbps,(int)Math.ceil(measuredRate*1.2));
        return mbps*125000L+64000;
    }
    private void defaultUhdCodec(){
        if(controls.prefs.contains("c12") || controls.get(10)<2160 || !controls.choices.get(12).contains(1))return;
        if(Controls.encoder("video/hevc",recordWidth(),controls.get(10),controls.get(11),controls.get(13)))
            controls.values.put(12,1);
    }
    private void startTake(){
        preview.resetMonitor();
        if(getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE){
            warning="Cool down before recording";publish(1);return;
        }
        if(controls.get(66)!=0 && !Controls.encoder(controls.get(12)==1?"video/hevc":"video/avc",recordWidth(),controls.get(10),controls.get(11),controls.get(13))){warning="Ordinary video encoder does not support selected mode";publish(1);return;}
        rawResult=0;
        warning="";
        if(controls.get(14)==1 && controls.playback()==0 && controls.get(34)==0 && !Objects.equals(characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE),1)){
            warning="No common camera and audio clock";publish(1);return;
        }
        if(Environment.getExternalStorageDirectory().getUsableSpace()<reserve()+134217728L){
            warning="Storage reserve reached";
            publish(1);
            return;
        }
        if(controls.highSpeed() && (controls.get(52)==1 || manualUs!=0 || manualIso!=0 || controls.get(67)!=0 || controls.get(69)!=0 || controls.get(68)!=0)){
            warning="High speed needs auto exposure, locks off and background off";publish(1);return;
        }
        if(!readyToRecord(videoBytesPerSecond()) || !lockForTake(false))return;
        videoFrames=videoDrops=videoSeconds=0;videoCounters=true;
        publish(2);
        try{
            if(controls.get(52)==1)armBackground();
            takeStem="TurtleCam_"+System.currentTimeMillis();videoSegment=1;
            pending=createVideoSegment(videoSegment);
            videoJoin=new JoinService.Take(takeStem+".mp4",false);
            videoJoin.add(pending,0);
            fd=getContentResolver().openFileDescriptor(pending,"rw");
            recorder=new SurfaceVideo();
            boolean audio=controls.playback()==0 && controls.get(34)==0 && controls.get(14)==1 && granted(Manifest.permission.RECORD_AUDIO);
            recorder.prepare(controls,recordWidth(),(rotation+extraRotation())%360,fd.getFileDescriptor(),
                audio,segmentCheck?16L*1024*1024:VIDEO_SEGMENT_BYTES,this::rotateVideo);
            configure(true,false);
        }catch(Exception e){fail(e);}
    }
    private boolean stopRequested;
    private void requestVideoStop(){
        if(stopRequested || !recording)return;
        manualStop=true;
        stopRequested=true;
        publish(4);
        SurfaceVideo take=recorder;
        // Allow a short GOP and AAC priming to arrive on a cold camera start.
        long until=SystemClock.elapsedRealtime()+2000;
        queue.post(new Runnable(){
            public void run(){
                if(!recording || recorder!=take)return;
                if(take.frames()<4 && SystemClock.elapsedRealtime()<until){
                    queue.postDelayed(this,20);
                    return;
                }
                finishTake(true);
            }
        });
    }
    private void finishTake(boolean restart){
        boolean libraryClip=!videoPilot;
        queue.removeCallbacks(previewStats);
        stopRequested=false;
        preview.resetMonitor();
        motion.stop();
        queue.removeCallbacks(sample);
        intervalTarget=null;
        publish(4);
        recording=false;
        try{
            queue.removeCallbacks(completePilot);
        queue.removeCallbacks(drainVideo);
            if(session!=null)session.stopRepeating();
            recorder.stop();
            updateVideoCounters();
            long ordinaryCount=recorder.frames();
            if(ordinaryCount>0)controls.prefs.edit().putInt("miss."+takeStem,videoDrops).apply();
            if(ordinaryCount==0){
                recorder.release();recorder=null;
                fd.close();fd=null;
                retainPending(pending);pending=null;
                videoPilot=false;
                disarmBackground();
                warning="Cancelled before the first video frame";
                if(restart && foreground && surface!=null)configure(false,false);
                else publish(1);
                return;
            }
            recorder.release();recorder=null;
            if(videoPilot){
                long elapsed=Math.max(1,SystemClock.elapsedRealtime()-videoStartMs);
                warning=ordinaryCount+" frames / "+elapsed+" ms · "+videoDrops+" dropped · "+(closedBytes+Math.max(0,fd.getStatSize()))*8/elapsed/1000+" Mb/s";
                controls.prefs.edit().putString("pilot."+routeKey(),warning).apply();
                if(videoDrops==0 && ordinaryCount>=controls.get(11)*9L && controls.mode()==Profile.VIDEO)saveRecommended();
                videoPilot=false;
            }
            fd.close();fd=null;
            publishVideoSegment(pending);
            queue.removeCallbacks(completePilot);
        queue.removeCallbacks(drainVideo);
            testVideo=pending;
            if(libraryClip)updateClipThumbnail(pending);
            videoJoin.finish(this,reserve(),ordinaryCount);
            if(segmentCheck){
                segmentCheck=false;
                Log.i("TurtleCam","Segment check finished segments="+videoSegment);
            }
            pending=null;
            disarmBackground();
            if(restart && foreground && surface!=null)configure(false,true);
            else if(restart)releaseInput();
        }catch(Exception e){fail(e);}
    }
    private java.nio.ByteBuffer readings;
    private static native boolean meterBayer(java.nio.ByteBuffer src,java.nio.ByteBuffer dst,int w,int h,int pitch,boolean packed,int phase,int white,int a,int b,int c,int d);
    private void sampleBayer(Image image,boolean packed){
        Integer white=characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
        Integer phase=characteristics.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        if(white==null || phase==null || phase>3)return;
        Image.Plane plane=image.getPlanes()[0];
        java.nio.ByteBuffer data=plane.getBuffer().slice().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int pitch=plane.getRowStride();
        int[] bins=new int[16],hits=new int[3];
        int mw=(image.getWidth()+28)/32,mh=(image.getHeight()+30)/32;
        boolean mask=preview.clipping;
        int length=80+(mask?mw*mh*4:0);
        if(readings==null || readings.capacity()!=length)readings=java.nio.ByteBuffer.allocateDirect(length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int clippedCount=0;
        int[] black=new int[4];
        android.hardware.camera2.params.BlackLevelPattern pedestal=characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
        if(pedestal!=null)pedestal.copyTo(black,0);
        if(!meterBayer(data,readings,image.getWidth(),image.getHeight(),pitch,packed,phase,white,black[0],black[1],black[2],black[3]))return;
        readings.clear();
        readings.asIntBuffer().get(bins).get(hits);
        clippedCount=readings.getInt(76);
        int count=mw*mh;
        if(mask)preview.rawMask(readings.position(80).slice(),mw,mh,Math.round(1000f*clippedCount/count));
        StringBuilder graph=new StringBuilder("RAW ");
        int peak=Arrays.stream(bins).max().orElse(1);
        for(int bin:bins)graph.append("▁▂▃▄▅▆▇█".charAt(7*bin/peak));
        bayerGraph=graph+String.format(Locale.US,"  R %.1f%% G %.1f%% B %.1f%%",100f*hits[0]/count,50f*hits[1]/count,100f*hits[2]/count);
    }
    private long rawBudget(){
        android.app.ActivityManager.MemoryInfo info=new android.app.ActivityManager.MemoryInfo();
        getSystemService(android.app.ActivityManager.class).getMemoryInfo(info);
        return Math.min(192L<<20,Math.max(0,info.availMem-info.threshold)/8);
    }
    private void startRaw(){
        if(session==null || device==null){warning="Waiting for camera preview";return;}
        currentStem=null;
        rawResult=0;
        if(controls.get(22)!=10 && controls.choices.containsKey(22)){
            controls.values.put(22,10);
            warning="RAW locks zoom to 1×";updateMenu();
        }
        continuous=benchSeconds>0 || controls.get(36)==1;
        int output=benchSeconds>0?benchMode:continuous?controls.output():0;
        boolean packed=output==1 && controls.choices.containsKey(44);
        boolean encode=output>=2;
        remoteRaw=benchSeconds==0 && controls.get(50)==1;
        if(remoteRaw && (!continuous || !packed || remoteLink==null)){warning="Laptop recording requires RAW10 Video and paired laptop";return;}
        compressedRaw=packed && (benchSeconds>0 && !userBenchmark || controls.get(49)==1);
        boolean rec709=output==5 || (output!=3 && output!=4 && controls.get(46)==1);
        int transfer=output>=2?output-2:0;
        boolean bakeLook=encode && (benchSeconds==0 || userBenchmark) && controls.get(56)==1;
        Lut selectedLut=controls.get(43)>=6?preview.displayLut:preview.custom;
        if(bakeLook && ((controls.get(43)==6 && transfer!=0) || (controls.get(43)==7 && transfer!=1) || (controls.get(43)==8 && transfer!=5))){
            warning="Conversion LUT requires its matching transfer";
            publish(1);
            return;
        }
        if(bakeLook && selectedLut==null){warning="Choose a LUT before baking";return;}
        int baked=bakeLook?new int[]{3,1,2,4}[controls.get(57)]:-1;
        String suffix=bakeLook?"_LUT_"+new String[]{"709","HLG","PQ","Linear"}[controls.get(57)]+".mp4":null;
        int encodedRate=benchSeconds>0 && !userBenchmark && !qualification?(output==2?120:80):controls.get(13);
        final int requestedRate=remoteRaw && controls.get(51)>0?controls.get(51):benchSeconds>0?benchFps:controls.get(11);
        takeFps=requestedRate;
        final boolean convert25=continuous && controls.convert25 && requestedRate==25 && controls.get(11)==25;
        android.hardware.camera2.params.StreamConfigurationMap streamMap=characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        long minimum=streamMap.getOutputMinFrameDuration(packed?ImageFormat.RAW10:ImageFormat.RAW_SENSOR,rawSize);
        if(minimum>0 && minimum>1000000000L/(convert25?30:requestedRate)+1000L){
            warning="RAW resolution cannot sustain "+requestedRate+" fps";userBenchmark=false;benchSeconds=benchMode=0;return;
        }
        int directHeight=encode && (benchSeconds==0 || userBenchmark || qualification)?controls.get(71):0;
        if(encode && RawEncoder.outputCodec(RawEncoder.outputWidth(directHeight,rawSize.getWidth()),RawEncoder.outputHeight(directHeight,rawSize.getHeight()),requestedRate,controls.get(66)==0 && benchSeconds==0?0:encodedRate)==null){
            warning="Main10 encoder unavailable at selected rate or bitrate";userBenchmark=false;benchSeconds=benchMode=0;return;
        }
        encoderMode=output;
        halfRaw=continuous && !encode && (benchSeconds>0 && !userBenchmark && !qualification?new java.io.File(getFilesDir(),"half-check").delete():controls.get(45)==1);
        quarterRaw=continuous && packed && benchSeconds==0 && controls.get(45)==2;
        if(controls.get(45)==2 && !packed && continuous && !encode){warning="Quarter resolution requires packed RAW10";return;}
        int scale=quarterRaw?4:halfRaw?2:1;
        if(quarterRaw && (rawSize.getWidth()%16!=0 || rawSize.getHeight()%8!=0)){warning="Quarter resolution unavailable for this sensor";return;}
        int crop=continuous && !encode?controls.get(61):0;
        if(crop!=0 && (!packed || crop==3 && rawSize.getWidth()!=3840)){
            warning="Crop requires RAW10 · UHD requires 3840 sensor width";return;
        }
        int desiredHeight=crop==1 || crop==3?rawSize.getWidth()*9/16:crop==2?rawSize.getWidth()*100/239:rawSize.getHeight();
        final int cropHeight=crop==0?desiredHeight:Math.min(desiredHeight,rawSize.getHeight())/8*8;
        if((rawSize.getHeight()-cropHeight)%4!=0){warning="Unsupported Bayer crop phase";return;}
        long sourceBytes=rawSize.getWidth()*(long)cropHeight*(packed?5:8)/4;
        long frameBytes=sourceBytes/(scale*scale)+24;
        if(getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE){
            warning="Cool down before recording";
            userBenchmark=false;benchSeconds=benchMode=0;return;
        }
        trace.reset(requestedRate,convert25);
        peakQueue=0;
        bayerGraph="";
        burstLength=continuous?0:controls.mode()==Profile.PHOTO?1:(int)Math.min(controls.get(31),268435456L/(rawSize.getWidth()*2L*rawSize.getHeight()+24));
        long needed=(rawSize.getWidth()*2L*rawSize.getHeight()+24)*burstLength;
        if(continuous)needed=Math.max(frameBytes*3,encode?videoBytesPerSecond()*2:frameBytes*requestedRate*2);
        long remoteSpace=remoteRaw?remoteLink.usableBytes():-1;
        if(remoteSpace>=0 && remoteSpace<needed){
            warning="Laptop storage below recording reserve";publish(1);return;
        }
        if(!remoteRaw && Environment.getExternalStorageDirectory().getUsableSpace()<needed+reserve()){
            warning="Insufficient RAW space";userBenchmark=false;benchSeconds=benchMode=0;publish(1);return;
        }
        if(continuous && !readyToRecord(remoteRaw?0:encode?videoBytesPerSecond():frameBytes*requestedRate))return;
        if(continuous && !encode && rawBudget()<sourceBytes*5+frameBytes*2){
            warning="Insufficient memory for RAW buffers";
            publish(1);
            return;
        }
        if(!lockForTake(true))return;
        closeIdle();
        videoCounters=false;
        preview.resetMonitor();
        beginStats();
        logJoin=null;
        publish(8);
        rawCount=rawSeconds=remainingSeconds=rawDropped=lostSinceFrame=0;
        warning="";
        firstTimestamp=lastTimestamp=maxGap=nextRemoteSample=0;
        if(continuous && benchSeconds==0 && !remoteRaw){
            String previous=controls.prefs.getString(benchKey(),null);
            if(previous!=null)warning="Last pilot · "+previous;
        }
        int token=generation;
        try{
            if((!continuous && burstLength==0) || !remoteRaw && Environment.getExternalStorageDirectory().getUsableSpace()<needed+reserve())
                throw new IllegalStateException("Insufficient RAW space");
            String stem="TurtleCam_"+System.currentTimeMillis();
            currentStem=benchSeconds==0 && !remoteRaw?stem:null;
            ContentValues file=new ContentValues();
            if(remoteRaw){
                org.json.JSONObject meta=new org.json.JSONObject();
                meta.put("width",rawSize.getWidth()/scale);meta.put("height",cropHeight/scale);meta.put("cropTop",(rawSize.getHeight()-cropHeight)/2);meta.put("fps",requestedRate);
                meta.put("cfa",characteristics.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT));
                meta.put("black",String.valueOf(characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)));
                meta.put("white",characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL));
                meta.put("rotation",(rotation+extraRotation())%360);
                meta.put("colorTransform1",String.valueOf(characteristics.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)));
                meta.put("illuminant1",characteristics.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1));
                meta.put("illuminant2",characteristics.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2));
                remoteSink=remoteLink.open("RAW",stem,meta.toString());
                report=new ShotReport(getContentResolver());
                report.cropTop=(rawSize.getHeight()-cropHeight)/2;
                report.sensorHeight=rawSize.getHeight();
                report.convert25=convert25;report.nominalFps=!encode && !remoteRaw && controls.get(34)>0?0:requestedRate;
                try{report.openRemote(remoteLink.open("META",stem,"{}"),characteristics,(rotation+extraRotation())%360);}catch(Exception e){discardReport(e);}
                if(controls.get(42)==1)motion.startRemote(this,remoteLink.open("MOTION",stem,"{}"));
            }else if(benchSeconds>0){
                long estimate=encode?encodedRate*160000L*benchSeconds:frameBytes*benchFps*(long)benchSeconds+268435456L;
                if(Environment.getExternalStorageDirectory().getUsableSpace()<reserve()+estimate)throw new java.io.IOException("Benchmark space");
                rawFd=ParcelFileDescriptor.open(new java.io.File(getCacheDir(),encode?"encode-check.mp4":"raw-check.traw"),ParcelFileDescriptor.MODE_CREATE|ParcelFileDescriptor.MODE_TRUNCATE|ParcelFileDescriptor.MODE_READ_WRITE);
            }else{

            file.put(MediaStore.Downloads.DISPLAY_NAME,stem+(bakeLook?suffix:
                encode?Profile.suffix(transfer,controls.get(46)):".traw"));
            file.put(MediaStore.Downloads.MIME_TYPE,encode?"video/mp4":"application/octet-stream");
            file.put(MediaStore.Downloads.RELATIVE_PATH,"Download/TurtleCam");
            file.put(MediaStore.Downloads.IS_PENDING,1);
            rawUri=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,file);
            if(!encode && controls.get(42)==1)motion.start(this,stem);
            rawFd=getContentResolver().openFileDescriptor(rawUri,encode?"rw":"w");
            if(!encode){
                report=new ShotReport(getContentResolver());
                report.cropTop=(rawSize.getHeight()-cropHeight)/2;
                report.sensorHeight=rawSize.getHeight();
                report.convert25=convert25;
                report.nominalFps=controls.get(34)>0?0:requestedRate;
                try{report.open(stem,characteristics,(rotation+extraRotation())%360);}
                catch(Exception e){discardReport(e);}
            }
            }
            if(encode){
                encoder=new RawEncoder();
                encoder.lensMatrix=lensMatrix();
                encoder.processing(controls,cropMotion,preview);
                encoder.trace=trace;
                encoder.recover=controls.get(59);encoder.sharpness=controls.get(60);encoder.denoise=controls.get(76);
                encoder.allowShared=controls.get(102)!=1 && (benchSeconds==0 || userBenchmark);
                encoder.directHeight=directHeight;
                encoder.keyFrames=controls.get(70);
                encoder.gamut=(output==3 || output==4)?0:controls.get(46);encoder.stops=controls.get(58);
                encoder.start(rawFd.getFileDescriptor(),characteristics,rawSize.getWidth(),rawSize.getHeight(),
                    benchSeconds>0?benchFps:controls.get(11),encodedRate,transfer,(rotation+extraRotation())%360,rec709,controls.get(47),benchSeconds>0 && !userBenchmark?1:controls.get(53),controls.get(54),baked);
                if(benchSeconds==0){
                    String original=file.getAsString(MediaStore.Downloads.DISPLAY_NAME);
                    logJoin=new JoinService.Take(original.replace(".mp4","_full.mp4"),true);
                    logJoin.add(rawUri,0);
                    encoder.segments=(part,us)->{
                        publishRaw();
                        ContentValues next=new ContentValues();
                        next.put(MediaStore.Downloads.DISPLAY_NAME,original.replace(".mp4",String.format(Locale.ROOT,"_%03d.mp4",part)));
                        next.put(MediaStore.Downloads.MIME_TYPE,"video/mp4");
                        next.put(MediaStore.Downloads.RELATIVE_PATH,"Download/TurtleCam");
                        next.put(MediaStore.Downloads.IS_PENDING,1);
                        rawUri=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,next);
                        if(rawUri==null)throw new IOException("Cannot create next HEVC part");
                        rawFd=getContentResolver().openFileDescriptor(rawUri,"rw");
                        logJoin.add(rawUri,us);
                        return rawFd.getFileDescriptor();
                    };
                }
                encoder.monitor(preview);
                if(directHeight==0 && benchSeconds>0 && !userBenchmark && (!qualification || benchMode==3 && benchSeconds==10)){if(benchMode==3)Lut.checkInterpolation();encoder.checkNeutralRamp();}
                else if(bakeLook){encoder.bake(selectedLut,controls.get(55)*.01f);preview.baked=true;}
            }
            if(continuous && controls.get(14)==1){
                if(!Objects.equals(characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE),1))
                    throw new java.io.IOException("No common camera/audio clock");
                if(encode)encoder.microphone(controls.get(15),controls.get(48));
                else if(remoteRaw){
                    audio=new SyncAudio();audio.startRemote(remoteLink,stem,controls.get(48));
                }else{
                    audio=new SyncAudio();
                    java.io.FileOutputStream stream;
                    if(benchSeconds>0)stream=new java.io.FileOutputStream(new java.io.File(getCacheDir(),"raw-check.wav"));
                    else{
                        ContentValues wav=new ContentValues();
                        wav.put(MediaStore.Downloads.DISPLAY_NAME,stem+".wav");
                        wav.put(MediaStore.Downloads.MIME_TYPE,"audio/wav");
                        wav.put(MediaStore.Downloads.RELATIVE_PATH,"Download/TurtleCam");
                        wav.put(MediaStore.Downloads.IS_PENDING,1);
                        wavUri=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,wav);
                        stream=new ParcelFileDescriptor.AutoCloseOutputStream(getContentResolver().openFileDescriptor(wavUri,"rw"));
                    }
                    audio.start(0,stream,controls.get(48));
                }
            }
            if(encode)encoder.launch();
            if(continuous && controls.get(52)==1)armBackground();
            rawStart=rawProgress=SystemClock.elapsedRealtime();
            session.close();session=null;
            if(continuous && !encode){
                writer=new RawWriter(rawFd,remoteSink,sourceBytes,frameBytes,rawBudget());
                if(rawUri!=null && !remoteRaw)writer.journal(controls.prefs,rawUri);
            }
            if(writer!=null){
                writer.cropHeight=cropHeight;
                safetyMargin=frameBytes*(writer.capacity+3L+requestedRate/2);
            }
            ImageReader source=ImageReader.newInstance(rawSize.getWidth(),rawSize.getHeight(),packed?ImageFormat.RAW10:ImageFormat.RAW_SENSOR,encode?6:writer==null?4:writer.capacity+3);
            reader=source;
            final Runnable pump=()->{
                try{
                    int budget=saving?8:2;
                    while(reader==source && session!=null && budget-->0){
                    Image image=pendingRawImage!=null?pendingRawImage:source.acquireNextImage();
                    pendingRawImage=null;
                    if(image==null)return;
                    long ts=image.getTimestamp();
                    trace.image(ts);
                    if(stopBoundary>0 && ts>stopBoundary){image.close();return;}
                    if(continuous && !encode && !remoteRaw && controls.get(34)>0 && benchSeconds==0){
                        if(nextRemoteSample!=0 && ts<nextRemoteSample){image.close();continue;}
                        nextRemoteSample=ts+controls.get(34)*1000000000L;
                    }
                    if(remoteRaw && controls.get(51)>0){
                        long interval=1000000000L/requestedRate;
                        long tolerance=500000000L/Math.max(1,controls.get(11));
                        if(nextRemoteSample!=0 && ts+tolerance<nextRemoteSample){image.close();continue;}
                        if(nextRemoteSample==0)nextRemoteSample=ts+interval;
                        else{do{nextRemoteSample+=interval;}while(nextRemoteSample<=ts);}
                    }
                    if(rawCount>0 && ts<=lastTimestamp){image.close();warning="RAW timestamp error";saveRaw();return;}
                    long mediaTs=ts;
                    if(convert25 && rawCount>0){
                        mediaTs=Profile.slot25(firstTimestamp,ts);
                        if(mediaTs<=Profile.slot25(firstTimestamp,lastTimestamp)){trace.converted++;image.close();continue;}
                    }
                    Image.Plane plane=image.getPlanes()[0];
                    boolean sample=rawCount%Math.max(1,takeFps/4)==0;
                    if(!encode && sample)sampleBayer(image,packed);
                    if(encode){
                        rawMetadata.headMap(ts,false).clear();
                        TotalCaptureResult matched=rawMetadata.remove(ts);
                        if(matched==null){
                            if(!rawMetadata.isEmpty() && rawMetadata.lastKey()>ts){trace.missing++;
                                image.close();
                                rawDropped++;
                                lostSinceFrame++;
                                
                                continue;
                            }
                            pendingRawImage=image;
                            return;
                        }
                        try{
                            if(sample)sampleBayer(image,false);
                            if(!encoder.submit(image,matched,mediaTs)){trace.rejected++;
                                image.close();rawDropped++;lostSinceFrame++;
                                warning="Recording · "+rawDropped+" missed frames";
                                if(controls.get(37)==0){warning="Stopped · GPU queue full";saveRaw();return;}
                                continue;
                            }
                        }catch(Exception e){image.close();throw e;}
                    }else if(writer!=null){
                        if(!writer.enqueue(image,packed,halfRaw,quarterRaw,compressedRaw)){
                            image.close();
                            if(!writer.failed() && controls.get(37)==1){
                                rawDropped++;
                                lostSinceFrame++;
                                warning="Recording · destination queue full · "+rawDropped+" missed frames";
                                continue;
                            }
                            warning=writer.failed()?"RAW stopped · destination write failed":"RAW stopped · destination queue full";
                            saveRaw();return;
                        }
                    }else if(plane.getPixelStride()!=(packed?0:2) || !appendRaw(rawFd.getFd(),plane.getBuffer().slice(),image.getWidth(),image.getHeight(),plane.getRowStride(),ts,packed,false,false)){
                        image.close();
                        throw new java.io.IOException("RAW write failed");
                    }
                    if(rawCount==0){
                        if(!continuous)still=image;else if(!encode && writer==null)image.close();
                        firstTimestamp=ts;
                    }else{
                        if(!encode && writer==null)image.close();
                        long gap=convert25?mediaTs-Profile.slot25(firstTimestamp,lastTimestamp):ts-lastTimestamp;
                        maxGap=Math.max(maxGap,gap);
                        int missed=!encode && !remoteRaw && controls.get(34)>0?0:(int)Math.max(0,Math.round(gap*requestedRate/1e9)-1);
                        missed=Math.max(0,missed-lostSinceFrame);
                        if(missed>0){rawDropped+=missed; }
                    }
                    lostSinceFrame=0;
                    lastTimestamp=ts;
                    rawCount++;
                    if(writer!=null)peakQueue=Math.max(peakQueue,writer.queuePeak());
                    if(audio!=null){
                        try{audio.pump(firstTimestamp,ts,false);}
                        catch(Exception e){
                            Log.e("TurtleCam","Microphone interrupted",e);
                            warning="RAW stopped · check audio";saveRaw();return;
                        }
                    }
                    if(encoder!=null && encoder.audioFailed()){
                        warning="Recording stopped · audio interrupted";saveRaw();return;
                    }
                    rawSeconds=(int)((ts-firstTimestamp)/1000000000L);
                    if(report!=null)try{report.frame(rawCount,ts);}catch(Exception e){discardReport(e);}
                    rawProgress=SystemClock.elapsedRealtime();
                    if(rawCount==1)rawStart=rawProgress;
                    if(!saving && !awaitingTail && benchSeconds>0 && ts-firstTimestamp>=benchSeconds*1000000000L-1000000000L/requestedRate-1000000L){saveRaw();return;}
                    if(!saving && continuous && (rawCount==1 || rawCount%Math.max(1,requestedRate/2)==0 || maxGap>1500000000L/requestedRate && controls.get(37)!=1)){
                        long bytes=frameBytes;
                        if(rawFd!=null && rawProgress-rawStart>500)
                            measuredRate=(int)(Math.max(0,rawFd.getStatSize())*8/(rawProgress-rawStart)/1000);
                        long available=Environment.getExternalStorageDirectory().getUsableSpace()-reserve();
                        int rate=requestedRate;
                        long cost=encode?videoBytesPerSecond():bytes*rate;
                        remainingSeconds=remoteRaw?0:(int)(Math.max(0,available-safetyMargin)/Math.max(1,cost));
                        if(!remoteRaw && available<bytes*(writer==null?2:writer.capacity+3)){
                            stopCause=RecordingWatch.STORAGE;warning="RAW stopped · storage reserve";saveRaw();
                        }else if(benchSeconds==0 && rawDropped>0 && controls.get(37)==0){
                            warning="RAW stopped · frame gap";saveRaw();
                        }else if(controls.get(37)==2 && !encode && !remoteRaw && benchSeconds==0 && Profile.sustained(rawCount,rawDropped,rate)){
                            // Tail metadata may defer publication. Change only after it succeeds.
                            saveRaw();
                            return;
                        }else if(maxGap>1500000000L/rate)warning="Recording · "+rawDropped+" missed frames";
                    }else if(!continuous && rawCount>=burstLength)saveRaw();
                    }
                    if(reader==source && session!=null && pendingRawImage==null && rawPump!=null && !saving){queue.removeCallbacks(rawPump);queue.post(rawPump);}
                }catch(Exception e){fail(e);}
            };
            rawPump=pump;
            source.setOnImageAvailableListener(r->pump.run(),queue);
            CaptureRequest.Builder request=device.createCaptureRequest(continuous?CameraDevice.TEMPLATE_RECORD:CameraDevice.TEMPLATE_STILL_CAPTURE);
            request.addTarget(source.getSurface());
            List<OutputConfiguration> outputs=new ArrayList<>();
            outputs.add(cameraOutput(source.getSurface()));
            if(continuous){
                Surface target=offscreen!=null?offscreen.getSurface():surface;
                request.addTarget(target);
                outputs.add(cameraOutput(target));
            }
            device.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                outputs,queue::post,new CameraCaptureSession.StateCallback(){
                public void onConfigured(CameraCaptureSession s){
                    if(reader!=source || token!=generation){s.close();return;}
                    session=s;
                    try{
                        applyExposure(request);
                        Log.i("TurtleCam","Take request focus="+request.get(CaptureRequest.LENS_FOCUS_DISTANCE)
                            +" awbLock="+request.get(CaptureRequest.CONTROL_AWB_LOCK)+" noise="+controls.get(76)
                            +" gamut="+controls.get(46)+" curve="+controls.get(73));
                        if(controls.choices.containsKey(22))request.set(CaptureRequest.CONTROL_ZOOM_RATIO,1f);
                        int[] ois=characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_OIS_DATA_MODES);
                        if(ois!=null && Arrays.stream(ois).anyMatch(mode->mode==1))
                            request.set(CaptureRequest.STATISTICS_OIS_DATA_MODE,1);
                        int[] maps=characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES);
                        if(maps!=null && Arrays.stream(maps).anyMatch(mode->mode==1))
                            request.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,1);
                        Log.i("TurtleCam","RAW10="+packed+" cameraFps="+(benchSeconds>0?benchFps:controls.get(11))+" destinationFps="+requestedRate);
                        if(benchSeconds>0 && !userBenchmark)request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,new Range<>(benchFps,benchFps));
                        if(continuous && benchSeconds==0)armSignal();
                        // A low laptop rate samples the sensor timeline; the camera runs at the selected camera rate.
                        sensorRequest=request;
                        sensorCallback=new CameraCaptureSession.CaptureCallback(){
                            @Override public void onCaptureCompleted(CameraCaptureSession cs,CaptureRequest req,TotalCaptureResult result){
                                if(reader!=source || session!=cs)return;
                                TotalCaptureResult frameResult=physicalLens==null?result:result.getPhysicalCameraTotalResults().getOrDefault(physicalLens,result);
                                meteredDistance=frameResult.get(CaptureResult.LENS_FOCUS_DISTANCE);
                                focusResult(frameResult);
                                trace.result(frameResult);
                                measureFrame(frameResult);
                                if(report!=null)report.result(frameResult);
                                if(reader==source && encode){
                                    Long ts=frameResult.get(CaptureResult.SENSOR_TIMESTAMP);
                                    if(ts!=null){rawMetadata.put(ts,frameResult);while(rawMetadata.size()>32)rawMetadata.pollFirstEntry();}
                                    if(pendingRawImage!=null)pump.run();
                                    if(awaitingTail && pendingRawImage==null && reader==source){
                                        awaitingTail=false;
                                        try{saveRaw();}catch(Exception e){fail(e);}
                                    }
                                }else if(reader==source){
                                    if(metadata==null)metadata=result;
                                    if(awaitingTail && report!=null && !report.awaiting(stopBoundary)){
                                        awaitingTail=false;
                                        try{saveRaw();}catch(Exception e){fail(e);}
                                    }
                                }
                            }
                        };
                        s.setRepeatingRequest(request.build(),sensorCallback,queue);
                    }catch(Exception e){fail(e);}
                }
                public void onConfigureFailed(CameraCaptureSession s){
                    s.close();
                    if(reader==source)fail(new IllegalStateException("RAW session failed"));
                }
            }));
            queue.postDelayed(new Runnable(){
                public void run(){
                    if(reader!=source)return;
                    if(SystemClock.elapsedRealtime()-rawProgress>(rawCount==0?10000:3000)){
                        stopCause=RecordingWatch.FREEZE;
                        if(rawCount==0){fail(new IllegalStateException("RAW timeout"));return;}
                        warning="RAW stalled · stopped";
                        try{saveRaw();}catch(Exception e){fail(e);}
                    }else queue.postDelayed(this,1000);
                }
            },1000);
        }catch(Exception e){fail(e);}
    }
    private Runnable rawPump;
    private boolean saving,awaitingTail;
    private long stopBoundary;
    private void refreshRateModes(){
        boolean direct=controls.mode()==Profile.LOG && rawSize!=null;
        String mime=direct || controls.get(12)==1?"video/hevc":"video/avc";
        int h=direct?(RawEncoder.outputHeight(controls.get(71),rawSize.getHeight())):controls.get(10);
        int w=direct?(RawEncoder.outputWidth(controls.get(71),rawSize.getWidth())):recordWidth();
        int fps=controls.get(11);
        String selected=direct?RawEncoder.outputCodec(w,h,fps,0):null;
        List<Integer> modes=new ArrayList<>();
        for(android.media.MediaCodecInfo info:new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!info.isEncoder() || (direct && !info.getName().equals(selected)) || !Arrays.asList(info.getSupportedTypes()).contains(mime))continue;
            android.media.MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType(mime);
            if(!caps.getVideoCapabilities().areSizeAndRateSupported(w,h,fps))continue;
            for(int mode:new int[]{1,2,0})if(caps.getEncoderCapabilities().isBitrateModeSupported(mode) &&
                (mode!=0 || !caps.getEncoderCapabilities().getQualityRange().getLower().equals(caps.getEncoderCapabilities().getQualityRange().getUpper())))modes.add(mode);
        }
        controls.choices.remove(66);
        controls.values.put(66,1);
        controls.add(66,modes);
    }
    private void saveRaw() throws Exception{
        if(saving || session==null || awaitingTail || reader==null)return;
        if((status&255)==8)publish(4);
        saving=true;
        try{
            if(stopBoundary==0){
                session.stopRepeating();
                // Include an image already waiting on its own result, never a later request.
                stopBoundary=pendingRawImage==null?lastTimestamp:pendingRawImage.getTimestamp();
                if((pendingRawImage!=null && !rawMetadata.containsKey(stopBoundary)) ||
                   (encoder==null && report!=null && report.awaiting(stopBoundary))){
                    awaitingTail=true;
                    ImageReader ending=reader;
                    Runnable finishTail=()->{
                        if(reader!=ending || !awaitingTail)return;
                        awaitingTail=false;
                        try{saveRaw();}catch(Exception e){fail(e);}
                    };
                    queue.postDelayed(finishTail,350);
                    return;
                }
            }
            if(encoder!=null && rawPump!=null){
                rawPump.run();
                if(session==null)return;
                if(pendingRawImage!=null)warning="Final image lacks capture metadata";
            }
        }finally{saving=false;}
        session.close();session=null;
        if(encoder!=null){
            RawEncoder finishing=encoder;encoder=null;
            peakQueue=finishing.queuePeak();
            try{if(!finishing.finish(rawCount)){manualStop=false;warning="Saved · encoded frame mismatch";}if(finishing.audioFailed()){manualStop=false;warning="Check audio";}}catch(Exception e){warning="Video incomplete · file retained";throw e;}finally{closeEncoder(finishing);}
        }
        savingProgress();
        flushWriter();
        savingProgress();
        closeAudio();
        savingProgress();
        if(rawFd!=null)rawFd.getFileDescriptor().sync();
        Uri checkUri=checkNextLog && encoderMode==2 && isDebuggableBuild()?rawUri:null;
        Uri thumbnail=benchSeconds==0 && rawCount>0 && encoderMode>=2?rawUri:null;
        publishRaw();
        if(benchSeconds==0 && rawCount>0)updateClipThumbnail(thumbnail);
        if(logJoin!=null){logJoin.finish(this,reserve(),rawCount);logJoin=null;}
        if(checkUri!=null){
            checkNextLog=false;
            int expected=rawCount;
            new Thread(()->RawCheck.decode(null,expected,getApplicationContext(),checkUri),"LogCheck").start();
        }
        trace.finish();
        Log.i("TurtleCam","RAW "+rawSize+" half="+halfRaw+" quarter="+quarterRaw+" frames="+rawCount+" elapsedNs="+(lastTimestamp-firstTimestamp)+" maxGapNs="+maxGap+" wallMs="+(SystemClock.elapsedRealtime()-rawStart));
        if(qualification){
            Log.i("TurtleCam","Qualification drops="+rawDropped+" peak="+peakQueue+" warning="+warning);
        }
        if(encoderMode<2 && continuous && !remoteRaw && benchSeconds==0 && controls.get(37)==2 &&
                Profile.sustained(rawCount,rawDropped,takeFps)){
            int next=Profile.lowerRaw(encoderMode==1,halfRaw,quarterRaw);
            if(next>0 && controls.choices.getOrDefault(45,Collections.emptyList()).contains(next)){
                controls.values.put(45,next);
                controls.prefs.edit().putInt("c45",next).apply();
                updateMenu();
                warning=next==1?"Saved · next take half RAW":"Saved · next take quarter RAW";
            }else if(device!=null)lowerSensorRate("RAW");
        }
        if(encoderMode>=2 && (benchSeconds==0 || userBenchmark) && device!=null){
            if(rawCount+rawDropped>=takeFps*9){
                boolean slow=Profile.excessiveDrops(rawCount,rawDropped);
                controls.prefs.edit().putBoolean("slowRate."+routeKey(),slow).apply();
            }
            if(Profile.sustained(rawCount,rawDropped,takeFps) && controls.get(37)==2 && benchSeconds==0){
                int current=controls.get(71);
                long currentPixels=(long)RawEncoder.outputWidth(current,rawSize.getWidth())*RawEncoder.outputHeight(current,rawSize.getHeight());
                int next=0;
                for(int candidate:new int[]{1080,720}){
                    int width=RawEncoder.outputWidth(candidate,rawSize.getWidth());
                    if((long)width*candidate<currentPixels && controls.choices.get(71).contains(candidate)
                        && RawEncoder.outputCodec(width,candidate,takeFps,controls.get(66)==0?0:controls.get(13))!=null){
                        next=candidate;
                        break;
                    }
                }
                if(next!=0 && controls.choices.get(71).contains(next) &&
                    RawEncoder.outputCodec(RawEncoder.outputWidth(next,rawSize.getWidth()),next,takeFps,
                        controls.get(66)==0?0:controls.get(13))!=null){
                    controls.values.put(71,next);
                    controls.prefs.edit().putInt("c71",next).apply();
                    refreshCadence();controls.defaultNoise();
                    refreshRateModes();updateMenu();
                    warning="Saved · "+rawDropped+" missed · next take "+next+"p";
                }else{
                    int fps=Profile.lowerNativeRate(controls.choices.get(11),takeFps,controls.convert25);
                    int width=RawEncoder.outputWidth(current,rawSize.getWidth());
                    int height=RawEncoder.outputHeight(current,rawSize.getHeight());
                    if(fps>0 && RawEncoder.outputCodec(width,height,fps,controls.get(66)==0?0:controls.get(13))!=null)
                        lowerSensorRate("Log");
                    else warning="Saved · no smaller supported Log output";
                }
            }
        }
        if(userBenchmark){
            long duration=Math.max(1,SystemClock.elapsedRealtime()-rawStart);
            warning=rawCount+" frames / "+duration+" ms · "+rawDropped+" dropped · peak "+peakQueue;
            controls.prefs.edit().putString(benchKey(),warning).putString("pilot."+routeKey(),warning).apply();
            if(rawDropped==0 && rawCount>=takeFps*9L)saveRecommended();
            userBenchmark=false;
        }else if(benchMode>=2){
            int count=rawCount;
            new Thread(()->{
                RawCheck.decode(new java.io.File(getCacheDir(),"encode-check.mp4"),count);
                if(qualification)awaitQualification();
            }).start();
        }
        if(qualification && benchMode<2)new Thread(()->{
            RawCheck.verify(new java.io.File(getCacheDir(),"raw-check.traw"));
            awaitQualification();
        }).start();
        rawResult=remoteRaw?8:encoderMode>=2?encoderMode+1:1;
        userBenchmark=false;benchSeconds=benchMode=0;
        try{
            if(!continuous && metadata!=null && Objects.equals(metadata.get(CaptureResult.SENSOR_TIMESTAMP),firstTimestamp)){
                exportDng();
                rawResult=2;
            }
        }catch(Exception e){
            Log.w("TurtleCam","DNG unavailable",e);
            if(pending!=null){getContentResolver().delete(pending,null,null);pending=null;}
        }
        if(warning.startsWith("Recording · "))warning="Saved · "+rawDropped+" missed frames";
        releaseRaw();
        if(foreground && hasSurface && surface!=null)configure(false,true);
        else{closeCamera();publish(5);}
    }
    private void publishRaw() throws Exception{
        if(currentStem!=null && rawCount>0)controls.prefs.edit().putInt("miss."+currentStem,rawDropped).apply();
        if(rawFd!=null){
            if(encoderMode<2 && rawCount>0 && !compressedRaw){
                long committed=((long)rawSize.getWidth()*rawSize.getHeight()*(encoderMode==1?5:8)/(quarterRaw?64:halfRaw?16:4)+24)*rawCount;
                if(rawFd.getStatSize()>committed)android.system.Os.ftruncate(rawFd.getFileDescriptor(),committed);
            }
            rawFd.close();rawFd=null;
        }
        if(rawUri==null)return;
        if(rawCount==0 && isEmpty(rawUri))getContentResolver().delete(rawUri,null,null);
        else{
            ContentValues row=new ContentValues();
            row.put(MediaStore.Downloads.IS_PENDING,0);
            if(getContentResolver().update(rawUri,row,null,null)!=1)throw new java.io.IOException("RAW publication failed");
        }
        controls.prefs.edit().remove("rawProgress."+rawUri.getLastPathSegment()).apply();
        rawUri=null;
    }
    private void exportDng() throws Exception{
        ContentValues row=new ContentValues();
        row.put(MediaStore.Images.Media.DISPLAY_NAME,"TurtleCam_"+System.currentTimeMillis()+".dng");
        row.put(MediaStore.Images.Media.MIME_TYPE,"image/x-adobe-dng");
        row.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/TurtleCam");
        row.put(MediaStore.Images.Media.IS_PENDING,1);
        pending=getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,row);
        try(DngCreator dng=new DngCreator(characteristics,metadata);OutputStream out=getContentResolver().openOutputStream(pending)){
            int angle=(rotation+extraRotation())%360;
            dng.setOrientation(new int[]{1,6,3,8}[angle/90]);
            dng.writeImage(out,still);
        }
        row.clear();
        row.put(MediaStore.Images.Media.IS_PENDING,0);
        if(getContentResolver().update(pending,row,null,null)!=1)throw new IllegalStateException("DNG publication failed");
        pending=null;
    }
    private void closeEncoder(RawEncoder target){
        if(!target.busy()){target.close();return;}
        final ImageReader images=reader;reader=null;
        final ParcelFileDescriptor file=rawFd;rawFd=null;
        final Uri partial=rawUri;rawUri=null;
        logJoin=null;
        new Thread(()->{
            while(target.busy())SystemClock.sleep(200);
            target.close();
            if(images!=null)images.close();
            try{
                if(file!=null)file.close();
                if(partial!=null)retainPending(partial);
            }catch(Exception e){Log.e("TurtleCam","Partial Log left pending",e);}
        },"Recover HEVC").start();
    }
    private void releaseRaw(){
        sensorRequest=null;
        sensorCallback=null;
        focusRamp=null;
        rawPump=null;
        stopBoundary=0;awaitingTail=false;
        queue.removeCallbacks(previewStats);
        if(preview!=null)preview.resetMonitor();
        flushWriter();
        if(remoteSink!=null){remoteSink.close();remoteSink=null;}
        closeAudio();
        if(encoder!=null){
            try{
                if(!encoder.finish(rawCount))warning="Saved · encoded frame mismatch";
                rawResult=encoderMode+1;
            }catch(Exception e){
                Log.e("TurtleCam","Unable to finalize interrupted video",e);
                warning="Video incomplete · file retained";
            }finally{closeEncoder(encoder);encoder=null;}
        }
        userBenchmark=false;benchSeconds=benchMode=0;
        motion.stop();
        if(report!=null){report.finish(rawCount>0);report=null;}
        try{publishRaw();}catch(Exception e){Log.e("TurtleCam","Partial RAW publication failed",e);}
        if(still!=null){still.close();still=null;}
        if(reader!=null){reader.close();reader=null;}
        metadata=null;
        if(pendingRawImage!=null){pendingRawImage.close();pendingRawImage=null;}
        rawMetadata.clear();
        disarmBackground();
    }
    private void closeCamera(){
        closeIdle();
        idleUnsupported=false;
        recordDeadline=0;
        queue.removeCallbacks(countdownStart);
        intervalTarget=null;
        queue.removeCallbacks(sample);
        queue.removeCallbacks(telemetry);
        queue.removeCallbacks(zoomFrame);
        if(cropMotion!=null)cropMotion.enable(false);
        generation++;
        clearHold();
        active=null;
        meteredDistance=heldDistance=null;
        focusTriggerTag=null;focusRegion=null;focusState=0;focusLock=false;
        iso=shutterUs=manualIso=manualUs=autoAxis=0;
        if(recording)finishTake(false);
        if(session!=null){session.close();session=null;}
        if(device!=null){device.close();device=null;}
        if(surface!=null){surface.release();surface=null;}
        releaseRaw();
        videoPilot=false;
        if(recorder!=null){recorder.release();recorder=null;}
        if(fd!=null){try{fd.close();}catch(Exception e){Log.w("TurtleCam","close",e);}fd=null;}
        queue.removeCallbacks(completePilot);
        queue.removeCallbacks(drainVideo);
        if(pending!=null){try{retainPending(pending);}catch(Exception e){Log.w("TurtleCam","pending",e);}pending=null;}
        publish(0);
    }
    private void recoverPending(){
        String pkg=getPackageName();
        int recovered=0;
        for(Uri collection:new Uri[]{MediaStore.Downloads.EXTERNAL_CONTENT_URI,MediaStore.Video.Media.EXTERNAL_CONTENT_URI,MediaStore.Images.Media.EXTERNAL_CONTENT_URI}){
            Bundle args=new Bundle();
            args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_ONLY);
            args.putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "owner_package_name=? AND is_pending=1 AND relative_path LIKE ? AND _display_name LIKE ?");
            args.putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,new String[]{pkg,"%/TurtleCam/%","TurtleCam_%"});
            try(android.database.Cursor cursor=getContentResolver().query(collection,new String[]{"_id"},args,null)){
                while(cursor!=null && cursor.moveToNext()){
                    Uri uri=android.content.ContentUris.withAppendedId(collection,cursor.getLong(0));
                    retainPending(uri);recovered++;
                }
            }catch(Exception e){Log.w("TurtleCam","Pending recovery unavailable",e);}
        }
        if(recovered>0)Log.w("TurtleCam","Recovered pending media entries="+recovered);
    }
    private boolean isEmpty(Uri uri){
        try(ParcelFileDescriptor file=getContentResolver().openFileDescriptor(uri,"r")){
            return file!=null && file.getStatSize()==0;
        }catch(Exception e){return false;}
    }
    private boolean readableMovie(Uri uri){
        android.media.MediaExtractor extractor=new android.media.MediaExtractor();
        try{
            extractor.setDataSource(this,uri,null);
            for(int track=0;track<extractor.getTrackCount();track++){
                android.media.MediaFormat format=extractor.getTrackFormat(track);
                if(!format.getString("mime").startsWith("video/"))continue;
                if(format.getLong("durationUs",0)<=0)return false;
                extractor.selectTrack(track);
                if((extractor.getSampleFlags()&android.media.MediaExtractor.SAMPLE_FLAG_SYNC)==0)return false;
                long last=-1;
                do{
                    if(extractor.getSampleSize()<=0 || extractor.getSampleTime()<=last)return false;
                    last=extractor.getSampleTime();
                }while(extractor.advance());
                if(last<0)return false;
                android.media.MediaMetadataRetriever decoder=new android.media.MediaMetadataRetriever();
                try{
                    decoder.setDataSource(this,uri);
                    for(long time:new long[]{0,last}){
                        android.graphics.Bitmap image=decoder.getScaledFrameAtTime(time,
                            android.media.MediaMetadataRetriever.OPTION_CLOSEST,160,90);
                        if(image==null)return false;
                        image.recycle();
                    }
                    return true;
                }finally{decoder.release();}
            }
        }catch(Exception e){Log.w("TurtleCam","Recovery scan",e);}
        finally{extractor.release();}
        return false;
    }
    private void retainPending(Uri uri){
        if(isEmpty(uri)){getContentResolver().delete(uri,null,null);return;}
        String checkpoint=controls.prefs.getString("rawProgress."+uri.getLastPathSegment(),null);
        if(checkpoint!=null){
            // The tail may contain additional whole frames. Never truncate to a stale checkpoint.
            controls.prefs.edit().putBoolean("damaged."+uri.getLastPathSegment(),true).apply();
            Log.w("TurtleCam","Interrupted RAW checkpoint frames, timestamp, bytes="+checkpoint);
        }
        boolean movie="video/mp4".equals(getContentResolver().getType(uri));
        if(movie)try(ParcelFileDescriptor descriptor=getContentResolver().openFileDescriptor(uri,"rw")){
            if(descriptor!=null)TakeMux.recover(descriptor.getFileDescriptor());
        }catch(Exception e){Log.w("TurtleCam","Interrupted movie retained for inspection",e);}
        if(movie)controls.prefs.edit().putBoolean("damaged."+uri.getLastPathSegment(),true).commit();
        ContentValues row=new ContentValues();
        row.put(MediaStore.MediaColumns.IS_PENDING,0);
        getContentResolver().update(uri,row,null,null);
        warning="Interrupted recording retained · verify file";
        if(movie){
            new Thread(()->{
                boolean readable=readableMovie(uri);
                controls.prefs.edit().putBoolean("damaged."+uri.getLastPathSegment(),!readable).apply();
                if(!readable && !takingVideo())warning="Interrupted video · index or decode check failed";
            },"Inspect interrupted video").start();
        }
    }
    private void fail(Exception e){
        manualStop=false;
        if(signalArmed && Environment.getExternalStorageDirectory().getUsableSpace()<reserve())stopCause=RecordingWatch.STORAGE;
        if(e.getMessage()!=null)warning=e.getMessage().replace(';',' ').replace('\n',' ');
        if(e.getMessage()!=null && e.getMessage().equals("No common camera/audio clock"))warning="Disable microphone for this camera";
        Log.e("TurtleCam","Capture failed",e);
        closeCamera();
        publish(6);
    }
}

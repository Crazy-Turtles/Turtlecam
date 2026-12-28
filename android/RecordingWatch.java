package dev.turtle.cam;

import android.app.*;
import android.content.*;
import android.hardware.camera2.*;
import android.os.*;
import android.util.Log;


/** Separate process. Binder death detects a recorder crash even when the frame queue hangs. */
public final class RecordingWatch extends Service {
    static final int NORMAL=0, STORAGE=1, HEAT=2, FAILURE=3, CRASH=4, FREEZE=5;
    static final int PROGRESS=10, SAVING=11, PREVIEW=20;
    static final String[] LABEL={"Recording stopped","Storage limit","Device too hot",
        "Recording interrupted","Camera process lost","Recording stalled"};
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Handler pulses=new Handler(Looper.getMainLooper());
    private NotificationManager notices;
    private IBinder input;
    private IBinder.DeathRecipient death;
    private Messenger endpoint,previewClient;
    private int[] patterns;
    private int start,timeout;
    private boolean frozen,silenced,vibrate,notifyUser;
    private long take;
    private String torch;
    private PowerManager.WakeLock alertLock;
    private final Runnable stalled=()->{
        if(input==null || frozen)return;
        frozen=true;
        alert(FREEZE,false);
    };

    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onCreate(){
        super.onCreate();
        notices=getSystemService(NotificationManager.class);
        notices.createNotificationChannel(new NotificationChannel("watch","Recording watchdog",NotificationManager.IMPORTANCE_LOW));
        notices.createNotificationChannel(new NotificationChannel("attention","Recording interruptions",NotificationManager.IMPORTANCE_HIGH));
    }
    private Notification notice(String text,boolean alarm){
        Notification.Builder b=new Notification.Builder(this,alarm?"attention":"watch")
            .setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("TurtleCam")
            .setContentText(text).setOngoing(!alarm).setOnlyAlertOnce(true);
        if(alarm){
            Intent ack=new Intent(this,RecordingWatch.class).setAction("SILENCE").putExtra("take",take);
            b.addAction(new Notification.Action.Builder(null,"Silence",PendingIntent.getService(this,(int)take,ack,
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        return b.build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        start=id;
        if(intent==null || "SILENCE".equals(intent.getAction())){
            if(intent!=null && (take==0 || intent.getLongExtra("take",0)==take)){
                silenced=true;cancelPulses();notices.cancel(28);
            }
            if(input==null)stopSelfResult(id);
            return START_NOT_STICKY;
        }
        startForeground(27,notice("Monitoring recording progress",false));
        closeReader();cancelPulses();notices.cancel(28);
        take=intent.getLongExtra("take",0);
        timeout=intent.getIntExtra("timeout",6000);
        patterns=intent.getIntArrayExtra("patterns");
        vibrate=intent.getBooleanExtra("vibrate",true);
        notifyUser=intent.getBooleanExtra("notify",true);
        frozen=silenced=false;
        Messenger sender=intent.getParcelableExtra("client",Messenger.class);
        previewClient=sender;
        IBinder source=sender.getBinder();
        input=source;
        death=()->main.post(()->event(source,CRASH));
        endpoint=new Messenger(new Handler(getMainLooper(),m->{event(source,m.what);return true;}));
        try{
            source.linkToDeath(death,0);
            Message ack=Message.obtain();ack.replyTo=endpoint;
            sender.send(ack);
            main.postDelayed(stalled,timeout);
            Log.i("TurtleCam","Watch armed pid="+android.os.Process.myPid()+" timeout="+timeout);
        }catch(RemoteException e){event(source,CRASH);}
        return START_NOT_STICKY;
    }
    private void event(IBinder source,int code){
        if(input!=source)return;
        main.removeCallbacks(stalled);
        if(code==PROGRESS || code==SAVING){
            if(frozen){
                frozen=silenced=false;cancelPulses();notices.cancel(28);
                Log.i("TurtleCam","Watch progress resumed");
            }
            main.postDelayed(stalled,code==SAVING?12000:timeout);
            return;
        }
        closeReader();
        silenced=false;
        alert(code%PREVIEW,code>=PREVIEW);
    }
    private void alert(int event,boolean viaPreview){
        cancelPulses();
        int pattern=patterns[event];
        Log.w("TurtleCam","Watch event="+LABEL[event]+" pattern="+pattern+" preview="+viaPreview);
        if(pattern!=0){
            try{
                alertLock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TurtleCam:Alert");
                alertLock.acquire(pattern==3?62000:2200);
            }catch(RuntimeException e){Log.w("TurtleCam","Alert wake lock unavailable",e);}
        }
        if(event!=NORMAL && pattern!=0 && !silenced){
            if(notifyUser)try{notices.notify(28,notice(LABEL[event]+" · Check the take",true));}
                catch(RuntimeException e){Log.w("TurtleCam","Notification unavailable",e);}
            if(vibrate)try{
                getSystemService(VibratorManager.class).getDefaultVibrator().vibrate(
                    VibrationEffect.createWaveform(new long[]{0,230,150,230},-1),
                    new VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_NOTIFICATION).build());
            }catch(RuntimeException e){Log.w("TurtleCam","Vibration unavailable",e);}
        }
        if(viaPreview && pattern==3){
            for(int i=1;i<15;i++)pulses.postDelayed(()->{
                try{Message m=Message.obtain();m.what=PREVIEW;previewClient.send(m);}
                catch(RemoteException e){Log.w("TurtleCam","Preview no longer available");}
            },i*4000);
        }
        if(!viaPreview && pattern!=0 && !silenced){
            int groups=pattern==3?15:1;
            for(int i=0;i<groups;i++)for(int j=0;j<(pattern==1?1:3);j++)
                pulses.postDelayed(this::pulse,250+i*4000+j*450);
        }
        if(input==null){
            startForeground(27,notice(LABEL[event],false));
            pulses.postDelayed(()->stopSelfResult(start),pattern==3?60000:1800);
        }
    }
    private void pulse(){
        try{
            CameraManager manager=getSystemService(CameraManager.class);
            for(String id:manager.getCameraIdList()){
                if(!Boolean.TRUE.equals(manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE)))continue;
                manager.setTorchMode(id,true);torch=id;
                pulses.postDelayed(this::off,150);
                Log.i("TurtleCam","Watch torch on");
                return;
            }
        }catch(Exception e){Log.w("TurtleCam","Watch torch unavailable: "+e);}
    }
    private void off(){
        if(torch==null)return;
        try{getSystemService(CameraManager.class).setTorchMode(torch,false);torch=null;}
        catch(Exception e){Log.w("TurtleCam","Watch torch release",e);}
    }
    private void cancelPulses(){
        pulses.removeCallbacksAndMessages(null);off();
        if(alertLock!=null && alertLock.isHeld())try{alertLock.release();}
            catch(RuntimeException e){Log.w("TurtleCam","Alert wake lock expired",e);}
        alertLock=null;
    }
    private void closeReader(){
        main.removeCallbacks(stalled);
        if(input!=null)try{input.unlinkToDeath(death,0);}catch(java.util.NoSuchElementException ignored){}
        endpoint=null;
        input=null;
    }
    @Override public void onDestroy(){
        closeReader();cancelPulses();stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}

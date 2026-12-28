package dev.turtle.cam;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.util.Log;

/** Keeps an explicitly armed take active while the display is locked. */
public final class CaptureService extends Service {
    private static volatile Capture owner;
    private PowerManager.WakeLock wakeLock;
    static void arm(Capture capture,boolean audio){
        owner=capture;
        Intent intent=new Intent(capture,CaptureService.class);
        intent.putExtra("audio",audio);
        capture.startForegroundService(intent);
    }
    static void disarm(Capture capture){
        if(owner==capture){
            owner=null;
            capture.startService(new Intent(capture,CaptureService.class).setAction("DISARM"));
        }
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        Capture capture=owner;
        if(intent!=null && "DISARM".equals(intent.getAction())){
            if(capture==null)stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if(intent!=null && "STOP".equals(intent.getAction())){
            if(capture!=null)capture.exchange((capture.exchange(0)&255)==3?2:9);
            else stopSelf();
            return START_NOT_STICKY;
        }
        try{
            NotificationManager manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel("capture","TurtleCam capture",NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,CaptureService.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent resume=PendingIntent.getActivity(this,2,new Intent(this,Capture.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification notification=new Notification.Builder(this,"capture").setContentTitle("TurtleCam recording")
                .setContentText("Capture remains active with the display off").setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true).setContentIntent(resume).addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build();
            int type=ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            if(intent!=null && intent.getBooleanExtra("audio",false))type|=ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            startForeground(21,notification,type);
            if(wakeLock==null){
                wakeLock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TurtleCam:Capture");
                wakeLock.acquire();
            }
            Log.i("TurtleCam","Foreground capture service active");
        }catch(Exception e){
            Log.e("TurtleCam","Foreground capture service failed",e);
            if(capture!=null)capture.backgroundFailure(e);
            stopSelf();
        }
        return START_NOT_STICKY;
    }
    @Override public void onDestroy(){
        if(wakeLock!=null && wakeLock.isHeld())wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}

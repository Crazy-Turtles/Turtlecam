package dev.turtle.cam;
import android.hardware.*;
import android.content.Context;
import android.content.ContentValues;
import android.content.ContentResolver;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;
import android.os.*;
import java.io.*;

final class MotionLog implements SensorEventListener {
    private SensorManager manager;
    private BufferedWriter out,gyroFile;
    private Uri gyroUri;
    private long gyroEpoch;
    private void startGyro(String stem)throws IOException{
        ContentValues meta=new ContentValues();
        meta.put(MediaStore.Downloads.DISPLAY_NAME,stem+".gcsv");
        meta.put(MediaStore.Downloads.MIME_TYPE,"application/octet-stream");
        meta.put(MediaStore.Downloads.RELATIVE_PATH,"Download/TurtleCam");
        meta.put(MediaStore.Downloads.IS_PENDING,1);
        gyroUri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,meta);
        gyroFile=new BufferedWriter(new OutputStreamWriter(resolver.openOutputStream(gyroUri),"UTF-8"));
        gyroEpoch=0;
        gyroFile.write("GYROFLOW IMU LOG\nversion,1.3\nid,TurtleCam\norientation,XYZ\ntscale,0.000001\ngscale,1\nt,gx,gy,gz\n");
    }
    private ContentResolver resolver;
    private Uri uri;
    void startRemote(Context c,RemoteLink.Sink sink){start(c,null,sink);}
    void start(Context c,String stem){start(c,stem,null);}
    private void start(Context c,String stem,RemoteLink.Sink sink){
        stop();
        manager=c.getSystemService(SensorManager.class);
        Sensor gyro=manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        Sensor accel=manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        Sensor gravity=manager.getDefaultSensor(Sensor.TYPE_GRAVITY);
        if(gyro==null && accel==null){if(sink!=null)sink.close();return;}
        try{
            if(sink!=null)out=new BufferedWriter(new OutputStreamWriter(sink.output(),"UTF-8"));
            else{
            resolver=c.getContentResolver();
            ContentValues row=new ContentValues();row.put(MediaStore.Downloads.DISPLAY_NAME,stem+"_motion.csv");
            row.put(MediaStore.Downloads.MIME_TYPE,"text/csv");row.put(MediaStore.Downloads.RELATIVE_PATH,"Download/TurtleCam");row.put(MediaStore.Downloads.IS_PENDING,1);
            uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,row);
            out=new BufferedWriter(new OutputStreamWriter(resolver.openOutputStream(uri),"UTF-8"));
            }
            out.write("elapsed_ns,sensor_type,x,y,z\n");
            if(gyro!=null && sink==null)try{startGyro(stem);}catch(Exception e){Log.w("TurtleCam","GCSV unavailable",e);}
            Handler handler=new Handler(Looper.myLooper());
            for(Sensor sensor:new Sensor[]{gyro,accel,gravity})if(sensor!=null)manager.registerListener(this,sensor,10000,handler);
        }catch(Exception e){Log.w("TurtleCam","Motion log unavailable",e);stop();}
    }
    void stop(){
        if(manager!=null)manager.unregisterListener(this);
        if(gyroUri!=null)try{
            if(gyroFile!=null)gyroFile.close();
            if(gyroEpoch==0)resolver.delete(gyroUri,null,null);
            else{
                ContentValues row=new ContentValues();
                row.put(MediaStore.Downloads.IS_PENDING,0);
                resolver.update(gyroUri,row,null,null);
            }
        }catch(Exception e){Log.w("TurtleCam","GCSV close failed",e);}
        gyroFile=null;
        gyroUri=null;
        if(out!=null)try{out.close();}catch(IOException ignored){}
        out=null;
        if(uri!=null){try{ContentValues row=new ContentValues();row.put(MediaStore.Downloads.IS_PENDING,0);resolver.update(uri,row,null,null);}catch(Exception e){Log.w("TurtleCam","Motion publication",e);}uri=null;}
    }
    public void onAccuracyChanged(Sensor s,int a){}
    public void onSensorChanged(SensorEvent e){
        if(out==null)return;
        if(gyroFile!=null && e.sensor.getType()==Sensor.TYPE_GYROSCOPE){
            if(gyroEpoch==0)gyroEpoch=e.timestamp;
            try{gyroFile.write((e.timestamp-gyroEpoch)/1000+","+e.values[0]+","+e.values[1]+","+e.values[2]+"\n");}
            catch(IOException failure){Log.w("TurtleCam","GCSV interrupted",failure);try{gyroFile.close();}catch(IOException ignored){}gyroFile=null;}
        }
        try{out.write(e.timestamp+","+e.sensor.getType()+","+e.values[0]+","+e.values[1]+","+e.values[2]+"\n");}catch(IOException ex){stop();}
    }
}

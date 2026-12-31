package dev.turtle.cam;

import android.hardware.*;
import android.hardware.camera2.*;
import android.os.Handler;
import java.nio.*;

// One sensor listener per camera. No disk logging or raw-frame modification.
final class MotionCrop implements SensorEventListener {
    private final SensorManager manager;
    private final Handler handler;
    private final long[] time=new long[256];
    private final float[][] gyro=new float[256][3];
    private final ByteBuffer data=ByteBuffer.allocateDirect(129*16).order(ByteOrder.nativeOrder());
    private long sequence,previous;
    private boolean active;
    volatile float zoom=1, appliedZoom=1;
    private static native void integrate(ByteBuffer data,int count,float smoothing,int pan);
    MotionCrop(SensorManager manager,Handler handler){this.manager=manager;this.handler=handler;}
    synchronized void enable(boolean on){
        if(active==on)return;
        if(active)manager.unregisterListener(this);
        active=on && manager.registerListener(this,manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),5000,handler);
        sequence=previous=0;
        reset();
    }
    private void reset(){for(int i=0;i<3;i++)data.putFloat(4*i,0);}
    public void onAccuracyChanged(Sensor sensor,int accuracy){}
    public synchronized void onSensorChanged(SensorEvent e){
        if(!active)return;
        int slot=(int)(sequence++ & 255);
        time[slot]=e.timestamp;
        System.arraycopy(e.values,0,gyro[slot],0,3);
    }
    synchronized void sample(long midpoint,float seconds,int pan,float[] out){
        java.util.Arrays.fill(out,0);
        if(!active || sequence==0)return;
        if(midpoint<=previous || midpoint-previous>150000000L){
            reset();previous=midpoint;return;
        }
        int count=0;
        long cursor=previous;
        for(long n=Math.max(0,sequence-128);n<sequence;n++){
            int i=(int)(n&255);
            if(time[i]<=cursor || time[i]>midpoint)continue;
            data.position(16*(++count));
            data.putFloat((time[i]-cursor)*1e-9f);
            for(int k=0;k<3;k++){out[3+k]=gyro[i][k];data.putFloat(gyro[i][k]);}
            cursor=time[i];
        }
        if(count==0 || midpoint-cursor>30000000L){reset();previous=midpoint;return;}
        previous=cursor;
        integrate(data,count,seconds,pan);
        for(int i=0;i<3;i++)out[i]=data.getFloat(4*i);
    }
}

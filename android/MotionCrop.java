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
    private final float[] bias=new float[3];
    private android.content.SharedPreferences preferences;
    synchronized void load(android.content.SharedPreferences prefs){
        preferences=prefs;
        for(int i=0;i<3;i++)bias[i]=prefs.getFloat("gyro.bias."+i,0);
    }
    synchronized void resetCalibration(){
        for(int i=0;i<3;i++)bias[i]=0;
        saveBias();
    }
    private void saveBias(){
        android.content.SharedPreferences.Editor edit=preferences.edit();
        for(int i=0;i<3;i++)edit.putFloat("gyro.bias."+i,bias[i]);
        edit.apply();
        previous=sequence=0;reset();
    }
    private boolean calibrating;
    void calibrate(java.util.function.BooleanSupplier canApply,java.util.function.Consumer<String> result){
        if(calibrating)return;
        Sensor sensor=manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if(sensor==null){result.accept("Gyroscope unavailable");return;}
        class Session implements SensorEventListener,Runnable{
            int n;
            long first,last;
            boolean unstable;
            final double[] sum=new double[3],squares=new double[3];
            public void onAccuracyChanged(Sensor sensor,int accuracy){}
            public void onSensorChanged(SensorEvent event){
                if(n==0)first=event.timestamp;
                else if(event.timestamp<=last || event.timestamp-last>80000000L)unstable=true;
                last=event.timestamp;
                n++;
                for(int i=0;i<3;i++){
                    double v=event.values[i];
                    if(!Double.isFinite(v) || Math.abs(v)>.10)unstable=true;
                    sum[i]+=v;squares[i]+=v*v;
                }
            }
            public void run(){
                manager.unregisterListener(this);
                calibrating=false;
                if(n<80 || last-first<2500000000L || unstable){result.accept("Unstable or missing samples · previous calibration retained");return;}
                double peak=0;
                for(int i=0;i<3;i++){
                    double mean=sum[i]/n;
                    peak=Math.max(peak,Math.sqrt(Math.max(0,squares[i]/n-mean*mean)));
                    if(Math.abs(mean)>.03 || peak>.01){result.accept("Movement detected · try again");return;}
                }
                if(!canApply.getAsBoolean()){result.accept("Camera busy · calibration discarded");return;}
                synchronized(MotionCrop.this){
                    for(int i=0;i<3;i++)bias[i]=(float)(sum[i]/n);
                    saveBias();
                }
                result.accept(String.format(java.util.Locale.ROOT,"Saved · %.1f Hz · peak noise %.5f rad/s",(n-1)*1e9/(last-first),peak));
            }
        }
        Session session=new Session();
        calibrating=manager.registerListener(session,sensor,5000,handler);
        if(calibrating)handler.postDelayed(session,3500);
        else result.accept("Gyroscope unavailable");
    }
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
        for(int i=0;i<3;i++)gyro[slot][i]=e.values[i]-bias[i];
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
            if(time[i]-cursor>50000000L){reset();previous=midpoint;return;}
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

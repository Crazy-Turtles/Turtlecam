package dev.turtle.cam.check;
import android.app.*;
import android.content.Intent;
import android.os.*;
import android.view.*;
import android.util.Log;
import dev.turtle.cam.Capture;

public class Buttons extends Instrumentation {
    Capture app;
    Bundle args;
    public void onCreate(Bundle b){args=b;start();}
    int phase(){return app.exchange(0)&255;}
    void waitFor(int a,int b){
        long end=SystemClock.elapsedRealtime()+12000;
        while(phase()!=a && phase()!=b){
            if(phase()==6 || SystemClock.elapsedRealtime()>end)throw new IllegalStateException("phase="+phase()+" expected="+a+" warning="+app.snapshot().split(";")[14]);
            SystemClock.sleep(25);
        }
    }
    void tap(boolean second){
        if(!app.hasWindowFocus())throw new IllegalStateException("No camera focus");
        View v=app.getWindow().getDecorView();
        float d=app.getResources().getDisplayMetrics().density;
        float x=v.getWidth()-48*d,y=second?v.getHeight()-42*d:v.getHeight()/2f;
        long t=SystemClock.uptimeMillis();
        for(int action:new int[]{0,1}){
            MotionEvent e=MotionEvent.obtain(t,SystemClock.uptimeMillis(),action,x,y,0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try{sendPointerSync(e);}finally{e.recycle();}
            SystemClock.sleep(45);
        }
    }
    void option(int key,int value){
        for(String row:app.snapshot().split(";")){
            if(!row.startsWith(key+","))continue;
            String[] vals=row.split(",");
            if(Integer.parseInt(vals[1])==value)return;
            for(int i=2;i<vals.length;i++)if(Integer.parseInt(vals[i])==value){
                app.exchange(key*100+i-2);
                SystemClock.sleep(key==38?1700:280);
                waitFor(1,5);
                if(app.snapshot().contains(";"+key+","+value+","))return;
            }
        }
        throw new IllegalStateException("Unavailable "+key+"="+value);
    }
    public void onStart(){
        Bundle out=new Bundle();
        try{
            app=(Capture)startActivitySync(new Intent(getTargetContext(),Capture.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            waitFor(1,5);
            SystemClock.sleep(1200);
            int count=Integer.parseInt(args.getString("count","1"));
            for(int lens=0;lens<Integer.parseInt(args.getString("lenses","1"));lens++){
                option(38,lens);
                option(14,1);
                option(34,0);
                if(app.snapshot().contains(";50,1,"))throw new IllegalStateException("Laptop recording enabled");
                for(String m:args.getString("modes","0").split(",")){
                    int mode=Integer.parseInt(m);
                    if(mode!=0){
                        option(36,1);option(44,mode);
                    }
                    for(int i=0;i<count;i++){
                        if(app.getSystemService(PowerManager.class).getCurrentThermalStatus()>=3 ||
                           Environment.getExternalStorageDirectory().getUsableSpace()<20L*1024*1024*1024)
                            throw new IllegalStateException("Thermal or storage limit");
                        Log.i("TurtleCam","Button test lens="+lens+" mode="+mode+" take="+(i+1)+" mic=1");
                        tap(mode!=0);
                        waitFor(mode==0?3:8,mode==0?3:8);
                        SystemClock.sleep(Integer.parseInt(args.getString("hold","300")));
                        tap(false);
                        waitFor(1,5);
                        Log.i("TurtleCam","Button result phase="+phase()+" warning="+app.snapshot().split(";")[14]);
                        SystemClock.sleep(400);
                    }
                }
            }
            out.putString("result","completed");
            finish(-1,out);
        }catch(Throwable failure){
            Log.e("TurtleCam","Button test failed",failure);
            out.putString("error",failure.toString());finish(0,out);
        }
    }
}

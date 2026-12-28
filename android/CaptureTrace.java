package dev.turtle.cam;

import android.hardware.camera2.CaptureResult;
import android.os.SystemClock;
import android.util.Log;

/** Each stage has one writer. Read after encoder workers have joined. */
final class CaptureTrace {
    private static final class Stage {
        final long[] pts=new long[128],wall=new long[128],id=new long[128];
        long last,largest,at,priorId=-1;
        int n,duplicates,gaps,idGaps;
        void add(long t,long number,long period){
            if(n!=0 && t==last){duplicates++;return;}
            int i=n++%pts.length;
            wall[i]=SystemClock.elapsedRealtimeNanos();pts[i]=t;id[i]=number;
            if(n>1){
                long gap=t-last;
                if(gap>largest){largest=gap;at=t;}
                if(gap>period*3/2)gaps++;
                if(number>=0 && priorId>=0 && number!=priorId+1)idGaps++;
            }
            last=t;priorId=number;
        }
        String report(){
            int i=(n+127)%128;
            return n+"/"+gaps+"/"+duplicates+" maxNs="+largest+" at="+at+" lastId="+id[i]+" idGaps="+idGaps+" lastWall="+wall[i];
        }
    }
    private Stage sensor,image,gpu,mux;
    private long inputPeriod,outputPeriod;
    long waitNs;
    int converted,missing,rejected;
    void reset(int fps,boolean cadence){
        sensor=new Stage();image=new Stage();gpu=new Stage();mux=new Stage();
        waitNs=converted=missing=rejected=0;
        outputPeriod=1000000000L/Math.max(1,fps);
        inputPeriod=cadence?1000000000L/30:outputPeriod;
    }
    void result(CaptureResult result){
        Long t=result.get(CaptureResult.SENSOR_TIMESTAMP);
        if(t!=null)sensor.add(t,result.getFrameNumber(),inputPeriod);
    }
    void image(long ts){if(image.n==0 || ts!=image.last)image.add(ts,-1,inputPeriod);}
    void submitted(long ts){gpu.add(ts,-1,outputPeriod);}
    void muxed(long us){mux.add(us*1000,-1,outputPeriod);}
    void finish(){
        Log.i("TurtleCam","Trace count/gaps/duplicates sensor="+sensor.report()+" image="+image.report()+
            " submitted="+gpu.report()+" mux="+mux.report()+" converted="+converted+" missing="+missing+
            " rejected="+rejected+" maxOfferNs="+waitNs);
    }
}

package dev.turtle.cam;

/** Centered fractions in active-array and camera-stream coordinates. */
final class Framing {
    final float sensorX,sensorY,streamX,streamY,aspect;
    Framing(float sensor,int vw,int vh,int w,int h,int ow,int oh,boolean nativeCrop){
        aspect=(float)ow/oh;
        float view=(float)vw/vh;
        sensorX=nativeCrop?(float)ow/w:Math.min(1,aspect/sensor);
        sensorY=nativeCrop?(float)oh/h:Math.min(1,sensor/aspect);
        streamX=Math.min(1,sensorX/Math.min(1,view/sensor));
        streamY=Math.min(1,sensorY/Math.min(1,sensor/view));
    }
}

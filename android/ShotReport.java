package dev.turtle.cam;

import android.content.*;
import android.net.Uri;
import android.provider.MediaStore;
import android.hardware.camera2.*;
import android.util.Log;
import java.io.*;
import java.util.*;

final class ShotReport {
    private final ContentResolver resolver;
    private BufferedWriter writer;
    private Uri uri;
    private final TreeMap<Long,TotalCaptureResult> results=new TreeMap<>();
    private final LinkedHashMap<Long,Integer> frames=new LinkedHashMap<>();
    String lutName="";
    private int rows;
    int nominalFps,missed;
    boolean convert25;
    private long first,prior;
    int cropTop,sensorHeight;
    private static String shading(CaptureResult result){
        android.hardware.camera2.params.LensShadingMap map=result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
        if(map==null)return "";
        float[] gains=new float[map.getGainFactorCount()];
        map.copyGainFactors(gains,0);
        java.nio.ByteBuffer buffer=java.nio.ByteBuffer.allocate(8+4*gains.length);
        buffer.putInt(map.getRowCount()).putInt(map.getColumnCount());
        for(float gain:gains)buffer.putFloat(gain);
        return android.util.Base64.encodeToString(buffer.array(),android.util.Base64.NO_WRAP);
    }
    private boolean remote;
    private long lastFlush;
    ShotReport(ContentResolver r){resolver=r;}
    private String staticMetadata;
    private void configureMetadata(CameraCharacteristics c,int rotation){
        staticMetadata=csv(c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT))+","+csv(c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN))+","+csv(c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL))+","+csv(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1))+","+csv(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2))+","+rotation+","+
            csv(c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1))+","+csv(c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2))+","+
            csv(c.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1))+","+csv(c.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2))+","+
            csv(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1))+","+csv(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2));
    }
    void openRemote(RemoteLink.Sink sink,CameraCharacteristics c,int rotation)throws IOException{
        remote=true;configureMetadata(c,rotation);writer=new BufferedWriter(new OutputStreamWriter(sink.output(),"UTF-8"));header();
    }
    void open(String name,CameraCharacteristics c,int rotation)throws IOException{
        configureMetadata(c,rotation);
        ContentValues values=new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME,name+".csv");
        values.put(MediaStore.Downloads.MIME_TYPE,"text/csv");
        values.put(MediaStore.Downloads.RELATIVE_PATH,"Download/TurtleCam");
        values.put(MediaStore.Downloads.IS_PENDING,1);
        uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
        writer=new BufferedWriter(new OutputStreamWriter(resolver.openOutputStream(uri),"UTF-8"));
        header();
    }
    private void header()throws IOException{
        writer.write("frame,sensor_timestamp_ns,iso,exposure_ns,frame_duration_ns,focus_diopters,red_gain,green_even_gain,green_odd_gain,blue_gain,cfa,black_level,white_level,color_transform1,color_transform2,orientation,illuminant1,illuminant2,calibration1,calibration2,forward1,forward2,dynamic_black,dynamic_white,frame_color_transform,rolling_shutter_ns,baked_lut,crop_left,crop_top,sensor_height,shading_be,estimated_missed_total,noise_profile,ois_ns_x_y\n");
    }
    boolean awaiting(long ts){return frames.containsKey(ts) && !results.containsKey(ts);}
    void result(TotalCaptureResult r){
        Long t=r.get(CaptureResult.SENSOR_TIMESTAMP);
        if(t!=null)results.put(t,r);
        if(results.size()>32)results.pollFirstEntry();
    }
    void frame(int count,long ts)throws IOException{
        frames.put(ts,count);
        flushRows(false);
    }
    private void flushRows(boolean end)throws IOException{
        while(!frames.isEmpty()){
            long ts=frames.keySet().iterator().next();
            TotalCaptureResult r=results.remove(ts);
            if(r==null && frames.size()<12 && !end)return;
            if(prior==0)first=ts;
            long clock=convert25?Profile.slot25(first,ts):ts;
            if(prior>0 && nominalFps>0)missed+=(int)Math.max(0,Math.round((clock-prior)*nominalFps/1e9)-1);
            prior=clock;
            String line=frames.remove(ts)+","+ts;
            if(r==null)line+=",,,,,,,,";
            else{
                line+=","+r.get(CaptureResult.SENSOR_SENSITIVITY)+","+r.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                    +","+r.get(CaptureResult.SENSOR_FRAME_DURATION)+","+r.get(CaptureResult.LENS_FOCUS_DISTANCE);
                android.hardware.camera2.params.RggbChannelVector g=r.get(CaptureResult.COLOR_CORRECTION_GAINS);
                line+=g==null?",,,,":","+g.getRed()+","+g.getGreenEven()+","+g.getGreenOdd()+","+g.getBlue();
            }
            line+=","+staticMetadata;
            if(r==null)line+=",,,,";
            else line+=","+csv(java.util.Arrays.toString(r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)))+
                ","+csv(r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL))+","+csv(r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM))+
                ","+csv(r.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW));
            writer.write(line+","+csv(lutName)+",0,"+cropTop+","+sensorHeight+","+(r==null?"":shading(r))+","+missed+","+noise(r)+","+ois(r)+"\n");rows++;
            if(remote && android.os.SystemClock.elapsedRealtime()-lastFlush>=500){writer.flush();lastFlush=android.os.SystemClock.elapsedRealtime();}
        }
    }
    private static String noise(CaptureResult r){
        if(r==null)return "";
        android.util.Pair<Double,Double>[] values=r.get(CaptureResult.SENSOR_NOISE_PROFILE);
        if(values==null)return "";
        StringJoiner out=new StringJoiner(";");
        for(android.util.Pair<Double,Double> v:values)out.add(v.first+" "+v.second);
        return csv(out);
    }
    private static String ois(CaptureResult r){
        if(r==null)return "";
        android.hardware.camera2.params.OisSample[] values=r.get(CaptureResult.STATISTICS_OIS_SAMPLES);
        if(values==null)return "";
        StringJoiner out=new StringJoiner(";");
        for(android.hardware.camera2.params.OisSample v:values)out.add(v.getTimestamp()+" "+v.getXshift()+" "+v.getYshift());
        return csv(out);
    }
    private static String csv(Object value){return "\""+String.valueOf(value).replace("\"","\"\"")+"\"";}
    void finish(boolean keep){
        try{
            if(writer!=null)try(BufferedWriter close=writer){flushRows(true);}
            if(keep && rows>0 && uri!=null){
                ContentValues v=new ContentValues();v.put(MediaStore.Downloads.IS_PENDING,0);
                if(resolver.update(uri,v,null,null)!=1)throw new IOException("Report publication");
                Log.i("TurtleCam","Report rows="+rows);
                uri=null;
            }
        }catch(Exception e){Log.w("TurtleCam","Shot report unavailable",e);}
        if(uri!=null)try{resolver.delete(uri,null,null);}catch(Exception e){Log.w("TurtleCam","Report cleanup",e);}
    }
}

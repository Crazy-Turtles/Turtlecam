package dev.turtle.cam;

import android.hardware.camera2.*;
import android.media.*;
import android.util.*;
import java.util.*;
import android.content.SharedPreferences;

final class Controls {
    final Map<Integer,List<Integer>> choices=new LinkedHashMap<>();
    final Map<Integer,Integer> values=new HashMap<>();
    final SharedPreferences prefs;
    Controls(SharedPreferences p){prefs=p;}
    void add(int key,int... list){
        List<Integer> options=new ArrayList<>();
        for(int v:list)if(!options.contains(v))options.add(v);
        if(options.isEmpty())return;
        choices.put(key,options);
        int selected=prefs.getInt("c"+key,options.get(0));
        values.put(key,options.contains(selected)?selected:options.get(0));
    }
    void range(int key,int initial,int low,int high,int step){
        List<Integer> options=new ArrayList<>(Collections.singletonList(initial));
        for(int v=low;v<=high;v+=step)options.add(v);
        add(key,options);
    }
    void add(int key,List<Integer> list){add(key,list.stream().mapToInt(i->i).toArray());}
    int mode(){return values.getOrDefault(72,Profile.VIDEO);}
    int output(){return Profile.output(mode(),get(44),get(73));}
    int get(int key){
        if(key==36)return mode()==Profile.LOG || mode()==Profile.RAW?1:0;
        if(key==34)return mode()==Profile.INTERVAL?Math.max(1,values.getOrDefault(34,1)):0;
        if(key==46 && mode()==Profile.LOG && get(73)>=1 && get(73)<=3)return Profile.suggested(get(73));
        if((key==42 || key==50) && mode()!=Profile.RAW)return 0;
        if(key==22 && mode()!=Profile.VIDEO && mode()!=Profile.INTERVAL)return 10;
        if(key==53)return get(66);
        return values.getOrDefault(key,0);
    }
    void defaultNoise(){
        if(!choices.containsKey(76) || prefs.contains("c76"))return;
        values.put(76,Profile.noise(get(71),get(11)));
    }
    void defaultRate(){
        int legacy=prefs.getInt("c13",16);
        int target=mode()==Profile.LOG?prefs.getInt("logMbps",Math.max(80,legacy)):legacy;
        values.put(13,choices.get(13).contains(target)?target:mode()==Profile.LOG?80:16);
    }
    void profiles(boolean raw,boolean ten,boolean log,boolean manual){
        if(!prefs.contains("c72")){
            int[] p=Profile.migrate(prefs.getInt("c44",-1),prefs.getInt("c36",0),prefs.getInt("c34",0),true);
            SharedPreferences.Editor edit=prefs.edit().putInt("c72",p[0]).putInt("c73",p[2]);
            if(prefs.contains("c44"))edit.putInt("c44",p[1]);
            if(p[0]==Profile.LOG && prefs.contains("c53"))edit.putInt("c66",prefs.getInt("c53",1));
            if(prefs.getInt("c16",0)==5)edit.putInt("c74",1).putInt("c16",0);
            edit.apply();
        }
        add(72,log?new int[]{0,1,2,3,4,5}:raw?new int[]{0,1,2,3,4}:new int[]{0,3});
        defaultRate();
        if(raw)add(44,ten?new int[]{1,0}:new int[]{0});
        if(log)add(73,java.util.stream.IntStream.range(0,Profile.CURVE.length).toArray());
        add(74,0,1);
        add(66,1,2,0);
        if(manual || choices.containsKey(67))add(67,1,0);
    }
    static boolean has(int[] a,int v){return a!=null && Arrays.stream(a).anyMatch(x->x==v);}
    static boolean encoder(String mime,int w,int h,int fps,int rate){
        for(MediaCodecInfo codec:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!codec.isEncoder() || (!codec.isHardwareAccelerated() && (h>1080 || mime.equals("video/hevc"))) || !Arrays.asList(codec.getSupportedTypes()).contains(mime))continue;
            MediaCodecInfo.VideoCapabilities video=codec.getCapabilitiesForType(mime).getVideoCapabilities();
            if(video.areSizeAndRateSupported(w,h,fps) && (rate==0 || video.getBitrateRange().contains(rate*1000000)))return true;
        }
        return false;
    }
    List<Integer> nativeRates;
    final Set<Integer> fastRates=new HashSet<>();
    boolean highSpeed(){return mode()==Profile.VIDEO && fastRates.contains(get(11));}
    int playback(){return mode()==Profile.VIDEO && get(86)<get(11)?get(86):0;}
    boolean convert25;
    void init(CameraCharacteristics c,Size base,Size[] recorder,boolean audio){
        choices.clear();values.clear();
        List<Integer> sizes=new ArrayList<>();
        sizes.add(base.getHeight());
        for(Size s:recorder){
            if(s.getWidth()*base.getHeight()!=s.getHeight()*base.getWidth())continue;
            int h=s.getHeight();
            if((h==480||h==720||h==1080||h==1440||h==2160) && (encoder("video/avc",s.getWidth(),h,30,16)||encoder("video/hevc",s.getWidth(),h,30,16)))sizes.add(h);
        }
        add(10,sizes);
        List<Integer> fps=new ArrayList<>();
        for(Range<Integer> r:c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES))
            if(r.getLower().equals(r.getUpper()) && r.getUpper()>0 && !fps.contains(r.getUpper()))fps.add(r.getUpper());
        Collections.sort(fps);
        if(fps.remove(Integer.valueOf(30)))fps.add(0,30);
        convert25=!fps.contains(25) && fps.contains(30);
        if(fps.isEmpty())fps.add(30);
        if(convert25)fps.add(25);
        nativeRates=new ArrayList<>(fps);add(11,fps);
        add(12,encoder("video/hevc",base.getWidth(),base.getHeight(),30,16)?new int[]{0,1}:new int[]{0});
        add(13,16,24,40,60,80,100,120,150,200,250,300,400,8,160);
        add(14,audio?new int[]{1,0}:new int[]{0});
        add(15,128,192,256,96);
        add(16,0,1,2,3,4);
        if(Boolean.TRUE.equals(c.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)))add(67,0,1);
        if(Boolean.TRUE.equals(c.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)))add(68,0,1);
        if(has(c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),0) && c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)!=null && c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)>0)add(69,0,1);
        add(70,0,1,12,24,25,30,48,60,120);
        range(17,95,50,100,1);
        add(18,0,1,2,3);
        add(19,0,1,2,3);
        add(20,0,1,2,3);
        int[] awb=c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);
        List<Integer> white=new ArrayList<>();
        for(int v:new int[]{1,5,6,2,3,4,7,8})if(has(awb,v))white.add(v);
        add(21,white);
        if(has(awb,0) && has(c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES),
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)
            && c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)!=null){
            List<Integer> kelvin=new ArrayList<>(Collections.singletonList(0));
            for(int t=2000;t<=10000;t+=100)kelvin.add(t);
            add(64,kelvin);
            range(65,0,-30,30,1);
        }
        Range<Float> zoom=c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        List<Integer> ratios=new ArrayList<>();
        for(int z:new int[]{5,6,7,8,9,10,15,20,30,40,50,80,100})if(zoom!=null && zoom.contains(z/10f))ratios.add(z);
        add(22,ratios);
        Float min=c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        if(min!=null && min>0 && has(c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),0)){
            List<Integer> focus=new ArrayList<>(Arrays.asList(-1,0));
            for(int d=1;d<=Math.min(96,min*10);d++)focus.add(d);
            if(min>=10)focus.add(100);
            add(23,focus);
        }
        if(Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)))add(24,0,1);
        if(has(c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES),1))add(25,0,1);
        if(has(c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION),1))add(26,0,1);
        Range<Integer> ev=c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        float step=c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP).floatValue();
        List<Integer> offsets=new ArrayList<>();
        for(int stops:new int[]{0,1,2,3,-3,-2,-1})if(step>0 && ev.contains(Math.round(stops/step)))offsets.add(stops);
        add(27,offsets);
        add(28,0,1,2,3);
        add(29,0,1,2);
        add(30,0,1,2);
        add(31,90,1,3,5,10,30);
        add(32,0,1);
        add(33,0,1,2,3,4);
        add(34,1,2,5,10);
        add(35,1024,256,512,2048,4096,8192);
        
        add(37,0,1,2);
        if(!prefs.contains("c37"))values.put(37,1);
        int[] edges=c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
        if(edges!=null)add(39,Arrays.stream(edges).filter(x->x<=2).toArray());
        range(41,0,-10,10,1);
        add(42,0,1);
        add(43,0,1,2,3,4,5);
        List<Integer> strengths=new ArrayList<>(Arrays.asList(100,0,25,50,75));
        for(int v=2;v<100;v+=2)strengths.add(v);
        add(55,strengths);
    }
    // Planckian locus fit, CIE 1931 xy. The sensor matrix maps XYZ to native channels.
    static android.hardware.camera2.params.RggbChannelVector gains(CameraCharacteristics c,int kelvin,int tint){
        double u=1000.0/kelvin;
        double x=kelvin<=4000?-.2661239*u*u*u-.2343589*u*u+.8776956*u+.179910:
            -3.0258469*u*u*u+2.1070379*u*u+.2226347*u+.240390;
        double y=kelvin<=2222?-1.1063814*x*x*x-1.34811020*x*x+2.18555832*x-.20219683:
            kelvin<=4000?-.9549476*x*x*x-1.37418593*x*x+2.09137015*x-.16748867:
            3.081758*x*x*x-5.8733867*x*x+3.75112997*x-.37001483;
        android.hardware.camera2.params.ColorSpaceTransform m=c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1);
        double[] rgb=new double[3];
        for(int i=0;i<3;i++){
            rgb[i]=m.getElement(0,i).doubleValue()*x/y+m.getElement(1,i).doubleValue()
                +m.getElement(2,i).doubleValue()*(1-x-y)/y;
            if(rgb[i]<=0)throw new IllegalArgumentException("Invalid sensor white point");
        }
        rgb[1]*=Math.pow(2,tint/100.);
        double peak=Math.max(rgb[0],Math.max(rgb[1],rgb[2]));
        float g=(float)(peak/rgb[1]);
        return new android.hardware.camera2.params.RggbChannelVector((float)(peak/rgb[0]),g,g,(float)(peak/rgb[2]));
    }
    void apply(CaptureRequest.Builder b,CameraCharacteristics c,boolean manual){
        if(choices.containsKey(39))b.set(CaptureRequest.EDGE_MODE,get(39));
        if(choices.containsKey(21))b.set(CaptureRequest.CONTROL_AWB_MODE,get(21));
        if(choices.containsKey(64)){
            boolean fixed=get(64)!=0;
            b.set(CaptureRequest.COLOR_CORRECTION_MODE,fixed?CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX:CaptureRequest.COLOR_CORRECTION_MODE_FAST);
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS,fixed?gains(c,get(64),get(65)):null);
            if(fixed)b.set(CaptureRequest.CONTROL_AWB_MODE,CaptureRequest.CONTROL_AWB_MODE_OFF);
        }
        if(choices.containsKey(22))b.set(CaptureRequest.CONTROL_ZOOM_RATIO,get(22)/10f);
        int[] af=c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if(choices.containsKey(23) && get(23)>=0){
            b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_OFF);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE,get(23)/10f);
        }else{
            int continuous=has(af,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                ?CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO:CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE;
            if(has(af,continuous))b.set(CaptureRequest.CONTROL_AF_MODE,continuous);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE,null);
        }
        if(choices.containsKey(24))b.set(CaptureRequest.FLASH_MODE,get(24)*2);
        if(choices.containsKey(25))b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,get(25));
        if(choices.containsKey(26))b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,get(26));
        int band=get(11)==25 || get(11)==50?CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ:CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO;
        if(!manual && has(c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES),band))
            b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,band);
        if(choices.containsKey(27) && choices.get(27).size()>1)b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,manual?0:Math.round(get(27)/c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP).floatValue()));
        int sensorRate=convert25 && get(11)==25?30:get(11);
        Range<Integer> rate=new Range<>(sensorRate,sensorRate);
        if(Arrays.asList(c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)).contains(rate))b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,rate);
        if(manual)b.set(CaptureRequest.SENSOR_FRAME_DURATION,1000000000L/sensorRate);
    }
}

package dev.turtle.cam;

import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.graphics.ImageFormat;
import android.media.*;
import android.os.Build;
import android.util.Size;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Probe {
    static void save(CameraManager manager, File dir) throws Exception {
        JSONObject report=new JSONObject();
        report.put("schema",1).put("status","advertised").put("build",Build.FINGERPRINT);
        JSONArray cameras=new JSONArray();
        report.put("cameras",cameras);
        Set<String> ids=new LinkedHashSet<>(Arrays.asList(manager.getCameraIdList()));
        for(String id:manager.getCameraIdList()) ids.addAll(manager.getCameraCharacteristics(id).getPhysicalCameraIds());
        for(String id:ids){
            JSONObject lens=new JSONObject().put("id",id);
            cameras.put(lens);
            try{
                CameraCharacteristics c=manager.getCameraCharacteristics(id);
                lens.put("physical",new JSONArray(c.getPhysicalCameraIds()));
                lens.put("facing",c.get(CameraCharacteristics.LENS_FACING));
                lens.put("iso",String.valueOf(c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)));
                lens.put("exposureNs",String.valueOf(c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)));
                lens.put("minFocusDiopters",c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE));
                lens.put("capabilities",new JSONArray(c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)));
                lens.put("fps",Arrays.toString(c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)));
                lens.put("stabilization",Arrays.toString(c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)));
                StreamConfigurationMap map=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                JSONArray streams=new JSONArray();
                lens.put("outputs",streams);
                for(int format:new int[]{ImageFormat.RAW10,ImageFormat.RAW12,ImageFormat.RAW_SENSOR,ImageFormat.PRIVATE}){
                    Size[] sizes=map.getOutputSizes(format);
                    if(sizes==null)continue;
                    for(Size s:sizes){
                        streams.put(new JSONObject().put("format",format).put("width",s.getWidth()).put("height",s.getHeight())
                            .put("minimumNs",map.getOutputMinFrameDuration(format,s)).put("stallNs",map.getOutputStallDuration(format,s)));
                    }
                }
            }catch(Exception e){lens.put("error",e.toString());}
        }
        JSONArray codecs=new JSONArray();
        report.put("encoders",codecs);
        for(MediaCodecInfo codec:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!codec.isEncoder() || codec.isAlias())continue;
            for(String type:codec.getSupportedTypes()){
                if(!type.startsWith("video/"))continue;
                JSONObject entry=new JSONObject().put("name",codec.getName()).put("type",type).put("hardware",codec.isHardwareAccelerated());
                codecs.put(entry);
                JSONArray profiles=new JSONArray();
                entry.put("profiles",profiles);
                for(MediaCodecInfo.CodecProfileLevel p:codec.getCapabilitiesForType(type).profileLevels)
                    profiles.put(new JSONObject().put("profile",p.profile).put("level",p.level));
            }
        }
        try(FileOutputStream file=new FileOutputStream(new File(dir,"probe.json"))){
            file.write(report.toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }
}

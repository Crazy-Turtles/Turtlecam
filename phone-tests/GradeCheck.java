package dev.turtle.cam;

import android.media.*;
import android.os.Looper;
import org.json.JSONObject;

// Standalone runner compiled separately from the shipping APK, using the same Grade class.
public final class GradeCheck {
    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        new Thread(()->{
            MediaExtractor input=new MediaExtractor();
            try(Grade grade=new Grade()){
                input.setDataSource(args[0]);
                int picture=-1,sound=-1;
                for(int i=0;i<input.getTrackCount();i++){
                    String mime=input.getTrackFormat(i).getString("mime");
                    if(mime.startsWith("video/"))picture=i;
                    if(mime.startsWith("audio/"))sound=i;
                }
                input.selectTrack(picture);
                MediaMuxer mux=new MediaMuxer(args[1],0);
                try{
                    int count=grade.render(input,picture,sound,mux,new JSONObject()
                        .put("ev",.25).put("contrast",1.1).put("sat",0).put("hevc",false)
                        .put("mbps",8).put("in",500000).put("out",2500000),null,0);
                    System.out.println("Graded "+count+" frames");
                    if(count!=48)throw new AssertionError("Wrong count");
                }finally{mux.release();}
            }catch(Throwable error){error.printStackTrace();System.exit(1);}
            finally{input.release();}
            System.exit(0);
        }).start();
        Looper.loop();
    }
}

package dev.turtle.cam;

import android.graphics.SurfaceTexture;
import android.media.*;
import android.opengl.*;
import android.os.*;
import android.view.Surface;
import java.io.*;
import java.nio.*;
import java.util.concurrent.*;
import org.json.JSONObject;
import static android.opengl.GLES30.*;
import static android.opengl.EGL14.*;

final class Grade implements AutoCloseable {
    private EGLDisplay display=EGL_NO_DISPLAY;
    private EGLContext context=EGL_NO_CONTEXT;
    private EGLSurface window=EGL_NO_SURFACE;
    private MediaCodec encoder,decoder;
    private Surface sink,source;
    private SurfaceTexture texture;
    private final Semaphore ready=new Semaphore(0);
    private final float[] matrix=new float[16];
    private int program,external;
    private static int shader(int kind,String code)throws IOException{
        int id=glCreateShader(kind);
        glShaderSource(id,code);glCompileShader(id);
        int[] ok=new int[1];glGetShaderiv(id,GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0)throw new IOException(glGetShaderInfoLog(id));
        return id;
    }
    private int uniform(String name){return glGetUniformLocation(program,name);}
    private void setup(JSONObject job,Lut lut)throws Exception{
        display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if(!eglInitialize(display,null,0,null,0))throw new IOException("Grade display unavailable");
        EGLConfig[] cfg=new EGLConfig[1];
        int[] n=new int[1];
        int[] attrs={EGL_SURFACE_TYPE,EGL_WINDOW_BIT,EGL_RENDERABLE_TYPE,64,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,0x3142,1,EGL_NONE};
        if(!eglChooseConfig(display,attrs,0,cfg,0,1,n,0)||n[0]==0)throw new IOException("No recording EGL config");
        context=eglCreateContext(display,cfg[0],EGL_NO_CONTEXT,new int[]{EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},0);
        window=eglCreateWindowSurface(display,cfg[0],sink,new int[]{EGL_NONE},0);
        if(!eglMakeCurrent(display,window,window,context))throw new IOException("Grade surface unavailable");
        program=glCreateProgram();
        glAttachShader(program,shader(GL_VERTEX_SHADER,"#version 300 es\n"+
            "uniform mat4 m;out vec2 uv;void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);"+
            "gl_Position=vec4(p*2.-1.,0.,1.);uv=(m*vec4(p,0.,1.)).xy;}"));
        glAttachShader(program,shader(GL_FRAGMENT_SHADER,"#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\n"+
            "precision highp float;uniform highp samplerExternalOES feed;uniform highp sampler3D cube;"+
            "uniform vec3 params,lo,hi;uniform float dim;in vec2 uv;out vec4 result;"+
            "void main(){vec3 c=texture(feed,uv).rgb;c=(c*params.x-.5)*params.y+.5;"+
            "c=mix(vec3(dot(c,vec3(.2126,.7152,.0722))),c,params.z);"+
            "if(dim>0.)c=texture(cube,(clamp((c-lo)/(hi-lo),0.,1.)*(dim-1.)+.5)/dim).rgb;"+
            "result=vec4(clamp(c,0.,1.),1.);}"));
        glLinkProgram(program);glGetProgramiv(program,GL_LINK_STATUS,n,0);
        if(n[0]==0)throw new IOException(glGetProgramInfoLog(program));
        glUseProgram(program);
        glUniform3f(uniform("params"),(float)Math.pow(2,job.getDouble("ev")),(float)job.getDouble("contrast"),(float)job.getDouble("sat"));
        glUniform1i(uniform("cube"),1);
        glActiveTexture(GL_TEXTURE1);
        glGenTextures(1,n,0);glBindTexture(GL_TEXTURE_3D,n[0]);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        if(lut!=null){
            glUniform1f(uniform("dim"),lut.size);
            glUniform3fv(uniform("lo"),1,lut.minimum,0);glUniform3fv(uniform("hi"),1,lut.maximum,0);
            glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA16F,lut.size,lut.size,lut.size,0,GL_RGBA,GL_HALF_FLOAT,lut.pixels.duplicate().rewind());
        }else glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA8,1,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
        glActiveTexture(GL_TEXTURE0);glGenTextures(1,n,0);external=n[0];
        texture=new SurfaceTexture(external);
        texture.setOnFrameAvailableListener(t->ready.release(),new Handler(Looper.getMainLooper()));
        source=new Surface(texture);
    }
    private int track=-1,audio=-1,submitted,written;
    private long first=-1;
    private boolean drain(MediaMuxer mux,MediaFormat sound,boolean finish)throws Exception{
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        long deadline=SystemClock.elapsedRealtime()+10000;
        while(true){
            int slot=encoder.dequeueOutputBuffer(info,finish?10000:0);
            if(slot==MediaCodec.INFO_TRY_AGAIN_LATER){
                if(!finish)return false;
                if(SystemClock.elapsedRealtime()>deadline)throw new IOException("Grade encoder timeout");
            }else if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                track=mux.addTrack(encoder.getOutputFormat());
                if(sound!=null)audio=mux.addTrack(sound);
                mux.start();
            }else if(slot>=0){
                try{
                    if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                        mux.writeSampleData(track,encoder.getOutputBuffer(slot),info);written++;
                    }
                }finally{encoder.releaseOutputBuffer(slot,false);}
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)return true;
            }
        }
    }
    int render(MediaExtractor input,int picture,int sound,MediaMuxer mux,JSONObject job,Lut lut,long reserve)throws Exception{
        MediaFormat src=input.getTrackFormat(picture);
        int transfer=src.getInteger(MediaFormat.KEY_COLOR_TRANSFER,3);
        if(transfer==6 || transfer==7)throw new IOException("HDR source requires an HDR export path");
        long start=job.getLong("in"),end=job.getLong("out");
        int w=src.getInteger("width"),h=src.getInteger("height");
        int rate=src.getInteger("frame-rate",30);
        String mime=job.getBoolean("hevc")?"video/hevc":"video/avc";
        MediaFormat dest=MediaFormat.createVideoFormat(mime,w,h);
        dest.setInteger("frame-rate",rate);
        dest.setInteger("bitrate",job.getInt("mbps")*1000000);
        dest.setInteger("i-frame-interval",1);
        dest.setInteger("max-bframes",0);
        dest.setInteger("color-format",MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        dest.setInteger("color-standard",MediaFormat.COLOR_STANDARD_BT709);
        dest.setInteger("color-transfer",MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        dest.setInteger("color-range",MediaFormat.COLOR_RANGE_LIMITED);
        mux.setOrientationHint(src.getInteger("rotation-degrees",0));src.setInteger("rotation-degrees",0);
        encoder=MediaCodec.createEncoderByType(mime);encoder.configure(dest,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
        sink=encoder.createInputSurface();encoder.start();setup(job,lut);
        decoder=MediaCodec.createDecoderByType(src.getString("mime"));
        decoder.configure(src,source,null,0);decoder.start();
        input.seekTo(start,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        MediaFormat audioFormat=sound>=0?input.getTrackFormat(sound):null;
        boolean sent=false;
        long last=-1,progress=SystemClock.elapsedRealtime();
        MediaCodec.BufferInfo frame=new MediaCodec.BufferInfo();
        glViewport(0,0,w,h);
        while(true){
            if(SystemClock.elapsedRealtime()-progress>15000)throw new IOException("Grade decoder timeout");
            if(!sent){
                int slot=decoder.dequeueInputBuffer(3000);
                if(slot>=0){
                    long pts=input.getSampleTime();
                    if(pts<0 || pts>=end){
                        decoder.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);sent=true;
                    }else{
                        int bytes=input.readSampleData(decoder.getInputBuffer(slot),0);
                        decoder.queueInputBuffer(slot,0,bytes,pts,0);input.advance();
                    }
                }
            }
            drain(mux,audioFormat,false);
            int index=decoder.dequeueOutputBuffer(frame,5000);
            if(index<0)continue;
            progress=SystemClock.elapsedRealtime();
            boolean draw=frame.size>0 && frame.presentationTimeUs>=start && frame.presentationTimeUs<end;
            decoder.releaseOutputBuffer(index,draw);
            if(draw){
                if(submitted%24==0 && Environment.getExternalStorageDirectory().getUsableSpace()<reserve+(64L<<20))
                    throw new IOException("Storage reserve");
                if(!ready.tryAcquire(3,TimeUnit.SECONDS))throw new IOException("Missing grade texture");
                texture.updateTexImage();texture.getTransformMatrix(matrix);
                glUniformMatrix4fv(uniform("m"),1,false,matrix,0);
                glDrawArrays(GL_TRIANGLES,0,3);
                if(first<0)first=frame.presentationTimeUs;
                last=frame.presentationTimeUs-first;
                if(glGetError()!=GL_NO_ERROR || !EGLExt.eglPresentationTimeANDROID(display,window,last*1000) ||
                        !eglSwapBuffers(display,window))throw new IOException("GPU grade failed");
                submitted++;
            }
            if((frame.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
        }
        if(submitted==0)throw new IOException("No frames in trim");
        encoder.signalEndOfInputStream();
        drain(mux,audioFormat,true);
        if(written!=submitted)throw new IOException("Incomplete grade");
        if(audio>=0){
            input.unselectTrack(picture);input.selectTrack(sound);
            input.seekTo(first,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            ByteBuffer packet=ByteBuffer.allocateDirect(1024*1024);
            while(input.getSampleTime()>=0 && input.getSampleTime()<end && input.getSampleTime()-first<last+1000000/Math.max(rate,1)){
                long pts=input.getSampleTime()-first;
                if(pts>=0){
                    packet.clear();int length=input.readSampleData(packet,0);
                    frame.set(0,length,pts,1);mux.writeSampleData(audio,packet,frame);
                }
                if(!input.advance())break;
            }
        }
        mux.stop();return written;
    }
    public void close(){
        if(decoder!=null)decoder.release();
        if(source!=null)source.release();
        if(texture!=null)texture.release();
        if(display!=EGL_NO_DISPLAY){
            eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
            if(window!=EGL_NO_SURFACE)eglDestroySurface(display,window);
            if(context!=EGL_NO_CONTEXT)eglDestroyContext(display,context);
            eglTerminate(display);
        }
        if(sink!=null)sink.release();
        if(encoder!=null)encoder.release();
    }
}

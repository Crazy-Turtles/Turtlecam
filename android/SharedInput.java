package dev.turtle.cam;

import android.hardware.*;
import android.media.*;
import android.opengl.*;
import android.view.Surface;
import static android.opengl.GLES31.*;
import java.io.IOException;
import java.time.Duration;

final class SharedInput implements AutoCloseable {
    static { System.loadLibrary("turtlebuffer"); }
    private static native boolean bind(HardwareBuffer hardware);
    private final Surface surface;
    private ImageWriter writer;
    private Image pending;
    private int fbo,color,program;
    private final int width,height;
    SharedInput(Surface surface,int w,int h){
        this.surface=surface;width=w;height=h;
    }
    void prepare(int tag,boolean bt709,boolean qti)throws Exception{
        int transfer=tag==1?DataSpace.TRANSFER_HLG:tag==2?DataSpace.TRANSFER_ST2084:
            tag==4?DataSpace.TRANSFER_LINEAR:DataSpace.TRANSFER_SMPTE_170M;
        int space=DataSpace.pack(bt709?DataSpace.STANDARD_BT709:DataSpace.STANDARD_BT2020,
            transfer,tag>=1 && tag<=3?DataSpace.RANGE_LIMITED:DataSpace.RANGE_FULL);
        if(!glGetString(GL_EXTENSIONS).contains("GL_EXT_YUV_target"))throw new IOException("No GPU YUV target");
        writer=new ImageWriter.Builder(surface).setMaxImages(3).setWidthAndHeight(width,height)
            // Qualcomm VENUS P010, defined by gralloc_priv.h. Probe before recording.
            // https://android.googlesource.com/platform/hardware/qcom/sdm845/display/+/android-10.0.0_r40/gralloc/gralloc_priv.h
            .setHardwareBufferFormat(qti?0x7FA30C0A:HardwareBuffer.YCBCR_P010)
            .setUsage(HardwareBuffer.USAGE_GPU_COLOR_OUTPUT|HardwareBuffer.USAGE_VIDEO_ENCODE)
            .setDataSpace(space).build();
        int[] id=new int[1];
        glGenFramebuffers(1,id,0);fbo=id[0];
        glGenTextures(1,id,0);color=id[0];
        program=glCreateProgram();
        attach(GL_VERTEX_SHADER,"#version 310 es\nvoid main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.-1.,0.,1.);}");
        attach(GL_FRAGMENT_SHADER,"#version 310 es\n#extension GL_EXT_YUV_target : require\n"+
            "precision highp float;precision highp int;layout(std430,binding=0) readonly buffer InputPixels{uint yuv[];};"+
            "uniform int width,height;layout(yuv) out vec4 c;void main(){ivec2 p=ivec2(gl_FragCoord.xy);"+
            "int pitch=width/2;uint l=yuv[p.y*pitch+p.x/2];uint uv=yuv[(height+p.y/2)*pitch+p.x/2];"+
            "c=vec4(vec3(uvec3((l>>uint(6+16*(p.x&1)))&1023u,(uv>>6)&1023u,uv>>22))/1023.,1.);}");
        glLinkProgram(program);glGetProgramiv(program,GL_LINK_STATUS,id,0);
        if(id[0]==0)throw new IOException(glGetProgramInfoLog(program));
        acquire();
        glBindFramebuffer(GL_FRAMEBUFFER,0);
    }
    private void attach(int type,String source)throws IOException{
        int shader=glCreateShader(type);
        glShaderSource(shader,source);glCompileShader(shader);
        int[] ok=new int[1];glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0)throw new IOException(glGetShaderInfoLog(shader));
        glAttachShader(program,shader);glDeleteShader(shader);
    }
    private void acquire()throws Exception{
        pending=writer.dequeueInputImage();
        try(SyncFence ready=pending.getFence()){
            if(ready.isValid() && !ready.await(Duration.ofSeconds(1)))throw new IOException("Encoder buffer busy");
        }
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);glActiveTexture(GL_TEXTURE3);glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,color);
        try(HardwareBuffer buffer=pending.getHardwareBuffer()){
            if(buffer==null || buffer.getWidth()!=width || buffer.getHeight()!=height || !bind(buffer))
                throw new IOException("Encoder rejected P010 hardware buffer");
        }
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GLES11Ext.GL_TEXTURE_EXTERNAL_OES,color,0);glActiveTexture(GL_TEXTURE0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IOException("Incomplete hardware framebuffer");
    }
    void probe(EGLDisplay display)throws Exception{
        int[] buffer=new int[1];
        glGenBuffers(1,buffer,0);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,buffer[0]);
        // Four luma quadrants and asymmetric chroma catch flipped rows and U/V swaps.
        int bytes=width*height*3;
        glBufferData(GL_SHADER_STORAGE_BUFFER,bytes,null,GL_STREAM_DRAW);
        java.nio.ByteBuffer block=(java.nio.ByteBuffer)glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,bytes,GL_MAP_WRITE_BIT|GL_MAP_INVALIDATE_BUFFER_BIT);
        if(block==null)throw new IOException("No probe buffer");
        java.nio.IntBuffer words=block.order(java.nio.ByteOrder.nativeOrder()).asIntBuffer();
        int[] row=new int[width/2];
        for(int band=0;band<3;band++){
            for(int i=0;i<row.length;i++){
                int v=129+384*band+(i<row.length/2?0:192);
                row[i]=band==2?(401<<6)|(633<<22):(v<<6)|(v<<22);
            }
            for(int i=0;i<height/2;i++)words.put(row);
        }
        if(!glUnmapBuffer(GL_SHADER_STORAGE_BUFFER))throw new IOException("Invalid probe buffer");
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,buffer[0]);
        // Some encoders buffer the first IDR. Use distinct, nonzero timestamps.
        for(int i=1;i<=3;i++)present(display,i*33333333L);
        glDeleteBuffers(1,buffer,0);
    }
    static void validate(MediaFormat encoded,byte[] au,int w,int h)throws Exception{
        MediaCodec decoder=MediaCodec.createDecoderByType("video/hevc");
        try{
            MediaFormat f=MediaFormat.createVideoFormat("video/hevc",w,h);
            f.setByteBuffer("csd-0",encoded.getByteBuffer("csd-0").duplicate());
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010);
            decoder.configure(f,null,null,0);
            decoder.start();
            int slot=decoder.dequeueInputBuffer(500000);
            if(slot<0)throw new IOException("No probe decoder input");
            decoder.getInputBuffer(slot).put(au);
            decoder.queueInputBuffer(slot,0,au.length,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long until=android.os.SystemClock.elapsedRealtime()+1500;
            while(android.os.SystemClock.elapsedRealtime()<until){
                int index=decoder.dequeueOutputBuffer(info,20000);
                if(index<0)continue;
                try{
                    MediaFormat out=decoder.getOutputFormat();
                    if(info.size==0 || out.getInteger(MediaFormat.KEY_COLOR_FORMAT)!=54)
                        throw new IOException("Probe did not decode as P010");
                    int stride=out.getInteger("stride",w*2);
                    int uv=info.offset+stride*out.getInteger("slice-height",h);
                    java.nio.ByteBuffer data=decoder.getOutputBuffer(index).duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    int worst=0;
                    for(int i=0;i<4;i++){
                        int x=(i%2*2+1)*w/4,y=(i/2*2+1)*h/4;
                        int luma=data.getShort(info.offset+y*stride+x*2)>>>6 & 1023;
                        int pair=uv+(y/2)*stride+(x/2)*4;
                        int u=data.getShort(pair)>>>6 & 1023,v=data.getShort(pair+2)>>>6 & 1023;
                        worst=Math.max(worst,Math.max(Math.abs(luma-129-i*192),Math.max(Math.abs(u-401),Math.abs(v-633))));
                    }
                    android.util.Log.i("TurtleCam","Shared P010 decoded "+w+"x"+h+" worstCodeDelta="+worst);
                    if(worst>12)throw new IOException("Shared YUV levels or layout incorrect");
                    return;
                }finally{decoder.releaseOutputBuffer(index,false);}
            }
            throw new IOException("Probe decode timeout");
        }finally{decoder.release();}
    }
    void present(EGLDisplay display,long ns)throws Exception{
        if(pending==null)acquire();
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glUseProgram(program);glUniform1i(glGetUniformLocation(program,"width"),width);
        glUniform1i(glGetUniformLocation(program,"height"),height);glViewport(0,0,width,height);glDisable(GL_DITHER);
        glDrawArrays(GL_TRIANGLES,0,3);
        if(glGetError()!=GL_NO_ERROR)throw new IOException("GPU encoder draw failed");
        EGLSync sync=EGL15.eglCreateSync(display,EGLExt.EGL_SYNC_NATIVE_FENCE_ANDROID,new long[]{EGL14.EGL_NONE},0);
        if(sync==null || sync==EGL15.EGL_NO_SYNC)glFinish();
        else{
            glFlush();
            try(SyncFence fence=EGLExt.eglDupNativeFenceFDANDROID(display,sync)){
                if(fence!=null && fence.isValid())pending.setFence(fence);else glFinish();
            }finally{EGL15.eglDestroySync(display,sync);}
        }
        pending.setTimestamp(ns);
        writer.queueInputImage(pending);
        pending=null;
        glBindFramebuffer(GL_FRAMEBUFFER,0);
    }
    public void close(){
        if(!EGL14.EGL_NO_CONTEXT.equals(EGL14.eglGetCurrentContext())){
            if(fbo!=0)glDeleteFramebuffers(1,new int[]{fbo},0);
            if(color!=0)glDeleteTextures(1,new int[]{color},0);
            if(program!=0)glDeleteProgram(program);
        }
        if(pending!=null)pending.close();
        if(writer!=null)writer.close();
        surface.release();
    }
}


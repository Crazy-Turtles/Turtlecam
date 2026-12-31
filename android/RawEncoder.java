package dev.turtle.cam;

import android.hardware.camera2.*;
import android.hardware.camera2.params.*;
import android.media.*;
import android.opengl.*;

import android.util.Log;
import java.io.*;
import static android.opengl.EGL14.*;
import static android.opengl.GLES31.*;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

// Setup on Capture, then exclusive EGL ownership on RawGPU and mux ownership on RawMux.
final class RawEncoder implements AutoCloseable {
    private MediaCodec codec;
    private TakeMux mux;
    private boolean fragments;
    private volatile SyncAudio audio;
    private volatile boolean audioFailed;
    boolean audioFailed(){return audioFailed;}
    private void pumpAudio(long end,boolean finish){
        if(audio==null || track<0)return;
        try{audio.pump(first,end,finish);}
        catch(Exception e){
            Log.e("TurtleCam","Audio interrupted, retaining video",e);
            audioFailed=true;audio.close();audio=null;
        }
    }
    private volatile long last;
    private int rate,audioKbps;
    int meter(){SyncAudio a=audio;return a==null?0:a.meter();}
    int peak(){SyncAudio a=audio;return a==null?0:a.peak();}
    void microphone(int kbps,int gainDb)throws Exception{
        audio=new SyncAudio();
        audioKbps=kbps;audio.start(kbps,null,gainDb);
    }

    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface window;
    private int program,texture,track=-1,bytes,width,height,stride,rows;
    private volatile int frames;
    int muxedFrames(){return frames;}
    private volatile long first=-1,encodedBytes;
    interface Segment { FileDescriptor next(int number,long us)throws Exception; }
    Segment segments;
    private MediaFormat streamFormat;
    private int angle,part=1;
    private long partStart,partBytes;
    private void rollover(long timestamp)throws Exception{
        mux.stop();
        mux.release();
        mux=null;
        track=-1;
        mux=new TakeMux(segments.next(++part,timestamp),false);
        mux.setOrientationHint(angle);
        track=mux.addTrack(streamFormat);
        if(audio!=null)audio.reattach(mux,audioKbps,timestamp);
        mux.start();
        partBytes=0;
        partStart=timestamp;
    }
    int measuredMbps(){return first>=0 && last>first?(int)Math.round(encodedBytes*8000.0/(last-first)):0;}
    static int[] qualityModes(int w,int h,int fps){
        String name=supported(w,h,fps);
        if(name==null)return new int[]{1};
        for(MediaCodecInfo c:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos())if(c.getName().equals(name)){
            MediaCodecInfo.EncoderCapabilities caps=c.getCapabilitiesForType("video/hevc").getEncoderCapabilities();
            return java.util.stream.IntStream.of(1,2,0).filter(caps::isBitrateModeSupported).toArray();
        }
        return new int[]{1};
    }
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    float[] lensMatrix;
    private final float[] calibrated=new float[9];
    private final float[] matrix=new float[9];
    private final int[] black=new int[4];
    private int white,cfa;
    private GpuPreview monitor;
    private int monitorBuffer,outputBuffer;
    // Keep readback one dispatch behind the sensor. Never map a buffer still bound
    // for the next dispatch, including the small preview buffer.
    private int spareOutput,spareMonitor,transferBuffer;
    private ExecutorService feeder;
    private Future<?> transferJob;
    private long queuedTimestamp,monitorFence;
    private int allocateOutput(int size){
        int[] id=new int[1];
        glGenBuffers(1,id,0);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,id[0]);
        glBufferData(GL_SHADER_STORAGE_BUFFER,size,null,GL_STREAM_READ);
        return id[0];
    }
    void monitor(GpuPreview view){monitor=view;view.fromRaw=true;}
    private long idleEpoch=-1;
    void monitorIdle(GpuPreview view,long epoch,boolean baked){
        synchronized(view){
            if(view.idleEpoch!=epoch)return;
            idleEpoch=epoch;
            monitor(view);
            view.baked=baked;
        }
    }
    private static final java.util.LinkedHashMap<String,byte[]> binaries=new java.util.LinkedHashMap<>();
    private void loadProgram(String source)throws IOException{
        String key=glGetString(GL_RENDERER)+"/"+glGetString(GL_VERSION)+"/"+source;
        int[] status=new int[1];
        byte[] cached;
        synchronized(binaries){cached=binaries.get(key);}
        if(cached!=null){
            java.nio.ByteBuffer data=java.nio.ByteBuffer.allocateDirect(cached.length).put(cached);
            data.flip();
            int format=data.getInt();
            glProgramBinary(program,format,data.slice(),data.remaining());
            glGetProgramiv(program,GL_LINK_STATUS,status,0);
            if(glGetError()==GL_NO_ERROR && status[0]!=0)return;
            synchronized(binaries){binaries.remove(key);}
            glDeleteProgram(program);program=glCreateProgram();
        }
        glGetIntegerv(GL_NUM_PROGRAM_BINARY_FORMATS,status,0);
        boolean cache=status[0]>0;
        if(cache)glProgramParameteri(program,GL_PROGRAM_BINARY_RETRIEVABLE_HINT,GL_TRUE);
        int id=shader(GL_COMPUTE_SHADER,source);
        glAttachShader(program,id);glLinkProgram(program);glDeleteShader(id);
        glGetProgramiv(program,GL_LINK_STATUS,status,0);
        require(status[0]!=0,glGetProgramInfoLog(program));
        if(!cache)return;
        glGetProgramiv(program,GL_PROGRAM_BINARY_LENGTH,status,0);
        int length=status[0];
        if(length<=0 || length>1048576)return;
        java.nio.ByteBuffer data=java.nio.ByteBuffer.allocateDirect(length);
        int[] format=new int[1];
        glGetProgramBinary(program,length,status,0,format,0,data);
        if(glGetError()!=GL_NO_ERROR || status[0]!=length)return;
        byte[] bytes=java.nio.ByteBuffer.allocate(length+4).putInt(format[0]).put(data).array();
        synchronized(binaries){
            binaries.put(key,bytes);
            if(binaries.size()>6)binaries.remove(binaries.keySet().iterator().next());
        }
    }
    private boolean monitorReady,monitorFp,wantFp;
    private long nextPreviewNs;
    volatile boolean thermalLimit;
    private int cadence=1;
    private long recoverAfter;
    private void updateMonitor(){
        if(!monitorReady)return;
        if(monitor==null || jobs.size()>=2 || !monitor.visibleForMonitor() || !monitor.frameFree.compareAndSet(true,false))return;
        if(monitor.offerGpu(monitorBuffer,width/4,height/4,idleEpoch,monitorFp))return;
        if(monitorFp){monitor.frameFree.set(true);return;}
        int n=(width/4)*(height/4)*4;
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,monitorBuffer);
        java.nio.ByteBuffer pixels=(java.nio.ByteBuffer)glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,n,GL_MAP_READ_BIT);
        try{
            if(pixels!=null)monitor.acceptRgb(pixels,width/4,height/4,idleEpoch);
            else monitor.frameFree.set(true);
        }finally{
            if(pixels!=null)glUnmapBuffer(GL_SHADER_STORAGE_BUFFER);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,outputBuffer);
        }
    }
    private int transfer;
    private int bakedSpace=-1;
    private float greenScale;
    static String supported(int w,int h,int fps){return supported(w,h,fps,0);}
    static String supported(int w,int h,int fps,int mbps){
        return outputCodec(w/2,h/2,fps,mbps);
    }
    static String outputCodec(int w,int h,int fps,int mbps){
        for(MediaCodecInfo c:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!c.isEncoder() || !c.isHardwareAccelerated() || !java.util.Arrays.asList(c.getSupportedTypes()).contains("video/hevc"))continue;
            MediaCodecInfo.CodecCapabilities caps=c.getCapabilitiesForType("video/hevc");
            // Some Qualcomm codecs omit P010 from colorFormats but accept it
            // in byte-buffer mode. Validate the negotiated format in start().
            if(caps.getVideoCapabilities().areSizeAndRateSupported(w,h,fps)
                && (mbps==0 || caps.getVideoCapabilities().getBitrateRange().contains(mbps*1000000))
                && java.util.Arrays.stream(caps.profileLevels).anyMatch(p->p.profile==MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10))return c.getName();
        }
        return null;
    }
    private static void require(boolean ok,String message){
        if(!ok)throw new IllegalStateException(message);
    }
    private static final String FRAG="#version 310 es\n"+
        "layout(local_size_x=8,local_size_y=8) in;layout(std430,binding=0) writeonly buffer Output{uint dst[];};layout(std430,binding=1) writeonly buffer Monitor{uint monitorPixels[];};"+
        "precision highp float;precision highp int;uniform highp usampler2D mosaic,prior;uniform float temporal,cropZoom;uniform vec3 correction,scanDelta;uniform highp sampler3D bakedLut;uniform int bake;uniform float lutAmount,lutSize;uniform vec3 lutMin,lutMax;"+
        "uniform highp sampler2D shading;uniform int hasMap,recover,writePreview,fpPreview;uniform vec4 noiseControl;uniform float sharpen,noiseMix;uniform mat3 destination;uniform float exposureScale;uniform vec4 pedestal,gain;uniform float white;uniform mat3 ccm;uniform int nativeCrop,cfa,hdr,rec709,out709,outCurve,height,width,stride,rows;"+
        "float log3(float x){return (x<.01125?95.+x*(171.21029469-95.)/.01125:420.+261.5*log((x+.01)/.19)/log(10.))/1023.;}"+
        "float hlg(float x){return x<=1./12.?sqrt(3.*x):.17883277*log(12.*x-.28466892)+.55991073;}"+
        "float pq(float x){float y=pow(clamp(x*.1,0.,1.),2610./16384.);return pow((3424./4096.+2413./128.*y)/(1.+2392./128.*y),2523./32.);}"+
        "float rec(float x){return x<.018?4.5*x:1.099*pow(x,.45)-.099;}"+
        "float curve(float x){if(hdr==1)return hlg(x);if(hdr==2)return pq(x);if(hdr==3)return rec(x);if(hdr==4)return x;"+
        // EI800 https://www.arri.com/resource/blob/31918/66f56e6abb6e5b6553929edf9aa7483e/2017-03-alexa-logc-curve-in-vfx-data.pdf
        "if(hdr==5)return x>.010591?.247190*log(5.555556*x+.052272)/log(10.)+.385537:5.367655*x+.092809;"+
        // Apple Log Profile https://developer.apple.com/download/all/?q=Apple%20Log%20Profile
        "if(hdr==6)return x>=.01?.08550479*log2(x+.00964052)+.69336945:47.28711236*(x+.05641088)*(x+.05641088);"+
        // https://docs.acescentral.com/encodings/acescct/
        "if(hdr==7)return x<=.0078125?10.5402377416545*x+.0729055341958355:(log2(x)+9.72)/17.52;"+
        // https://documents.blackmagicdesign.com/InformationNotes/DaVinci_Resolve_17_Wide_Gamut_Intermediate.pdf
        // ARRI LogC4 eq. 2 (nonnegative scene linear) and AWG4 matrix below
        // https://www.arri.com/resource/blob/278790/f3318e8c9c65617d8c5ca3f8b3e32051/2023-05-arri-logc4-specification-data.pdf
        "if(hdr==9)return (95.+928.*(log2(x*(262128./117.45)+64.)-6.)/14.)/1023.;"+
        "if(hdr==10)return x<=.0031308?12.92*x:1.055*pow(x,1./2.4)-.055;"+
        "if(hdr==11)return pow(x,1./2.2);if(hdr==12)return pow(x,1./2.4);"+
        // Formula and primary references in COLOR.md. Inputs are nonnegative scene reflectance.
        "if(hdr==13)return x<.01?5.6*x+.125:.241514*log(x+.00873)/log(10.)+.598206;"+
        "if(hdr==14)return .224282*log(155.975327*(x+.01)+1.)/log(10.);"+
        "if(hdr==15)return x<.00089?8.735631*x+.092864:.344676*log(.555556*x+.009468)/log(10.)+.790453;"+
        "if(hdr==16)return x<.000889?8.799461*x+.092864:.245281*log(5.555556*x+.064829)/log(10.)+.384316;"+
        "float y=x/.9;"+
        "if(hdr==17)return (64.+876.*(.24136077*log(1.+87.09937546*y)/log(10.)+.092864125))/1023.;"+
        "if(hdr==18)return y<.014?1.9754798*y+.12512219:.36726845*log(1.+14.98325*y)/log(10.)+.12240537;"+
        "if(hdr==19)return x<.005?8.2836059324*x+.0924657534:.08692876065*log(x+.00549407243)+.5300133392;"+
        // https://docs.acescentral.com/encodings/acescc/ · MP4 clamps the signed toe.
        "if(hdr==21)return (log2(x<1./32768.?1./65536.+.5*x:x)+9.72)/17.52;"+
        // Same code values and sources as core/src/transfer.rs, IDs 22 and 23.
        "if(hdr==22){float black=pow(10.,-590./300.);return (685.+300.*log(black+x*(1.-black))/log(10.))/1023.;}"+
        "if(hdr==23)return (64.+876.*(.432699*log(155.*y/219.+.037584)/log(10.)+.646596))/1023.;"+
        "if(hdr==20)return pow(x,1./2.6);"+
        "if(hdr==8)return x<=.00262409?10.44426855*x:(log2(x+.0075)+7.)*.07329248;return log3(x);}"+
        "uniform highp sampler2D curveMap;uniform int tableEnd;"+
        "float lookupCurve(float x){if(tableEnd==0 || x>16.)return curve(x);"+
        "float u=sqrt(sqrt(max(x,0.)/16.))*float(tableEnd);int i=min(int(u),tableEnd-1);"+
        "return mix(texelFetch(curveMap,ivec2(i%256,i/256),0).r,texelFetch(curveMap,ivec2((i+1)%256,(i+1)/256),0).r,u-float(i));}"+
        // Interpolate the four Bayer planes separately, preserving black levels and CFA phase.
        "float site(ivec2 p){ivec2 hi=textureSize(mosaic,0)-1;p=clamp(p,p&ivec2(1),hi-((hi-p)&ivec2(1)));float v=float(texelFetch(mosaic,p,0).r);if(temporal>0.){float last=float(texelFetch(prior,p,0).r);float delta=abs(last-v)/white;v=mix(v,last,temporal*(1.-smoothstep(.003,.022,delta))*(1.-step(.96*white,max(v,last))));}return v;}"+
        // A 2x2 output group shares one 4x4 CFA footprint. Gather each site only once.
        "float rawAt(ivec2 p){float a=site(p);if(noiseMix>0.){"+
        "vec4 d=vec4(site(p+ivec2(2,0)),site(p-ivec2(2,0)),site(p+ivec2(0,2)),site(p-ivec2(0,2)))-a;"+
        "float threshold=white*noiseControl.w;vec4 weight=1.-smoothstep(vec4(.006*threshold),vec4(.04*threshold),abs(d));"+
        "if(a<.97*white)a+=noiseMix*mix(noiseControl.z,1.,smoothstep(.08,.45,a/white))*(((p.x&1)^((p.y&1)<<1)^cfa)==0 || ((p.x&1)^((p.y&1)<<1)^cfa)==3?noiseControl.y:noiseControl.x)*dot(d,weight)/(1.+dot(weight,vec4(1.)));}return a;}"+
        "vec4 cell(ivec2 p){return vec4(rawAt(p),rawAt(p+ivec2(1,0)),rawAt(p+ivec2(0,1)),rawAt(p+ivec2(1,1)));}"+
        "vec4 lineAt(ivec2 p){return vec4(rawAt(p-ivec2(1,0)),rawAt(p),rawAt(p+ivec2(1,0)),rawAt(p+ivec2(2,0)));}"+
        "vec4 leftPair(vec4 x,vec4 y){return vec4(x.y,(x.x+x.z)*.5,y.y,(y.x+y.z)*.5);}"+
        "vec4 rightPair(vec4 x,vec4 y){return vec4((x.y+x.w)*.5,x.z,(y.y+y.w)*.5,y.z);}"+
        "float sensorFlag;vec3 develop(ivec2 p,vec4 t){"+
        "t=max(t-pedestal,vec4(0.))/(white-pedestal);"+
        "sensorFlag=max(sensorFlag,step(.98,max(max(t.x,t.y),max(t.z,t.w))));vec4 b=vec4(t[cfa],t[cfa^1],t[cfa^2],t[cfa^3])*gain;"+
        "if(hasMap==1){vec2 size=vec2(textureSize(shading,0));vec4 m=texture(shading,(vec2(p)/vec2(textureSize(mosaic,0))*(size-1.)+.5)/size);b*=cfa<2?m:m.xzyw;}"+
        "if(recover==0){b=min(b,vec4(min(min(gain.x,gain.y),min(gain.z,gain.w))));}else{"+
        "vec4 clipped=smoothstep(vec4(.98),vec4(1.),vec4(t[cfa],t[cfa^1],t[cfa^2],t[cfa^3]));"+
        "float confidence=max(max(clipped.x,clipped.y),max(clipped.z,clipped.w));"+
        "if(confidence>0.){float peak=max(max(b.x,b.w),max(b.y,b.z));vec4 estimate=vec4(peak);"+
        "if(recover==3){vec4 sum=vec4(0.);float n=0.;ivec2 base=p-(p&ivec2(1));"+
        "for(int k=0;k<4;k++){ivec2 delta=k==0?ivec2(-2,0):k==1?ivec2(2,0):k==2?ivec2(0,-2):ivec2(0,2);"+
        "vec4 u=max(cell(base+delta)-pedestal,vec4(0.))/(white-pedestal);if(all(lessThan(u,vec4(.975)))){sum+=vec4(u[cfa],u[cfa^1],u[cfa^2],u[cfa^3])*gain;n+=1.;}}"+
        "vec4 valid=1.-clipped;float support=dot(sum,valid);if(support>.01){vec4 projected=sum*dot(b,valid)/support;estimate=mix(estimate,max(b,min(projected,vec4(4.*peak))),n*.25);}}"+
        "b=mix(b,estimate,recover==1?vec4(confidence):clipped);}}"+
        "vec3 rgb=ccm*vec3(b.x,.5*(b.y+b.z),b.w);"+
        "vec3 v=max(destination*rgb*exposureScale,vec3(0.));" +
        "vec3 result=clamp(vec3(lookupCurve(v.r),lookupCurve(v.g),lookupCurve(v.b)),0.,1.);if(bake==1){vec3 coord=(clamp((result-lutMin)/(lutMax-lutMin),0.,1.)*(lutSize-1.)+.5)/lutSize;result=mix(result,texture(bakedLut,coord).rgb,lutAmount);}return result;}"+
        "vec4 planeAt(vec2 u){ivec2 l=2*ivec2(floor(u));vec2 f=fract(u);return mix(mix(cell(l),cell(l+ivec2(2,0)),f.x),mix(cell(l+ivec2(0,2)),cell(l+ivec2(2)),f.x),f.y);}"+
        "vec4 cubic(float t){float s=t*t,v=t*s;return vec4(-.5*t+s-.5*v,1.-2.5*s+1.5*v,.5*t+2.*s-1.5*v,-.5*s+.5*v);}"+
        "vec4 rawCell(ivec2 xy,out ivec2 p){p=xy*2;if(nativeCrop==2 || cropZoom>1.){"+
        "vec2 cells=vec2(textureSize(mosaic,0)/2),dest=vec2(width,height);float scale=min(cells.x/dest.x,cells.y/dest.y);"+
        "if(nativeCrop==1)scale=.5;vec2 rel=(vec2(xy)+.5-dest*.5)*scale;vec2 halfSize=dest*.5*scale;"+
        "vec3 shift=correction+scanDelta*(rel.y/cells.y);vec2 extra=(vec2(-rel.y,rel.x)*shift.z+.5*shift.xy);"+
        "vec2 room=halfSize*(1.-1./cropZoom);vec2 uv=cells*.5+rel/cropZoom+clamp(extra,-room,room)-.5;"+
        "ivec2 lo=2*ivec2(floor(uv));p=2*ivec2(floor(uv+.5));"+
        "if(QUALITY==1 && scale>cropZoom){float d=.25*scale/cropZoom;return .25*(planeAt(uv+vec2(d,d))+planeAt(uv-vec2(d,d))+planeAt(uv+vec2(d,-d))+planeAt(uv+vec2(-d,d)));}"+
        "if(QUALITY==2){vec4 a=cubic(fract(uv.x)),b=cubic(fract(uv.y)),sum=vec4(0.);"+
        "for(int y=0;y<4;y++)for(int x=0;x<4;x++)sum+=a[x]*b[y]*cell(lo+2*ivec2(x-1,y-1));return clamp(sum,vec4(0.),vec4(white));}"+
        "return planeAt(uv);}return cell(p);}"+
        "uint pack10(vec2 x){uvec2 u=uvec2(clamp(round(x),0.,1023.));return (u.x<<6)|(u.y<<22);}"+
        "float lum(vec3 c){return dot(c,out709==1?vec3(.2126,.7152,.0722):vec3(.2627,.678,.0593));}"+
        "void main(){ivec2 q=ivec2(gl_GlobalInvocationID.xy)*2;if(q.x>=width||q.y>=height)return;"+
        "sensorFlag=0.;vec3 a,b,c,d;if(nativeCrop==1 && cropZoom<=1.){ivec2 p=q+(textureSize(mosaic,0)-ivec2(width,height))/2;"+
        "vec4 r0=lineAt(p-ivec2(0,1)),r1=lineAt(p),r2=lineAt(p+ivec2(0,1)),r3=lineAt(p+ivec2(0,2));"+
        "vec4 odd=(r0+r2)*.5,even=(r1+r3)*.5;"+
        "a=develop(p,leftPair(r1,odd));b=develop(p+ivec2(1,0),rightPair(r1,odd));"+
        "c=develop(p+ivec2(0,1),leftPair(even,r2));d=develop(p+ivec2(1,1),rightPair(even,r2));}"+
        "else{ivec2 p0,p1,p2,p3;vec4 x=rawCell(q,p0),y=rawCell(q+ivec2(1,0),p1),z=rawCell(q+ivec2(0,1),p2),w=rawCell(q+ivec2(1,1),p3);"+
        "a=develop(p0,x);b=develop(p1,y);c=develop(p2,z);d=develop(p3,w);}"+
        "if(sharpen>0.){vec3 avg=(a+b+c+d)*.25;vec3 k=vec3(.2126,.7152,.0722)*sharpen;a+=dot(a-avg,k);b+=dot(b-avg,k);c+=dot(c-avg,k);d+=dot(d-avg,k);}"+
        "if(writePreview==1 && (q.x%4)==0 && (q.y%4)==0 && q.x/4<width/4 && q.y/4<height/4){int pos=(q.y/4)*(width/4)+q.x/4;if(fpPreview==1){monitorPixels[2*pos]=packHalf2x16(a.rg);monitorPixels[2*pos+1]=packHalf2x16(vec2(a.b,sensorFlag));}else monitorPixels[pos]=packUnorm4x8(vec4(a,sensorFlag));}"+
        "vec3 m=.25*(a+b+c+d);vec2 uv=(m.br-lum(m))/(out709==1?vec2(1.8556,1.5748):vec2(1.8814,1.4746));"+
        "int offset=q.y*(stride/2)+q.x/2;float scale=(outCurve>0&&outCurve<4)?876.:1023.;float low=(outCurve>0&&outCurve<4)?64.:0.;"+
        "dst[offset]=pack10(low+scale*vec2(lum(a),lum(b)));dst[offset+stride/2]=pack10(low+scale*vec2(lum(c),lum(d)));"+
        "dst[rows*stride/2+(q.y/2)*(stride/2)+q.x/2]=pack10(512.+uv*((outCurve>0&&outCurve<4)?896.:1023.));}";
    boolean allowShared;
    private static final java.util.Map<String,Boolean> verified=new java.util.concurrent.ConcurrentHashMap<>();
    private void verifyInput()throws Exception{
        // Validate the actual gralloc format before opening the camera session.
        // Consume a synthetic frame and EOS on a disposable codec, never the take.
        shared.probe(display);
        // The surface consumer acquires asynchronously. Give it a chance to acquire
        // the first frame before EOS, even if the encoder buffers its first IDR.
        long start=android.os.SystemClock.elapsedRealtime(),deadline=start+1800;
        boolean sentEnd=false;
        boolean main10=false;
        MediaFormat format=null;
        byte[] accessUnit=null;
        MediaCodec.BufferInfo sample=new MediaCodec.BufferInfo();
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            if(!sentEnd && (accessUnit!=null || android.os.SystemClock.elapsedRealtime()-start>=350)){
                codec.signalEndOfInputStream();
                sentEnd=true;
            }
            int index=codec.dequeueOutputBuffer(sample,10000);
            if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                format=codec.getOutputFormat();
                int profile=format.getInteger(MediaFormat.KEY_PROFILE,-1);
                main10=profile==2 || profile==4096 || profile==8192;
                if(transfer==1 || transfer==2)require(format.getInteger(MediaFormat.KEY_COLOR_TRANSFER,0)==
                    (transfer==1?MediaFormat.COLOR_TRANSFER_HLG:MediaFormat.COLOR_TRANSFER_ST2084),"Probe HDR transfer rejected");
            }else if(index>=0){
                if(accessUnit==null && sample.size>0 && (sample.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0 && (sample.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                    accessUnit=new byte[sample.size];
                    codec.getOutputBuffer(index).get(accessUnit);
                }
                codec.releaseOutputBuffer(index,false);
                if((sample.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
            }
        }
        require(main10 && accessUnit!=null,"Hardware buffer probe Main10="+main10+" encoded="+(accessUnit!=null));
        SharedInput.validate(format,accessUnit,width,height);
    }
    private SharedInput shared;
    private int shader(int kind,String source){
        int id=glCreateShader(kind);
        glShaderSource(id,source);glCompileShader(id);
        int[] ok=new int[1];glGetShaderiv(id,GL_COMPILE_STATUS,ok,0);
        require(ok[0]!=0,glGetShaderInfoLog(id));return id;
    }
    private int loc(String name){return glGetUniformLocation(program,name);}
    static int outputWidth(int height,int sensorWidth){
        return height==1?sensorWidth:height==720?1280:height==1080?1920:height>0?3840:sensorWidth/2;
    }
    // Setting 71 uses 0 for half sensor and 1 for native, avoiding collisions with UHD crops.
    static int outputHeight(int choice,int sensorHeight){
        return choice==1?sensorHeight:choice==0?sensorHeight/2:choice;
    }
    int denoise,qualityMode;
    private float greenNoise=1,rbNoise=1,shadowNoise=1,edgeLimit=1;
    int directHeight,keyFrames,gamut,stops,sharpness,shadingTexture;
    int recover;
    private float[] shadingData;
    private java.nio.FloatBuffer shadingBuffer;
    private int mapCols,mapRows;
    private void updateShading(TotalCaptureResult result){
        android.hardware.camera2.params.LensShadingMap map=result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
        glUniform1i(loc("hasMap"),map==null?0:1);
        if(map==null)return;
        boolean resize=mapCols!=map.getColumnCount() || mapRows!=map.getRowCount();
        if(resize){
            mapCols=map.getColumnCount();mapRows=map.getRowCount();
            shadingData=new float[map.getGainFactorCount()];
            shadingBuffer=java.nio.ByteBuffer.allocateDirect(shadingData.length*4)
                .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
        }
        map.copyGainFactors(shadingData,0);
        if(shadingTexture==0){
            int[] ids=new int[1];
            glGenTextures(1,ids,0);
            shadingTexture=ids[0];
        }
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D,shadingTexture);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
        shadingBuffer.clear();shadingBuffer.put(shadingData).flip();
        glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
        if(resize)glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA16F,mapCols,mapRows,0,GL_RGBA,GL_FLOAT,shadingBuffer);
        else glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mapCols,mapRows,GL_RGBA,GL_FLOAT,shadingBuffer);
        glActiveTexture(GL_TEXTURE0);
    }
    // Column-major linear 709 transforms from the primaries. AP1 uses D60 adaptation.
    // https://pro.sony/ue_US/technology/s-log https://docs.acescentral.com/encodings/acescg/
    // AWG3 and DWG use the ARRI and Blackmagic references above.
    static final float[][] GAMUTS={
        {.627404f,.069097f,.016391f,.329283f,.919540f,.088013f,.043313f,.011362f,.895595f},
        {1,0,0,0,1,0,0,0,1},
        {.64568f,.08753f,.03696f,.25911f,.75970f,.12928f,.09521f,.15277f,.83376f},
        {.631321f,.036820f,.017370f,.270801f,.793037f,.148789f,.097878f,.170143f,.833841f},
        {.613097f,.070194f,.020616f,.339523f,.916354f,.109570f,.04738f,.013452f,.869814f},
        {.56277f,.07775f,.06467f,.32352f,.74958f,.19199f,.11371f,.17267f,.74334f},
        // Column-major linear BT.709 to AWG4, Display P3 D65 and Adobe RGB (1998).
        {.56583654f,.08862564f,.01775004f,.340331f,.80934685f,.10944762f,.09383246f,.10202753f,.87280234f},
        {.82246197f,.0331942f,.01708263f,.17753803f,.9668058f,.07239744f,0,0,.91051993f},
        {.71512561f,0,0,.28487439f,1,.0411619f,0,0,.9588381f},
        // Sony S-Gamut3 · linear BT.709 to D65 destination, column major
        {0.566049080f,0.076961379f,0.022350913f,0.342763087f,0.799054500f,0.108612051f,0.091187833f,0.123984121f,0.869037036f},
        // Panasonic V-Gamut · linear BT.709 to D65 destination, column major
        {0.585196147f,0.078588567f,0.022794238f,0.322641622f,0.819627115f,0.114217024f,0.092162231f,0.101784318f,0.862988738f},
        // REDWideGamutRGB · linear BT.709 to D65 destination, column major
        {0.541946184f,0.076989330f,0.058872335f,0.360148160f,0.767968312f,0.273494657f,0.097905656f,0.155042358f,0.667633009f},
        // Canon Cinema Gamut · linear BT.709 to D65 destination, column major
        {0.556157483f,0.082413253f,0.033104472f,0.329174608f,0.757469786f,0.225811960f,0.114667909f,0.160116960f,0.741083568f},
        // Blackmagic Wide Gamut · linear BT.709 to D65 destination, column major
        {0.654903576f,0.048887847f,0.035554473f,0.268679747f,0.791984738f,0.162392376f,0.076416677f,0.159127415f,0.802053151f}
    };
    int tableSize;
    private MotionCrop motion;
    private GpuPreview displayView;
    private int pan,horizon,priority,orientation,history,previousIso;
    private boolean stabilize,rolling,strictShared;
    private float smoothing,strength,margin,near,breathing,focalScale,temporal,previousZoom;
    private float exposureGain=1;
    private long previousFrame,previousExposure;
    private final float[] movement=new float[6];
    void processing(Controls controls,MotionCrop crop,GpuPreview view){
        motion=crop;displayView=view;fragments=controls.prefs.getBoolean("fragments",false);
        qualityMode=controls.prefs.getInt("samplingQuality",0);
        greenNoise=controls.prefs.getInt("nr.green",100)*.01f;
        rbNoise=controls.prefs.getInt("nr.rb",100)*.01f;
        shadowNoise=controls.prefs.getInt("nr.shadow",100)*.01f;
        edgeLimit=controls.prefs.getInt("nr.edge",100)*.01f;
        wantFp=controls.get(103)==1;
        tableSize=controls.get(89);stabilize=controls.get(90)==1;
        strength=controls.get(91)*.01f;margin=stabilize?controls.get(92)*.01f:0;
        smoothing=controls.get(93)*.001f;pan=controls.get(94);rolling=controls.get(95)==1;
        temporal=controls.get(96)*.01f;
        exposureGain=controls.get(97)/800f*controls.get(98)/18f;
        breathing=controls.get(99)*.01f;horizon=controls.get(100);
        priority=controls.get(101);strictShared=controls.get(102)==2;
    }
    private void motionUniforms(TotalCaptureResult meta,long ts){
        if(motion==null)return;
        Long exposure=meta.get(CaptureResult.SENSOR_EXPOSURE_TIME),skew=meta.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW);
        Integer gain=meta.get(CaptureResult.SENSOR_SENSITIVITY);
        Float focus=meta.get(CaptureResult.LENS_FOCUS_DISTANCE),mm=meta.get(CaptureResult.LENS_FOCAL_LENGTH);
        float zoom=motion.zoom/(1-margin);
        if(near>0 && focus!=null)zoom*=1+breathing*Math.max(0,Math.min(1,focus/near));
        displayView.logCrop=zoom;
        long ns=exposure==null?0:exposure;
        if(stabilize){
            long scan=skew==null || skew<0 || skew>100000000L?0:skew;
            motion.sample(ts+ns/2+scan/2,smoothing,pan,movement);
            float focal=mm==null?width:mm*focalScale;
            float roll=displayView.bubble || displayView.tilt==90?0:(float)Math.toRadians(displayView.tilt)*(horizon==2?1:horizon==1?.35f:0);
            for(int i=0;i<2;i++){
                float x=movement[i*3],y=movement[i*3+1];
                float u=orientation==90?x:orientation==270?-x:orientation==180?-y:y;
                float v=orientation==90?-y:orientation==270?y:orientation==180?-x:x;
                float scale=i==0?strength:rolling?scan*1e-9f:0;
                glUniform3f(loc(i==0?"correction":"scanDelta"),u*focal*scale,-v*focal*scale,movement[i*3+2]*scale+(i==0?roll:0));
            }
        }
        glUniform1f(loc("cropZoom"),zoom);
        if(history!=0){
            int iso=gain==null?0:gain;
            boolean stable=previousFrame>0 && ts>previousFrame && ts-previousFrame<1500000000L/rate &&
                iso==previousIso && ns==previousExposure && zoom==previousZoom && jobs.size()<2
                && (!stabilize || Math.abs(movement[3])+Math.abs(movement[4])+Math.abs(movement[5])<.15f);
            glUniform1f(loc("temporal"),stable?temporal:0);
            int old=texture;texture=history;history=old;
            glActiveTexture(GL_TEXTURE4);glBindTexture(GL_TEXTURE_2D,history);
            glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,texture);
            previousFrame=ts;previousIso=iso;previousExposure=ns;previousZoom=zoom;
        }
    }
    private static native boolean curveTable(int curve,java.nio.ByteBuffer buffer);
    private void installCurve(int curve){
        glUniform1i(loc("curveMap"),5);
        glUniform1i(loc("tableEnd"),0);
        if(tableSize==0)return;
        java.nio.ByteBuffer points=java.nio.ByteBuffer.allocateDirect(tableSize*4);
        if(!curveTable(curve,points))return;
        int[] id=new int[1];glGenTextures(1,id,0);
        glActiveTexture(GL_TEXTURE5);glBindTexture(GL_TEXTURE_2D,id[0]);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
        glTexImage2D(GL_TEXTURE_2D,0,GL_R32F,256,tableSize/256,0,GL_RED,GL_FLOAT,points);
        if(glGetError()==GL_NO_ERROR)glUniform1i(loc("tableEnd"),tableSize-1);
        else Log.w("TurtleCam","Curve texture rejected, using analytic transfer");
        glActiveTexture(GL_TEXTURE0);
    }
    void start(FileDescriptor fd,CameraCharacteristics c,int w,int h,int fps,int mbps,int curve,int rotation,boolean rec709,int tint,int bitrateMode,int quality,int baked)throws Exception{
        bakedSpace=baked;
        int tag=bakedSpace<0?curve:bakedSpace;
        transfer=tag;rate=fps;greenScale=1-tint*.01f;
        cfa=c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        require(cfa>=0 && cfa<=3 && w%4==0 && h%4==0,"Unsupported Bayer layout");
        white=c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
        c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN).copyTo(black,0);
        boolean previewOnly=fd==null;
        String name="Preview";
        MediaFormat f=null;
        if(!previewOnly){
            f=MediaFormat.createVideoFormat("video/hevc",outputWidth(directHeight,w),outputHeight(directHeight,h));
            f.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010);
            f.setInteger(MediaFormat.KEY_COLOR_STANDARD,(bakedSpace<0?rec709:bakedSpace==3)?MediaFormat.COLOR_STANDARD_BT709:MediaFormat.COLOR_STANDARD_BT2020);
            f.setInteger(MediaFormat.KEY_COLOR_RANGE,tag>0 && tag<4?MediaFormat.COLOR_RANGE_LIMITED:MediaFormat.COLOR_RANGE_FULL);
            f.setInteger(MediaFormat.KEY_COLOR_TRANSFER,tag==1?MediaFormat.COLOR_TRANSFER_HLG:tag==2?MediaFormat.COLOR_TRANSFER_ST2084:tag==4?MediaFormat.COLOR_TRANSFER_LINEAR:MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
            f.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
            f.setInteger(MediaFormat.KEY_PRIORITY,0);
            f.setFloat(MediaFormat.KEY_OPERATING_RATE,(float)fps);
            if(bitrateMode!=0)f.setInteger(MediaFormat.KEY_BIT_RATE,mbps*1000000);
            f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,keyFrames==0?1f:keyFrames/(float)fps);
            name=outputCodec(outputWidth(directHeight,w),outputHeight(directHeight,h),fps,bitrateMode==0?0:mbps);
            require(name!=null,"No Main10 P010 encoder");
            codec=MediaCodec.createByCodecName(name);
            MediaCodecInfo.EncoderCapabilities rateControl=codec.getCodecInfo().getCapabilitiesForType("video/hevc").getEncoderCapabilities();
            require(rateControl.isBitrateModeSupported(bitrateMode),"Requested bitrate mode unavailable");
            f.setInteger(MediaFormat.KEY_BITRATE_MODE,bitrateMode);
            if(bitrateMode==MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ){
                android.util.Range<Integer> range=rateControl.getQualityRange();
                f.setInteger(MediaFormat.KEY_QUALITY,range.getLower()+(range.getUpper()-range.getLower())*quality/2);
            }

            mux=new TakeMux(fd,fragments);
            angle=rotation;
            mux.setOrientationHint(rotation);
        }
        display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        int[] tmp=new int[2];
        require(eglInitialize(display,tmp,0,tmp,1),"EGL init");
        EGLConfig[] config=new EGLConfig[1];
        int[] attrs={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,64,EGL_NONE};
        require(eglChooseConfig(display,attrs,0,config,0,1,tmp,0)&&tmp[0]>0,"No compute context");
        context=eglCreateContext(display,config[0],EGL_NO_CONTEXT,new int[]{EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},0);
        window=eglCreatePbufferSurface(display,config[0],new int[]{EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE},0);
        require(eglMakeCurrent(display,window,window,context),"Compute EGL unavailable");
        width=outputWidth(directHeight,w);height=outputHeight(directHeight,h);
        String pathKey=name+"."+width+"."+height+"."+tag+"."+rec709+"."+fps;
        String extensions=glGetString(GL_EXTENSIONS);
        boolean gpuInput=extensions!=null && extensions.contains("GL_EXT_YUV_target")
            && eglQueryString(display,EGL_EXTENSIONS).contains("EGL_ANDROID_native_fence_sync");
        if(!gpuInput)Log.i("TurtleCam","Using portable P010 path on "+glGetString(GL_RENDERER));
        if(!previewOnly && gpuInput && allowShared && !Boolean.FALSE.equals(verified.get(pathKey))){
            try{
                for(;;){
                    codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                    shared=new SharedInput(codec.createInputSurface(),width,height);
                    codec.start();
                    shared.prepare(tag,bakedSpace<0?rec709:bakedSpace==3,name.startsWith("c2.qti."));
                    if(Boolean.TRUE.equals(verified.get(pathKey)))break;
                    verifyInput();
                    shared.close();shared=null;
                    codec.release();
                    codec=MediaCodec.createByCodecName(name);
                    verified.put(pathKey,true);
                }
            }catch(Exception | LinkageError unavailable){
                Log.w("TurtleCam","Shared input unavailable, using P010",unavailable);
                verified.put(pathKey,false);
                if(shared!=null)shared.close();
                shared=null;
                codec.release();
                codec=MediaCodec.createByCodecName(name);
                glBindFramebuffer(GL_FRAMEBUFFER,0);glActiveTexture(GL_TEXTURE0);
                while(glGetError()!=GL_NO_ERROR){}
            }
        }
        if(!previewOnly && strictShared && shared==null)throw new IOException("Shared P010 unavailable · choose Auto or Portable");
        if(!previewOnly && shared==null){
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010);
            codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
        }
        program=glCreateProgram();
        // Fix take-invariant branches at compile time. Uniform-only switching across
        // all 21 curves leaves some mobile drivers with a very large inner loop.
        int sampling=directHeight==720 || directHeight==1080?2:directHeight>0?1:0;
        String source=FRAG.replace("QUALITY",Integer.toString(qualityMode)).replace("nativeCrop==",sampling+"==")
            .replace("noiseMix>0.",denoise==0?"false":"true")
            .replace("sharpen>0.",sharpness==0?"false":"true")
            .replace("recover==",recover+"==")
            .replace("bake==1",bakedSpace<0?"false":"true")
            .replace("t[cfa", "t["+cfa);
        if(allowShared || directHeight!=0)source=source.replace("hdr==",curve+"==");
        if(temporal==0)source=source.replace("temporal>0.","false");
        if(sampling!=0){
            int used=sampling==1?height:(int)Math.ceil(Math.min(h,(double)w*height/width));
            // Include the demosaic halo. Keep the full texture for shading coordinates.
            skipRows=Math.max(0,((h-used)/2-8)&~1);
        }
        loadProgram(source);
        glUseProgram(program);
        glUniform1i(loc("writePreview"),1);
        glUniform1i(loc("mosaic"),0);glUniform1i(loc("bakedLut"),1);glUniform1i(loc("bake"),0);
        require(directHeight==0 || (w>=width && h>=height && (w-width)%4==0 && (h-height)%4==0),"Unsupported sensor crop");
        MediaFormat format=previewOnly?null:codec.getInputFormat();
        Log.i("TurtleCam","Input "+format);
        if(!previewOnly && shared==null){
        require(format.getInteger(MediaFormat.KEY_COLOR_FORMAT)==MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010,"P010 unsupported");
        stride=Math.max(width,format.getInteger(MediaFormat.KEY_STRIDE,width*2)/2);
        rows=Math.max(height,format.getInteger(MediaFormat.KEY_SLICE_HEIGHT,height));
        bytes=stride*rows*3;
        }else {stride=width;rows=height;bytes=width*height*3;}
        glUniform1i(loc("width"),width);glUniform1i(loc("stride"),stride);glUniform1i(loc("rows"),rows);
        glGenBuffers(1,tmp,0);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,tmp[0]);
        glBufferData(GL_SHADER_STORAGE_BUFFER,bytes,null,GL_STREAM_READ);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,tmp[0]);outputBuffer=tmp[0];
        glGenBuffers(1,tmp,0);monitorBuffer=tmp[0];
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,monitorBuffer);
        glBufferData(GL_SHADER_STORAGE_BUFFER,(width/4)*(height/4)*(wantFp?8:4),null,GL_STREAM_READ);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,monitorBuffer);
        spareOutput=!previewOnly && shared==null?allocateOutput(bytes):outputBuffer;
        // A third output lets the copy-only path overlap the large 4K CPU transfer
        // with the next dispatch. One mapped buffer and one transfer at a time.
        if(!previewOnly && shared==null && width>=3840){
            require(glGetError()==GL_NO_ERROR,"GPU output allocation failed");
            transferBuffer=allocateOutput(bytes);
            if(glGetError()==GL_NO_ERROR && transferBuffer!=0)
                feeder=Executors.newSingleThreadExecutor(task->new Thread(()->{
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
                    task.run();
                },"P010Feed"));
        }
        spareMonitor=allocateOutput(width/4*(height/4)*(wantFp?8:4));
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,outputBuffer);
        glUniform1i(loc("nativeCrop"),directHeight==720 || directHeight==1080?2:directHeight>0?1:0);glUniform1i(loc("height"),height);glUniform1i(loc("cfa"),cfa);
        glUniform1i(loc("hdr"),curve);
        installCurve(curve);
        glUniformMatrix3fv(loc("destination"),1,false,GAMUTS[rec709?1:gamut],0);
        glUniform1i(loc("shading"),2);
        glUniform1i(loc("recover"),recover);
        glUniform4f(loc("noiseControl"),greenNoise,rbNoise,shadowNoise,edgeLimit);
        glUniform1f(loc("noiseMix"),denoise*.0085f);
        glUniform1f(loc("sharpen"),sharpness*.12f);
        glUniform1f(loc("exposureScale"),(1<<stops)*exposureGain);
        glUniform1f(loc("cropZoom"),1);
        glUniform1i(loc("prior"),4);
        Float closest=c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        near=closest==null?0:closest;
        orientation=c.get(CameraCharacteristics.SENSOR_ORIENTATION);
        android.util.SizeF physical=c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        focalScale=physical==null || physical.getWidth()<=0?0:w/physical.getWidth();
        if(temporal>0){
            glGenTextures(1,tmp,0);history=tmp[0];
            glActiveTexture(GL_TEXTURE4);glBindTexture(GL_TEXTURE_2D,history);
            glTexStorage2D(GL_TEXTURE_2D,1,GL_R16UI,w,h);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            if(glGetError()!=GL_NO_ERROR)throw new IOException("Temporal history unavailable · disable temporal NR");
            glActiveTexture(GL_TEXTURE0);
        }
        glUniform1i(loc("out709"),(bakedSpace<0?rec709:bakedSpace==3)?1:0);glUniform1i(loc("outCurve"),tag);
        glUniform1f(loc("white"),white);
        glUniform4f(loc("pedestal"),black[0],black[1],black[2],black[3]);
        glGenTextures(1,tmp,0);texture=tmp[0];
        glBindTexture(GL_TEXTURE_2D,texture);
        glTexStorage2D(GL_TEXTURE_2D,1,GL_R16UI,w,h);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glPixelStorei(GL_UNPACK_ALIGNMENT,2);
        Log.i("TurtleCam","RAW encoder "+name+" transfer="+curve+" white="+white+" CFA="+cfa);
    }
    void bake(Lut lut,float amount){
        int[] id=new int[1];glGenTextures(1,id,0);glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_3D,id[0]);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        for(int p:new int[]{GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T,GL_TEXTURE_WRAP_R})glTexParameteri(GL_TEXTURE_3D,p,GL_CLAMP_TO_EDGE);
        java.nio.ByteBuffer pixels=lut.pixels.asReadOnlyBuffer();pixels.rewind();glPixelStorei(GL_UNPACK_ALIGNMENT,1);
        glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
        glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA16F,lut.size,lut.size,lut.size,0,GL_RGBA,GL_HALF_FLOAT,pixels);
        glPixelStorei(GL_UNPACK_ALIGNMENT,2);glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,texture);
        require(glGetError()==GL_NO_ERROR,"Recording LUT upload failed");
        glUniform3fv(loc("lutMin"),1,lut.minimum,0);glUniform3fv(loc("lutMax"),1,lut.maximum,0);
        glUniform1f(loc("lutSize"),lut.size);glUniform1f(loc("lutAmount"),amount);glUniform1i(loc("bake"),1);
    }
    // Exercise the same Bayer shader and P010 packing as the live recording.
    void checkNeutralRamp(){
        java.nio.ByteBuffer chart=java.nio.ByteBuffer.allocateDirect(width*height*8).order(java.nio.ByteOrder.nativeOrder());
        for(int y=0;y<height*2;y++)for(int x=0;x<width*2;x++)chart.putShort((short)(64+(x<8?0:x<16?180:1000)));
        chart.flip();
        glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,width*2,height*2,GL_RED_INTEGER,GL_UNSIGNED_SHORT,chart);
        glUniform4f(loc("pedestal"),64,64,64,64);
        glUniform1f(loc("white"),1064);
        glUniform4f(loc("gain"),1,1,1,1);
        glUniformMatrix3fv(loc("ccm"),1,false,new float[]{1,0,0,0,1,0,0,0,1},0);
        for(int curve=0;curve<Profile.CURVE.length;curve++){
            glUniform1i(loc("hdr"),curve);glUniform1i(loc("outCurve"),curve);
            glDispatchCompute((width+15)/16,(height+15)/16,1);
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            java.nio.ByteBuffer data=(java.nio.ByteBuffer)glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,bytes,GL_MAP_READ_BIT);
            require(data!=null,"Test readback");
            try{
                data.order(java.nio.ByteOrder.nativeOrder());
                int[][] vectors={{95,420,610},{64,653,940},{64,562,723},{64,422,940},{0,184,1023},{95,400,584},{154,500,711},{75,423,568},{0,344,526},{95,285,437},{0,472,1023},{0,469,1023},{0,501,1023},{128,433,613},{94,341,505},{95,470,721},{95,400,581},{145,413,566},{128,351,594},{95,392,543},{0,529,1023},{0,423,568}};
                int[] expected=vectors[curve];
                int[] code=new int[3];
                for(int i=0;i<3;i++){
                    code[i]=(data.getShort(8*i)&65535)>>6;
                    require(Math.abs(code[i]-expected[i])<=1,"Transfer check "+code[i]);
                }
                int strideBytes=stride*2;
                for(int y=0;y<height;y++)for(int x=0;x<width;x++){
                    int actual=(data.getShort(y*strideBytes+x*2)&65535)>>6;
                    if(Math.abs(actual-expected[x<4?0:x<8?1:2])>1)throw new IllegalStateException("Luma row "+y+" col "+x);
                }
                for(int y=0;y<height/2;y++)for(int x=0;x<width;x++){
                    int actual=(data.getShort(rows*strideBytes+y*strideBytes+x*2)&65535)>>6;
                    if(Math.abs(actual-512)>1)throw new IllegalStateException("Chroma row "+y+" col "+x);
                }
                Log.i("TurtleCam","Full P010 neutral chart passed curve "+curve+" "+java.util.Arrays.toString(code));
            }finally{glUnmapBuffer(GL_SHADER_STORAGE_BUFFER);}
        }
        glUniform1i(loc("hdr"),transfer);glUniform1i(loc("outCurve"),transfer);
        glUniform1f(loc("white"),white);
        glUniform4f(loc("pedestal"),black[0],black[1],black[2],black[3]);
    }
    CaptureTrace trace;
    private static final class Job {
        final Image image;
        final TotalCaptureResult meta;
        final long time;
        Job(Image i,TotalCaptureResult m,long t){image=i;meta=m;time=t;}
    }
    private final ArrayBlockingQueue<Job> jobs;
    RawEncoder(){
        // Full-sensor startup and restoring the preview can briefly stall
        // the GPU. Keep two extra slots within the existing six-image limit.
        jobs=new ArrayBlockingQueue<>(4);
    }
    private final AtomicReference<Throwable> error=new AtomicReference<>();
    private volatile boolean ending,gpuFinished,abort;
    private Thread gpu,muxWorker;
    private int peakQueue;
    int queuePeak(){return peakQueue;}
    private void checkWorkers()throws IOException{
        Throwable t=error.get();
        if(t!=null)throw new IOException("HEVC pipeline: "+t.getMessage(),t);
    }
    void launch(){
        require(eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT),"Release setup context");
        gpu=new Thread(()->{
            try{
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
                require(eglMakeCurrent(display,window,window,context),"GPU context handoff failed");
                while(!abort && (!ending || !jobs.isEmpty())){
                    Job job=jobs.poll(15,TimeUnit.MILLISECONDS);
                    if(job==null)continue;
                    try{process(job.image,job.meta,job.time);trace.submitted(job.time);}
                    finally{job.image.close();}
                }
                if(!abort && queuedTimestamp>0)sendPending();
            }catch(Throwable failure){error.compareAndSet(null,failure);}
            finally{
                try{completeTransfer();}catch(Throwable e){error.compareAndSet(null,e);}
                if(feeder!=null)feeder.shutdown();
                Job job;
                while((job=jobs.poll())!=null)job.image.close();
                eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
                gpuFinished=true;
            }
        },"RawGPU");
        muxWorker=new Thread(()->{
            try{
                while(!gpuFinished && !abort)drain(false);
                if(abort)return;
                if(shared!=null){
                    // Drain any last in-flight surface input before EOS.
                    drain(false);
                    codec.signalEndOfInputStream();
                }
                else{
                    drain(false);
                    int slot=codec.dequeueInputBuffer(500000);
                    require(slot>=0,"No EOS input");
                    codec.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                }
                drain(true);
                if(frames>0)pumpAudio(last+1000000000L/rate,true);
            }catch(Throwable failure){error.compareAndSet(null,failure);abort=true;}
        },"RawMux");
        Log.i("TurtleCam","Workers RawGPU + RawMux input="+(shared==null?"P010 copy":"AHardwareBuffer P010")+" size="+width+"x"+height);
        muxWorker.start();gpu.start();
    }
    boolean submit(Image image,TotalCaptureResult meta,long sensorNs)throws Exception{
        checkWorkers();
        long start=android.os.SystemClock.elapsedRealtimeNanos();
        if(!jobs.offer(new Job(image,meta,sensorNs),Math.max(8,500/rate),TimeUnit.MILLISECONDS))return false;
        trace.waitNs=Math.max(trace.waitNs,android.os.SystemClock.elapsedRealtimeNanos()-start);
        peakQueue=Math.max(peakQueue,jobs.size());
        return true;
    }
    private int skipRows;
    private long uploadNs,queueNs,mapNs,copyNs;
    void renderPreview(Image image,TotalCaptureResult meta)throws Exception{
        require(codec==null,"Preview context required");
        process(image,meta,image.getTimestamp());
    }
    private void process(Image image,TotalCaptureResult meta,long sensorNs)throws Exception{
        motionUniforms(meta,sensorNs);
        updateShading(meta);
        float[] levels=meta.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL);
        Integer maximum=meta.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL);
        if(levels!=null && levels.length==4)glUniform4fv(loc("pedestal"),1,levels,0);
        else glUniform4f(loc("pedestal"),black[0],black[1],black[2],black[3]);
        glUniform1f(loc("white"),maximum==null?white:maximum);
        RggbChannelVector gains=meta.get(CaptureResult.COLOR_CORRECTION_GAINS);
        ColorSpaceTransform transform=meta.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
        require(gains!=null && transform!=null,"Missing sensor colour coefficients");
        for(int i=0;i<9;i++)matrix[i]=transform.getElement(i/3,i%3).floatValue();
        if(lensMatrix!=null){
            for(int i=0;i<9;i++){
                int j=i%3,k=i/3*3;
                calibrated[i]=lensMatrix[j]*matrix[k]+lensMatrix[j+3]*matrix[k+1]+lensMatrix[j+6]*matrix[k+2];
            }
        }
        glUniformMatrix3fv(loc("ccm"),1,false,lensMatrix==null?matrix:calibrated,0);
        float a=gains.getGreenEven()*greenScale,b=gains.getGreenOdd()*greenScale;
        glUniform4f(loc("gain"),gains.getRed(),cfa<2?a:b,cfa<2?b:a,gains.getBlue());
        Image.Plane plane=image.getPlanes()[0];
        long uploadStart=System.nanoTime();
        java.nio.ByteBuffer pixels=plane.getBuffer();
        pixels.position(pixels.position()+skipRows*plane.getRowStride());
        glPixelStorei(GL_UNPACK_ROW_LENGTH,plane.getRowStride()/2);
        glTexSubImage2D(GL_TEXTURE_2D,0,0,skipRows,image.getWidth(),image.getHeight()-2*skipRows,GL_RED_INTEGER,GL_UNSIGNED_SHORT,pixels);
        uploadNs+=System.nanoTime()-uploadStart;
        glPixelStorei(GL_UNPACK_ROW_LENGTH,0);

        image.close();
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,spareOutput);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,spareMonitor);
        if(thermalLimit || jobs.size()>=2){cadence=3;recoverAfter=sensorNs+2000000000L;}
        else if(sensorNs>recoverAfter)cadence=1;
        boolean renderPreview=codec==null || (monitor!=null && monitor.visibleForMonitor() && sensorNs>=nextPreviewNs);
        if(renderPreview)nextPreviewNs=sensorNs+(priority==1?0:priority==2?64000000L:priority==3?198000000L:60000000L*cadence);
        boolean floatOutput=wantFp && monitor!=null && monitor.clean && monitor.allowFloat();
        glUniform1i(loc("fpPreview"),floatOutput?1:0);
        glUniform1i(loc("writePreview"),renderPreview?1:0);
        glDispatchCompute((width+15)/16,(height+15)/16,1);
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        if(codec==null){
            require(glGetError()==GL_NO_ERROR,"Preview dispatch failed");
            monitorBuffer=spareMonitor;
            monitorFp=floatOutput;monitorReady=true;updateMonitor();
            return;
        }
        if(shared!=null){
            if(first<0)first=sensorNs;
            last=sensorNs;
            shared.present(display,sensorNs-first);
            glUseProgram(program);
            if(monitorFence!=0){
                int state=glClientWaitSync(monitorFence,0,0);
                if(state==GL_ALREADY_SIGNALED || state==GL_CONDITION_SATISFIED)updateMonitor();
                glDeleteSync(monitorFence);
            }
            monitorFp=floatOutput;monitorReady=renderPreview;
            monitorFence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
            int next=monitorBuffer;monitorBuffer=spareMonitor;spareMonitor=next;
            return;
        }
        glFlush();
        require(glGetError()==GL_NO_ERROR,"RAW compute failed");
        if(queuedTimestamp>0)sendPending();
        int swap=outputBuffer;
        outputBuffer=spareOutput;spareOutput=swap;
        swap=monitorBuffer;
        monitorBuffer=spareMonitor;spareMonitor=swap;
        monitorFp=floatOutput;monitorReady=renderPreview;
        queuedTimestamp=sensorNs;
    }
    private void sendPending()throws Exception{
        completeTransfer();
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,outputBuffer);
        long acquired=System.nanoTime();
        java.nio.ByteBuffer mapped=(java.nio.ByteBuffer)glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,bytes,GL_MAP_READ_BIT);
        require(mapped!=null,"P010 readback failed");
        mapNs+=System.nanoTime()-acquired;
        long pts=queuedTimestamp;
        if(feeder!=null){
            transferJob=feeder.submit(()->{feedCodec(mapped,pts);return null;});
            int free=transferBuffer;transferBuffer=outputBuffer;outputBuffer=free;
        }else{
            try{feedCodec(mapped,pts);}finally{glUnmapBuffer(GL_SHADER_STORAGE_BUFFER);}
        }
        queuedTimestamp=0;
        updateMonitor();
    }
    private void completeTransfer()throws Exception{
        if(transferJob==null)return;
        boolean interrupted=false;
        try{
            for(;;)try{transferJob.get();break;}catch(InterruptedException wait){interrupted=true;}
        }
        finally{
            if(interrupted)Thread.currentThread().interrupt();
            transferJob=null;
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,transferBuffer);
            require(glUnmapBuffer(GL_SHADER_STORAGE_BUFFER),"Invalid encoder transfer");
        }
    }
    private void feedCodec(java.nio.ByteBuffer mapped,long pts)throws Exception{
        long begin=System.nanoTime();
        int slot=codec.dequeueInputBuffer(1000000);
        require(slot>=0,"Encoder input stalled");
        Image layout=codec.getInputImage(slot);
        if(layout!=null){
            Image.Plane[] planes=layout.getPlanes();
            require(planes.length>=2 && planes[0].getRowStride()==stride*2 && planes[0].getPixelStride()==2,
                "Unexpected P010 luma layout");
            require(planes[1].getRowStride()==stride*2 && planes[1].getPixelStride()==4,
                "Unexpected P010 chroma layout");
        }
        java.nio.ByteBuffer dest=codec.getInputBuffer(slot);
        require(dest.capacity()>=bytes,"P010 input too small "+dest.capacity()+" vs "+bytes);
        long ready=System.nanoTime();queueNs+=ready-begin;
        dest.clear();dest.put(mapped);
        copyNs+=System.nanoTime()-ready;
        last=pts;
        if(first<0)first=last;
        // Feed audio up to emitted video PTS so packets cannot race past rollover.
        codec.queueInputBuffer(slot,0,bytes,(last-first)/1000,0);
    }
    private void drain(boolean eos)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+5000;
        while(true){
            if(abort)return;
            int index=codec.dequeueOutputBuffer(info,eos?10000:4000);
            if(index==MediaCodec.INFO_TRY_AGAIN_LATER){
                if(!eos)return;
                require(android.os.SystemClock.elapsedRealtime()<deadline,"Encoder drain timeout");
            }else if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                MediaFormat out=codec.getOutputFormat();
                Log.i("TurtleCam","HEVC "+out);
                int profile=out.getInteger(MediaFormat.KEY_PROFILE,-1);
                require(profile==2 || profile==4096 || profile==8192,"Main10 rejected");
                if(transfer==1 || transfer==2)require(out.getInteger(MediaFormat.KEY_COLOR_TRANSFER,0)==(transfer==1?MediaFormat.COLOR_TRANSFER_HLG:MediaFormat.COLOR_TRANSFER_ST2084),"HDR transfer rejected");
                streamFormat=out;
                track=mux.addTrack(out);
                if(audio!=null)audio.attach(mux,audioKbps);
                mux.start();
            }else if(index>=0){
                try{
                    if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                        long timestamp=info.presentationTimeUs;
                        if(!mux.fragmented() && segments!=null && partBytes>=1800L*1024*1024 && (info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0){
                            pumpAudio(first+timestamp*1000,false);
                            rollover(timestamp);
                        }
                        info.presentationTimeUs=timestamp-partStart;
                        mux.writeSampleData(track,codec.getOutputBuffer(index),info);
                        trace.muxed(timestamp);
                        frames++;
                        encodedBytes+=info.size;
                        partBytes+=info.size;
                        pumpAudio(first+timestamp*1000,false);
                    }
                }finally{codec.releaseOutputBuffer(index,false);}
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)return;
            }
        }
    }
    private void joinWorkers()throws InterruptedException{
        if(gpu==null)return;
        ending=true;
        long until=android.os.SystemClock.elapsedRealtime()+10000;
        gpu.join(6000);
        muxWorker.join(Math.max(1,until-android.os.SystemClock.elapsedRealtime()));
        if(gpu.isAlive() || muxWorker.isAlive()){
            abort=true;
            error.compareAndSet(null,new IOException("HEVC worker timeout"));
            gpu.interrupt();muxWorker.interrupt();
            return;
        }
        gpu=null;
        Job job;
        while((job=jobs.poll())!=null)job.image.close();
    }
    boolean finish(int expected)throws Exception{
        joinWorkers();
        checkWorkers();
        require(frames>0,"No HEVC frames");
        mux.stop();mux.release();mux=null;
        double unit=Math.max(1,frames)*1e6;
        Log.i("TurtleCam","GPU ms/frame upload="+uploadNs/unit+" input="+queueNs/unit+" map="+mapNs/unit+" copy="+copyNs/unit);
        Log.i("TurtleCam","HEVC finalized frames="+frames+" expected="+expected+" queuePeak="+peakQueue);
        return frames==expected;
    }
    boolean busy(){return gpu!=null && (gpu.isAlive() || muxWorker.isAlive());}
    public void close(){
        if(abort && busy()){
            new Thread(()->{
                while(busy())android.os.SystemClock.sleep(200);
                close();
            },"Deferred HEVC cleanup").start();
            return;
        }
        try{joinWorkers();}catch(InterruptedException e){Thread.currentThread().interrupt();}
        if(busy()){abort=true;close();return;}
        if(shared!=null){shared.close();shared=null;}
        if(feeder!=null)feeder.shutdown();
        if(monitor!=null){if(idleEpoch<0)monitor.resetMonitor();monitor=null;}
        if(audio!=null)audio.close();
        if(display!=null && display!=EGL_NO_DISPLAY){
            eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
            if(window!=null)eglDestroySurface(display,window);
            if(context!=null)eglDestroyContext(display,context);
            eglTerminate(display);
        }

        if(codec!=null)codec.release();
        if(mux!=null){
            if(track>=0 && frames>0)try{mux.stop();}catch(Exception e){Log.w("TurtleCam","Unable to finalize interrupted MP4",e);}
            try{mux.release();}catch(Exception e){Log.w("TurtleCam","Incomplete MP4",e);}
            mux=null;
        }
    }
}

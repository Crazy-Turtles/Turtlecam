package dev.turtle.cam;

import android.graphics.SurfaceTexture;
import android.opengl.GLSurfaceView;
import android.util.Log;
import static android.opengl.GLES20.*;
import static android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** SDR monitor only. No pixel readback or encoder input. */
final class GpuPreview extends GLSurfaceView implements GLSurfaceView.Renderer {
    private final Capture host;
    private final AtomicBoolean pending=new AtomicBoolean();
    private final float[] matrix=new float[16];
    private final FloatBuffer quad=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private SurfaceTexture camera;
    private int program,texture,transform,mode,flip,step;
    private volatile boolean valid;
    private boolean logged;
    volatile boolean fromRaw,baked,gradeOutput,graded;
    volatile Lut displayLut;
    final AtomicBoolean frameFree=new AtomicBoolean(true);
    private final AtomicBoolean freshRgb=new AtomicBoolean();
    private ByteBuffer monitorPixels;
    final java.util.concurrent.atomic.AtomicInteger cameraFrames=new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicInteger monitorUploads=new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicInteger renderedFrames=new java.util.concurrent.atomic.AtomicInteger();
    private int monitorWidth,monitorHeight,rawTexture,allocatedWidth,allocatedHeight;
    private volatile long receivedAt,uploadedAt;
    private volatile boolean hidden,resumePending;
    @Override public void onPause(){
        hidden=true;
        super.onPause();
        synchronized(this){
            clearFrame();freshRgb.set(false);
            frameFree.set(true);
            uploadedAt=receivedAt=0;
            valid=false;
        }
    }
    @Override public void onResume(){
        hidden=false;
        resumePending=true;
        super.onResume();
    }
    boolean visibleForMonitor(){return !hidden && valid;}
    int sourceStatus(boolean direct){
        if(!clean || !direct)return 0;
        if(!fromRaw || uploadedAt==0)return 3;
        long age=android.os.SystemClock.elapsedRealtime()-uploadedAt;
        if(age<150 && signalled!=0)return signalled==1?6:7;
        return age<150?(gpuMonitor?(fpMonitor?5:4):1):age<500?2:3;
    }
    boolean hasLiveMonitor(){
        return clean && fromRaw && valid && uploadedAt>0 && android.os.SystemClock.elapsedRealtime()-uploadedAt<150;
    }
    private boolean useProcessed;
    synchronized void resetMonitor(){
        removeCallbacks(expiry);
        clearFrame();gpuMonitor=false;monitorPixels=null;rawMask=false;pendingMask=null;clipPermille=-1;
        freshRgb.set(false);
        frameFree.set(true);
        baked=false;
        fromRaw=false;
        receivedAt=uploadedAt=0;
        requestRender();
    }
    private boolean glOk(String operation){
        int error=glGetError();
        if(error==GL_NO_ERROR)return true;
        Log.e("TurtleCam",operation+" failed GL 0x"+Integer.toHexString(error));
        return false;
    }
    private final Runnable expiry=new Runnable(){
        public void run(){
        synchronized(GpuPreview.this){
            long age=android.os.SystemClock.elapsedRealtime()-receivedAt;
            if(fromRaw && !hidden && age<500)postDelayed(this,500-age);
            else if(fromRaw && !hidden)requestRender();
        }
        }
    };
    volatile long idleEpoch;
    private static native long exportFrame(int buffer,int w,int h,boolean fp);
    private static native int importFrame(long handle);
    private static native void discard(long handle);
    private long pendingFrame;
    private volatile boolean copyOnly;
    volatile boolean gpuMonitor,fpMonitor;
    boolean allowFloat(){return !copyOnly;}
    private boolean pendingFloat;
    private static final class NativePreview {static { System.loadLibrary("turtlebuffer"); } static void load(){} }
    private void clearFrame(){
        if(pendingFrame!=0){discard(pendingFrame);pendingFrame=0;}
    }
    boolean offerGpu(int buffer,int w,int h,long epoch,boolean fp){
        if(copyOnly || !clean)return false;
        long frame;
        try{
            NativePreview.load();
            frame=exportFrame(buffer,w,h,fp);
        }catch(LinkageError e){Log.w("TurtleCam","GPU preview bridge unavailable",e);copyOnly=true;return false;}
        if(frame<0 && frame>=-65535){
            Log.w("TurtleCam","EGL preview export failed "+frame+" using CPU");
            copyOnly=true;return false;
        }
        synchronized(this){
            if((epoch>=0 && epoch!=idleEpoch) || !fromRaw || hidden || !valid || pendingFrame!=0){
                discard(frame);frameFree.set(true);return true;
            }
            pendingFloat=fp;pendingFrame=frame;monitorWidth=w;monitorHeight=h;
            if(receivedAt==0)postDelayed(expiry,500);
            receivedAt=android.os.SystemClock.elapsedRealtime();
            requestRender();return true;
        }
    }
    synchronized void acceptRgb(ByteBuffer data,int w,int h,long epoch){
        if(epoch>=0 && epoch!=idleEpoch){frameFree.set(true);return;}
        if(!fromRaw || hidden || !valid){frameFree.set(true);return;}
        if(receivedAt==0 || android.os.SystemClock.elapsedRealtime()-receivedAt>=500){removeCallbacks(expiry);postDelayed(expiry,500);}
        receivedAt=android.os.SystemClock.elapsedRealtime();
        if(monitorPixels==null || monitorPixels.capacity()!=w*h*4)monitorPixels=ByteBuffer.allocateDirect(w*h*4);
        monitorPixels.clear();monitorPixels.put(data).flip();
        monitorWidth=w;monitorHeight=h;
        if(clipping && !rawMask){
            int count=0,total=0;
            for(int i=3;i<monitorPixels.limit();i+=16){if(monitorPixels.get(i)!=0)count++;total++;}
            clipPermille=Math.round(1000f*count/Math.max(1,total));
        }
        freshRgb.set(true);requestRender();
    }
    private void bindMonitor(int shader){
        glUniform1i(glGetUniformLocation(shader,"logImage"),2);
        glUniform1i(glGetUniformLocation(shader,"useLog"),useProcessed?1:0);
    }
    volatile int monitor,clipPermille=-1;
    volatile boolean clipping;
    private volatile long maskAt;
    private ByteBuffer pendingMask;
    private int maskWidth,maskHeight,maskTexture;
    private volatile boolean rawMask;
    private long approximateAt;
    volatile int meterMode;
    volatile boolean meterPriority;
    volatile float displayLuma;
    volatile long lumaTime;
    private final ByteBuffer meterPixels=ByteBuffer.allocateDirect(32*18*4);
    boolean sensorClip(){
        long now=android.os.SystemClock.elapsedRealtime();
        return (clean && fromRaw && uploadedAt>0 && now-uploadedAt<500) || (rawMask && now-maskAt<500);
    }
    synchronized void rawMask(ByteBuffer mask,int w,int h,int permille){
        if(hidden || !clipping)return;
        if(pendingMask==null || pendingMask.capacity()!=mask.capacity())pendingMask=ByteBuffer.allocateDirect(mask.capacity());
        pendingMask.clear();pendingMask.put(mask).flip();
        maskWidth=w;maskHeight=h;
        rawMask=true;maskAt=android.os.SystemClock.elapsedRealtime();clipPermille=permille;
    }
    private void bindMask(){
        glActiveTexture(GL_TEXTURE3);
        if(maskTexture==0){
            int[] ids=new int[1];glGenTextures(1,ids,0);maskTexture=ids[0];
            glBindTexture(GL_TEXTURE_2D,maskTexture);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
        }
        glBindTexture(GL_TEXTURE_2D,maskTexture);
        synchronized(this){
            if(rawMask && pendingMask!=null && pendingMask.hasRemaining()){
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,maskWidth,maskHeight,0,GL_RGBA,GL_UNSIGNED_BYTE,pendingMask);
                pendingMask.position(pendingMask.limit());
            }
        }
        glUniform1i(glGetUniformLocation(program,"maskTex"),3);
        glUniform1i(glGetUniformLocation(program,"clip"),!clipping?0:rawMask && sensorClip()?2:useProcessed?1:3);
        glActiveTexture(GL_TEXTURE0);
    }
    volatile boolean clean,levelEnabled;
    volatile int tilt=90;
    volatile boolean bubble;
    volatile float bubbleX,bubbleY;
    volatile Framing framing=new Framing(1,1,1,1,1,1,1,false);
    volatile float logCrop=1;
    int effectiveMagnify(){return clean?1:magnify;}
    volatile int frameX,frameW,frameH;
    volatile float stretch=1f;
    private void fitFrame(){
        int w=useProcessed?monitorWidth:width,h=useProcessed?monitorHeight:height;
        if(w<=0 || h<=0)return;
        double aspect=useProcessed?(double)w/h:framing.aspect;
        double ratio=(degrees%180==0?aspect:1/aspect)*(clean?1:stretch);
        int fit=Math.min(getWidth(),(int)Math.round(getHeight()*ratio));
        frameX=(getWidth()-fit)/2;
        frameW=fit;
        frameH=Math.max(1,(int)Math.round(fit/ratio));
        glViewport(frameX,(getHeight()-frameH)/2,frameW,frameH);
    }
    volatile int scope;
    private int scopeProgram,scopeFbo,scopeImage,scopeMode,scopeTransform,scopeChannel,scopeOverlay,scopeSampler;
    private final FloatBuffer samples=ByteBuffer.allocateDirect(128*72*8).order(ByteOrder.nativeOrder()).asFloatBuffer();
    volatile int grid,guide,strength,magnify=1;
    volatile float threshold=.95f;
    private int tuning,lines;
    volatile int degrees;
    volatile int tint,look,lookStrength=100;
    volatile Lut custom;
    private Lut uploaded;
    private int atlas,lookAmount;
    private volatile long streamUntil;
    private final java.util.concurrent.ArrayBlockingQueue<ByteBuffer> freeFrames=new java.util.concurrent.ArrayBlockingQueue<>(3);
    private final java.util.concurrent.ArrayBlockingQueue<ByteBuffer> freshFrames=new java.util.concurrent.ArrayBlockingQueue<>(2);
    private int liveTex,liveFbo;
    private static final int LIVE_W=640,LIVE_H=360;
    private volatile boolean lowStream;
    private long nextStream;
    void stream(java.io.OutputStream out,boolean low)throws Exception{
        lowStream=low;
        byte[] packet=new byte[LIVE_W*LIVE_H*(low?1:4)];
        freshFrames.drainTo(freeFrames);
        try{
            while(true){
                streamUntil=android.os.SystemClock.elapsedRealtime()+2000;
                ByteBuffer frame=freshFrames.poll(3,java.util.concurrent.TimeUnit.SECONDS);
                if(frame==null)return;
                try{frame.rewind();if(frame.remaining()!=packet.length)continue;frame.get(packet);}finally{freeFrames.offer(frame);}
                out.write(packet);out.flush();
            }
        }finally{streamUntil=0;}
    }
    private void streamFrame(){
        long now=android.os.SystemClock.elapsedRealtime();
        if(now>=streamUntil)return;
        boolean low=lowStream;
        if(low && now<nextStream)return;
        nextStream=now+100;
        int sw=low?LIVE_W/2:LIVE_W,sh=low?LIVE_H/2:LIVE_H;
        ByteBuffer frame=freeFrames.poll();
        if(frame==null)return;
        int w=getWidth(),h=getHeight();
        glBindFramebuffer(GL_FRAMEBUFFER,liveFbo);
        glClear(GL_COLOR_BUFFER_BIT);
        glViewport(frameX*sw/w,(h-frameH)*sh/(2*h),frameW*sw/w,frameH*sh/h);
        glUseProgram(program);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,texture);
        glDrawArrays(GL_TRIANGLE_STRIP,0,4);
        frame.clear();
        frame.clear();frame.limit(sw*sh*4);
        glReadPixels(0,0,sw,sh,GL_RGBA,GL_UNSIGNED_BYTE,frame);
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        glViewport(0,0,w,h);
        glBindTexture(GL_TEXTURE_2D,0);
        glUseProgram(program);
        if(!freshFrames.offer(frame))freeFrames.offer(frame);
    }

    volatile boolean inverted;
    volatile int width=1,height=1;

    volatile int monitorTransfer;
    private volatile int signalled;
    private boolean hdrPq,hdrHlg,tenBit;
    private static native boolean signalDisplay(android.view.Surface surface,int transfer);
    private boolean supportsTenBit(){
        android.opengl.EGLDisplay d=android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY);
        if(!android.opengl.EGL14.eglInitialize(d,null,0,null,0))return false;
        try{
            int[] attributes={0x3024,10,0x3023,10,0x3022,10,0x3021,2,0x3033,4,0x3040,64,0x3038};
            android.opengl.EGLConfig[] configs=new android.opengl.EGLConfig[32];
            int[] n=new int[1],format=new int[1];
            if(!android.opengl.EGL14.eglChooseConfig(d,attributes,0,configs,0,configs.length,n,0))return false;
            for(int i=0;i<n[0];i++)if(android.opengl.EGL14.eglGetConfigAttrib(d,configs[i],0x302e,format,0)
                    && format[0]==android.graphics.PixelFormat.RGBA_1010102)return true;
            return false;
        }finally{android.opengl.EGL14.eglTerminate(d);}
    }
    private void displaySpace(boolean plain){
        if(!tenBit)return;
        int requested=plain && fpMonitor && gpuMonitor?monitorTransfer:0;
        if(requested==1 && !hdrHlg || requested==2 && !hdrPq)requested=0;
        if(requested==signalled)return;
        NativePreview.load();
        if(signalDisplay(getHolder().getSurface(),requested)){
            signalled=requested;
            Log.i("TurtleCam","Output dataspace "+requested);
        }else if(signalDisplay(getHolder().getSurface(),0))signalled=0;
    }
    GpuPreview(Capture host){
        super(host);
        this.host=host;
        quad.put(new float[]{-1,-1,1,-1,-1,1,1,1}).rewind();
        setZOrderOnTop(false);
        setEGLContextClientVersion(3);
        for(int t:host.getDisplay().getHdrCapabilities().getSupportedHdrTypes()){
            hdrPq|=t==android.view.Display.HdrCapabilities.HDR_TYPE_HDR10;
            hdrHlg|=t==android.view.Display.HdrCapabilities.HDR_TYPE_HLG;
        }
        if((hdrPq || hdrHlg) && supportsTenBit()){
            getHolder().setFormat(android.graphics.PixelFormat.RGBA_1010102);
            setEGLConfigChooser(10,10,10,2,0,0);
        }
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
    }
    // NativeActivity draws the controls into the parent surface, outside the
    // Android View hierarchy. Do not mark the preview bounds as an empty hole.
    @Override public boolean gatherTransparentRegion(android.graphics.Region region){
        if(region!=null)region.setEmpty();
        return false;
    }

    private static final String VERTEX=
        "attribute vec2 pos; uniform mat4 transform; uniform float flip; varying vec2 uv; varying vec2 screen;"+
        "void main(){gl_Position=vec4(pos,0.,1.);screen=.5+.5*pos;uv=(transform*vec4(.5+.5*pos*flip,0.,1.)).xy;}";
    private static final String FRAGMENT=
        "#extension GL_OES_EGL_image_external : require\n"+
        "precision highp float; varying vec2 uv; uniform samplerExternalOES feed;uniform sampler2D logImage;uniform int useLog;"+
        "uniform vec4 horizon;uniform vec3 bubbleGuide;uniform sampler2D maskTex,lut;uniform int clip;uniform highp float dim;uniform highp vec3 domainMin,domainMax;uniform int mode; uniform vec2 pixel; varying vec2 screen;uniform vec4 tuning;uniform vec4 lines;uniform float lookAmount;"+
        "float y(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}"+
        "vec3 source(vec2 p){return useLog==1?texture2D(logImage,p).rgb:texture2D(feed,p).rgb;}float sampleY(vec2 d){return y(source(uv+d*pixel));}"+
        "void main(){vec3 c=source(uv);float rawWhite=max(max(c.r,c.g),c.b);if(clip==4){gl_FragColor=vec4(step(.98,rawWhite),y(texture2D(feed,uv).rgb),0.,1.);return;}c.g*=1.-tuning.z;"+
        "if(tuning.w==1.)c=mix(c,clamp((c-.5)*vec3(1.09,1.05,.98)+vec3(.53,.50,.47),0.,1.),lookAmount);"+
        "if(tuning.w==4.)c=mix(c,clamp((c-.5)*vec3(1.03,1.04,1.08)+vec3(.47,.50,.53),0.,1.),lookAmount);"+
        "if(tuning.w==5.)c=mix(c,clamp((c-.5)*.84+.5,0.,1.),lookAmount);"+
        "if(dim>1.){highp vec3 p=clamp((c-domainMin)/(domainMax-domainMin),0.,1.)*(dim-1.);highp vec2 a=(p.xy+.5+vec2(0.,floor(p.z)*dim))/vec2(dim,dim*dim);"+
        "c=mix(c,mix(texture2D(lut,a).rgb,texture2D(lut,a+vec2(0.,1./dim)).rgb,fract(p.z)),lookAmount);}"+
        "if(mode==1 && y(c)>=tuning.x){float stripe=step(.5,fract((gl_FragCoord.x+gl_FragCoord.y)/12.));c=vec3(stripe);}"+
        "if(mode==2){float edge=abs(4.*y(c)-sampleY(vec2(1,0))-sampleY(vec2(-1,0))-sampleY(vec2(0,1))-sampleY(vec2(0,-1)));"+
        "c=mix(c,vec3(.1,1.,.35),smoothstep(.10,.30,edge*tuning.y));}"+
        "float l=y(c);if(mode==3)c=l<.03?vec3(.45,0.,.9):l<.1?vec3(.1,.3,1.):l>.95?vec3(1.,.1,.05):l>.85?vec3(1.,.8,0.):abs(l-.45)<.04?vec3(.2,.8,.25):vec3(l);"+
        "if(mode==4)c=vec3(l);if(clip>0){float flag=clip==1?texture2D(logImage,uv).a:clip==2?texture2D(maskTex,uv).a:step(.98,rawWhite);if(flag>.45)c=vec3(1.,.43,.02);}"+
        "vec2 d=abs(screen-.5);"+
        "if(lines.x>0.){vec2 a=abs(fract(screen*lines.x+.5)-.5)/lines.x;if(min(a.x,a.y)<.0015)c=mix(c,vec3(1.),.55);}"+
        "if(lines.y>0. && (d.y>.5*lines.z/lines.y || d.x>.5*lines.y/lines.z))c*=.25;"+
        "if(horizon.w>0.){"+
        "vec2 p=(screen-.5)*horizon.xy;float unit=min(horizon.x,horizon.y);"+
        "if(bubbleGuide.z>0.){"+
        "float ring=abs(length(p)-.056*unit);float ball=length(p-.16*unit*bubbleGuide.xy);"+
        "if(ring<.007*unit || ball<.026*unit)c=vec3(.02);"+
        "if(ring<.003*unit)c=vec3(1.);"+
        "if(ball<.021*unit)c=horizon.w==2.?vec3(.15,1.,.4):vec3(1.,.76,.18);"+
        "}else{"+
        "vec2 q=vec2(dot(p,vec2(cos(horizon.z),sin(horizon.z))),dot(p,vec2(-sin(horizon.z),cos(horizon.z))));"+
        "bool fixedMark=abs(p.x)>.16*unit && abs(p.x)<.245*unit;"+
        "float dist=fixedMark?abs(p.y):unit;"+
        "if(horizon.w<3. && abs(q.x)<.145*unit)dist=min(dist,abs(q.y));"+
        "if(dist<.006*unit)c=vec3(.02);"+
        "if(dist<.003*unit)c=horizon.w==2.?vec3(.15,1.,.4):fixedMark?vec3(1.):vec3(1.,.76,.18);"+
        "}}"+
        "gl_FragColor=vec4(c,1.);}";
    private void initScope(){
        scopeOverlay=glCreateProgram();
        int vertex=compile(GL_VERTEX_SHADER,"attribute vec2 pos;varying vec2 q;void main(){q=.5+.5*pos;gl_Position=vec4(pos,0.,1.);}");
        int fragment=compile(GL_FRAGMENT_SHADER,"precision mediump float;varying vec2 q;uniform sampler2D graph;uniform int kind;void main(){vec3 g=texture2D(graph,kind==1?vec2(q.x,.505):q).rgb;if(kind==1)g=vec3(step(q.y,sqrt(g.r)));gl_FragColor=vec4(g+.045+.15*step(.96,fract(q.y*4.)),1.);}");
        glAttachShader(scopeOverlay,vertex);glAttachShader(scopeOverlay,fragment);
        glDeleteShader(vertex);glDeleteShader(fragment);
        glBindAttribLocation(scopeOverlay,0,"pos");
        glLinkProgram(scopeOverlay);
        scopeSampler=glGetUniformLocation(scopeOverlay,"kind");
        String vs="#extension GL_OES_EGL_image_external : require\n"+
            "attribute vec2 pos; uniform samplerExternalOES feed;uniform sampler2D logImage;uniform int useLog; uniform mat4 matrix; uniform int kind; uniform int channel; varying lowp vec3 ink;"+
            "void main(){vec2 samplePos=(matrix*vec4(pos,0.,1.)).xy;vec3 c=useLog==1?texture2D(logImage,samplePos).rgb:texture2D(feed,samplePos).rgb;float y=dot(c,vec3(.2126,.7152,.0722));"+
            "vec2 p=vec2(pos.x,y);ink=vec3(.14);"+
            "if(kind==1){p=vec2(y,.505);ink=vec3(1./255.);}"+
            "if(kind==3){vec3 mask=channel==0?vec3(1,0,0):channel==1?vec3(0,1,0):vec3(0,0,1);p=vec2((pos.x+float(channel))/3.,dot(c,mask));ink=mask*.22;}"+
            "if(kind==4){p=.5+vec2((c.b-y)/1.8556,(c.r-y)/1.5748);ink=.08+.2*c;}"+
            "gl_Position=vec4(clamp(p,.005,.995)*2.-1.,0.,1.);gl_PointSize=1.;}";
        scopeProgram=glCreateProgram();
        for(int shader:new int[]{compile(GL_VERTEX_SHADER,vs),compile(GL_FRAGMENT_SHADER,"varying lowp vec3 ink;void main(){gl_FragColor=vec4(ink,1.);}")}){
            glAttachShader(scopeProgram,shader);glDeleteShader(shader);
        }
        glBindAttribLocation(scopeProgram,0,"pos");
        glLinkProgram(scopeProgram);
        int[] id=new int[1];
        glGetProgramiv(scopeProgram,GL_LINK_STATUS,id,0);
        if(id[0]==0)throw new IllegalStateException(glGetProgramInfoLog(scopeProgram));
        scopeMode=glGetUniformLocation(scopeProgram,"kind");
        scopeTransform=glGetUniformLocation(scopeProgram,"matrix");
        scopeChannel=glGetUniformLocation(scopeProgram,"channel");
        samples.clear();
        for(int y=0;y<72;y++)for(int x=0;x<128;x++)samples.put((x+.5f)/128).put((y+.5f)/72);
        samples.rewind();
        glGenTextures(1,id,0);scopeImage=id[0];
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D,scopeImage);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,128,96,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
        glGenFramebuffers(1,id,0);scopeFbo=id[0];
        glBindFramebuffer(GL_FRAMEBUFFER,scopeFbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,scopeImage,0);
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        glActiveTexture(GL_TEXTURE0);
    }
    private void drawScope(int kind){
        glUseProgram(scopeProgram);
        glBindFramebuffer(GL_FRAMEBUFFER,scopeFbo);
        glViewport(0,0,128,96);
        glClear(GL_COLOR_BUFFER_BIT);
        bindMonitor(scopeProgram);
        glUniform1i(scopeMode,kind);
        glUniformMatrix4fv(scopeTransform,1,false,matrix,0);
        glVertexAttribPointer(0,2,GL_FLOAT,false,0,samples);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE,GL_ONE);
        for(int i=0;i<(kind==3?3:1);i++){
            glUniform1i(scopeChannel,i);
            glDrawArrays(GL_POINTS,0,128*72);
        }
        glDisable(GL_BLEND);
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        glViewport(frameX+frameW/40,(getHeight()-frameH)/2+frameH/25,frameW/3,frameH/4);
        glUseProgram(scopeOverlay);
        glUniform1i(scopeSampler,kind);
        glBindTexture(GL_TEXTURE_2D,scopeImage);
        glVertexAttribPointer(0,2,GL_FLOAT,false,0,quad);
        glDrawArrays(GL_TRIANGLE_STRIP,0,4);
        glBindTexture(GL_TEXTURE_2D,0);
        glViewport(0,0,getWidth(),getHeight());
        glUseProgram(program);
        glVertexAttribPointer(0,2,GL_FLOAT,false,0,quad);
    }

    private static int compile(int type,String source){
        int shader=glCreateShader(type);
        glShaderSource(shader,source);
        glCompileShader(shader);
        int[] ok=new int[1];
        glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0)throw new IllegalStateException(glGetShaderInfoLog(shader));
        return shader;
    }
    @Override public void onSurfaceCreated(GL10 gl,EGLConfig config){
        int[] bits=new int[1];
        glGetIntegerv(GL_RED_BITS,bits,0);
        tenBit=bits[0]>=10;
        signalled=0;
        Log.i("TurtleCam","Preview channel bits="+bits[0]+" HLG="+hdrHlg+" PQ="+hdrPq);
        maskTexture=0;uploaded=null;
        valid=false;
        pending.set(false);
        try{
            program=glCreateProgram();
            for(int shader:new int[]{compile(GL_VERTEX_SHADER,VERTEX),compile(GL_FRAGMENT_SHADER,FRAGMENT)}){
                glAttachShader(program,shader);
                glDeleteShader(shader);
            }
            glBindAttribLocation(program,0,"pos");
            glLinkProgram(program);
            int[] tmp=new int[1];
            glGetProgramiv(program,GL_LINK_STATUS,tmp,0);
            if(tmp[0]==0)throw new IllegalStateException(glGetProgramInfoLog(program));
            glUseProgram(program);
            lookAmount=glGetUniformLocation(program,"lookAmount");
            glGenTextures(1,tmp,0);atlas=tmp[0];
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D,atlas);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
            glActiveTexture(GL_TEXTURE0);
            scopeProgram=0;
            
            try{initScope();}catch(RuntimeException e){scopeProgram=0;Log.w("TurtleCam","Scopes unavailable",e);}
            transform=glGetUniformLocation(program,"transform");
            mode=glGetUniformLocation(program,"mode");
            tuning=glGetUniformLocation(program,"tuning");
            lines=glGetUniformLocation(program,"lines");
            flip=glGetUniformLocation(program,"flip");
            step=glGetUniformLocation(program,"pixel");
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(0,2,GL_FLOAT,false,0,quad);
            glGenTextures(1,tmp,0);
            glGenTextures(1,tmp,0);liveTex=tmp[0];
            glBindTexture(GL_TEXTURE_2D,liveTex);
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,LIVE_W,LIVE_H,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glGenFramebuffers(1,tmp,0);liveFbo=tmp[0];
            glBindFramebuffer(GL_FRAMEBUFFER,liveFbo);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,liveTex,0);
            glBindFramebuffer(GL_FRAMEBUFFER,0);
            glBindTexture(GL_TEXTURE_2D,0);
            if(freeFrames.isEmpty())for(int i=0;i<3;i++)freeFrames.offer(ByteBuffer.allocateDirect(LIVE_W*LIVE_H*4));
            glGenTextures(1,tmp,0);
            rawTexture=tmp[0];allocatedWidth=allocatedHeight=0;
            glGenTextures(1,tmp,0);texture=tmp[0];
            glBindTexture(GL_TEXTURE_EXTERNAL_OES,texture);
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
            SurfaceTexture input=new SurfaceTexture(texture);
            camera=input;
            input.setOnFrameAvailableListener(t->{
                cameraFrames.incrementAndGet();
                // A fresh processed frame already schedules a draw that drains the ISP texture.
                // Keep draining even when the compute pipeline falls behind.
                pending.set(true);
                if(!clean || !fromRaw || android.os.SystemClock.elapsedRealtime()-receivedAt>55)requestRender();
            });
            Log.i("TurtleCam","Preview GPU "+glGetString(GL_RENDERER));
            resumePending=false;
            post(()->host.gpuReady(input));
        }catch(RuntimeException e){Log.e("TurtleCam","Preview setup",e);post(()->host.gpuReady(null));}
    }
    @Override public void onSurfaceChanged(GL10 gl,int w,int h){glViewport(0,0,w,h);}
    @Override public void onDrawFrame(GL10 gl){
        if(hidden){
            glClearColor(0,0,0,1);
            glClear(GL_COLOR_BUFFER_BIT);
            return;
        }
        if(resumePending && camera!=null && !camera.isReleased()){
            resumePending=false;
            SurfaceTexture resumed=camera;
            post(()->host.gpuReady(resumed));
        }
        if(camera==null || camera.isReleased())return;
        if(pending.getAndSet(false)){
            camera.updateTexImage();
            
            valid=true;
        }
        if(!valid){glClear(GL_COLOR_BUFFER_BIT);return;}
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,texture);
        boolean output=clean;
        int kind=output || scopeProgram==0?0:scope;
        camera.getTransformMatrix(matrix);
        // Camera2 can include a producer rotation. Keep the crop in buffer
        // coordinates and apply the sensor/display rotation exactly once.
        float sx=Math.abs(matrix[0])+Math.abs(matrix[4]);
        float sy=Math.abs(matrix[1])+Math.abs(matrix[5]);
        float cx=matrix[12]+.5f*(matrix[0]+matrix[4]);
        float cy=matrix[13]+.5f*(matrix[1]+matrix[5]);
        android.opengl.Matrix.setIdentityM(matrix,0);
        matrix[0]=sx;matrix[5]=-sy;
        matrix[12]=cx-.5f*sx;matrix[13]=cy+.5f*sy;
        int angle=degrees+(inverted?180:0);
        if(angle%360!=0){
            android.opengl.Matrix.translateM(matrix,0,.5f,.5f,0);
            android.opengl.Matrix.rotateM(matrix,0,angle,0,0,1);
            android.opengl.Matrix.translateM(matrix,0,-.5f,-.5f,0);
        }
        if(!logged){logged=true;Log.i("TurtleCam","Transform "+java.util.Arrays.toString(matrix)+" degrees="+degrees+" viewport="+frameW+"x"+frameH);}

        glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);
        glUniform1f(flip,1f/effectiveMagnify());
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D,rawTexture);
        synchronized(this){
        if(pendingFrame!=0){
            int result=importFrame(pendingFrame);
            if(result==0 && android.os.SystemClock.elapsedRealtime()-receivedAt<200){
                postDelayed(this::requestRender,6);
            }else{
                clearFrame();
                if(result>0){
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
                    allocatedWidth=allocatedHeight=0;
                    if(!gpuMonitor)Log.i("TurtleCam","Preview EGL image "+monitorWidth+"x"+monitorHeight);
                    gpuMonitor=true;fpMonitor=pendingFloat;uploadedAt=receivedAt;monitorUploads.incrementAndGet();
                }else{
                    copyOnly=true;gpuMonitor=false;
                    Log.w("TurtleCam","Preview import failed "+result+" using CPU");
                }
                frameFree.set(true);
            }
        }
        if(freshRgb.getAndSet(false)){
            try{
            if(allocatedWidth!=monitorWidth || allocatedHeight!=monitorHeight){
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,monitorWidth,monitorHeight,0,GL_RGBA,GL_UNSIGNED_BYTE,monitorPixels);
            }else glTexSubImage2D(GL_TEXTURE_2D,0,0,0,monitorWidth,monitorHeight,GL_RGBA,GL_UNSIGNED_BYTE,monitorPixels);
            if(glOk("Monitor upload")){
                allocatedWidth=monitorWidth;allocatedHeight=monitorHeight;
                monitorUploads.incrementAndGet();
                uploadedAt=receivedAt;
            }else {uploadedAt=0;allocatedWidth=allocatedHeight=0;}
            }finally{frameFree.set(true);}
        }
        useProcessed=output && fromRaw && uploadedAt>0 && android.os.SystemClock.elapsedRealtime()-uploadedAt<500;
        }
        glUniform1f(flip,1f/(effectiveMagnify()*(useProcessed?1f:logCrop)));
        // The processed monitor already contains the encoder crop.
        if(!useProcessed){
            Framing f=framing;
            matrix[0]*=f.streamX;matrix[4]*=f.streamX;
            matrix[1]*=f.streamY;matrix[5]*=f.streamY;
            matrix[12]=cx-.5f*(matrix[0]+matrix[4]);
            matrix[13]=cy-.5f*(matrix[1]+matrix[5]);
        }
        glUniformMatrix4fv(transform,1,false,matrix,0);
        fitFrame();
        bindMonitor(program);
        Lut current=look>=6?displayLut:custom;
        boolean conversion=(look==2 || look>=6) && useProcessed && !baked;
        boolean useGrade=current!=null && ((!output && look==2) || (conversion && gradeOutput && graded));
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D,atlas);
        if(current!=null && current!=uploaded){
            glTexImage2D(GL_TEXTURE_2D,0,0x881A,current.size,current.size*current.size,0,GL_RGBA,0x140B,current.pixels);
            uploaded=current;
        }
        glActiveTexture(GL_TEXTURE0);

        glUniform4f(tuning,threshold,strength==0?1f:strength==1?.5f:strength==2?1.6f:2.5f,output?0:tint*.01f,output?0:look);
        glUniform1f(lookAmount,lookStrength*.01f);
        glUniform1i(glGetUniformLocation(program,"lut"),1);
        glUniform1f(glGetUniformLocation(program,"dim"),useGrade?current.size:0);
        if(useGrade){
            glUniform3fv(glGetUniformLocation(program,"domainMin"),1,current.minimum,0);
            glUniform3fv(glGetUniformLocation(program,"domainMax"),1,current.maximum,0);
        }
        bindMask();
        long now=android.os.SystemClock.elapsedRealtime();
        if((meterPriority || clipping && !sensorClip()) && now-approximateAt>(meterPriority?150:500) && liveFbo!=0){
            approximateAt=now;
            glBindFramebuffer(GL_FRAMEBUFFER,liveFbo);
            glViewport(0,0,32,18);
            glUniform1i(glGetUniformLocation(program,"clip"),4);
            glDrawArrays(GL_TRIANGLE_STRIP,0,4);
            meterPixels.clear();glReadPixels(0,0,32,18,GL_RGBA,GL_UNSIGNED_BYTE,meterPixels);
            int hits=0,total=0,weight=0;
            int mode=meterMode;
            for(int i=0;i<meterPixels.capacity();i+=4){
                if(meterPixels.get(i)!=0)hits++;
                int x=(i/4)%32,y=i/128;
                int dx=x*2-31,dy=y*2-17;
                int scale=mode==2?(Math.abs(dx)<=3 && Math.abs(dy)<=1?1:0):mode==1 && dx*dx+dy*dy<100?4:1;
                total+=scale*(meterPixels.get(i+1)&255);
                weight+=scale;
            }
            displayLuma=total/(weight*255f);
            lumaTime=now;
            if(!sensorClip())clipPermille=Math.round(hits*1000f/576);
            glBindFramebuffer(GL_FRAMEBUFFER,0);fitFrame();bindMask();
        }
        if(output)glUniform1i(glGetUniformLocation(program,"clip"),0);
        displaySpace(useProcessed && !useGrade);
        boolean gradeCustom=output;
        glUniform4f(lines,gradeCustom?0:grid==0?0:grid==1?3:grid==2?2:4,gradeCustom?0:guide==0?0:guide==1?2.39f:guide==2?1.85f:1f,(float)frameW/Math.max(1,frameH),0);
        glUniform2f(step,1f/(useProcessed?monitorWidth:width),1f/(useProcessed?monitorHeight:height));
        glUniform3f(glGetUniformLocation(program,"bubbleGuide"),bubbleX,bubbleY,bubble?1:0);
        int angleError=tilt;
        float guideState=!levelEnabled?0:angleError==90?3:Math.abs(angleError)<=1?2:1;
        glUniform4f(glGetUniformLocation(program,"horizon"),frameW,frameH,
            (float)Math.toRadians(angleError),guideState);
        glUniform1i(mode,output?0:monitor);
        glDrawArrays(GL_TRIANGLE_STRIP,0,4);
        if(!glOk("Preview draw")){uploadedAt=0;useProcessed=false;}
        else renderedFrames.incrementAndGet();

        if(kind>0)drawScope(kind);
        streamFrame();
    }
}

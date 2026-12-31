package dev.turtle.cam;

import android.media.*;
import android.os.SystemClock;
import android.view.Surface;
import java.io.*;
import java.nio.ByteBuffer;


/** Camera input and mux operations are serialized on the capture handler. */
final class SurfaceVideo implements AutoCloseable {
    interface Next { FileDescriptor open(long pts)throws Exception; }
    private MediaCodec codec;
    private MediaMuxer mux;
    private MediaFormat stream;
    private volatile SyncAudio audio;
    private Surface input;
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    private int video=-1,playback,fps,angle,kbps,gain;
    private long maxGapUs,missed;
    private long first=-1,last,origin,bytes,limit,frames;
    private boolean convert25,interval,requested,started;
    private Next next;
    Surface getSurface(){return input;}
    int meter(){SyncAudio a=audio;return a==null?0:a.meter();}
    int getMaxAmplitude(){SyncAudio a=audio;return a==null?0:a.peak();}
    long frames(){return frames;}
    int drops(){return (int)missed;}
    int seconds(){return (int)(Math.max(0,last)/1000000L);}
    void prepare(Controls controls,int width,int rotation,FileDescriptor fd,boolean mic,long max,Next rotate)throws Exception{
        playback=controls.playback();fps=controls.get(11);convert25=fps==25 && controls.convert25;
        angle=rotation;
        limit=max;
        next=rotate;
        interval=controls.get(34)>0;
        kbps=controls.get(15);gain=controls.get(48);
        String mime=controls.get(12)==1?"video/hevc":"video/avc";
        MediaFormat format=MediaFormat.createVideoFormat(mime,width,controls.get(10));
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
        format.setInteger(MediaFormat.KEY_PRIORITY,0);
        format.setFloat(MediaFormat.KEY_OPERATING_RATE,(float)fps);
        format.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,controls.get(70)==0?1f:controls.get(70)/(float)controls.get(11));
        format.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
        int mode=controls.get(66);
        format.setInteger(MediaFormat.KEY_BITRATE_MODE,mode);
        if(mode!=0)format.setInteger(MediaFormat.KEY_BIT_RATE,controls.get(13)*1000000);
        for(MediaCodecInfo candidate:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!candidate.isEncoder() || !java.util.Arrays.asList(candidate.getSupportedTypes()).contains(mime))continue;
            MediaCodecInfo.CodecCapabilities caps=candidate.getCapabilitiesForType(mime);
            MediaCodecInfo.EncoderCapabilities options=caps.getEncoderCapabilities();
            if(!options.isBitrateModeSupported(mode))continue;
            if(mode==0){
                android.util.Range<Integer> range=options.getQualityRange();
                format.setInteger(MediaFormat.KEY_QUALITY,range.getLower()+(range.getUpper()-range.getLower())*controls.get(54)/2);
            }
            if(!caps.isFormatSupported(format))continue;
            try{
                codec=MediaCodec.createByCodecName(candidate.getName());
                codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                input=codec.createInputSurface();
            }catch(IOException|RuntimeException failure){
                android.util.Log.w("TurtleCam","Trying another encoder after "+candidate.getName(),failure);
                if(codec!=null)codec.release();
                codec=null;
                continue;
            }
            break;
        }
        if(codec==null)throw new IOException("Unsupported encoder rate control");

        mux=new MediaMuxer(fd,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        if(mic)audio=new SyncAudio();
    }
    void start()throws Exception{
        codec.start();
        if(audio!=null)audio.start(kbps,null,gain);
    }
    private void begin(long pts){
        mux.setOrientationHint(angle);
        video=mux.addTrack(stream);
        if(audio!=null){
            if(frames==0)audio.attach(mux,kbps);
            else audio.reattach(mux,kbps,pts);
        }
        mux.start();
        started=true;
        origin=pts;
        requested=false;
        bytes=0;
    }
    private void finishPart(){
        try{if(started)mux.stop();}
        finally{started=false;mux.release();mux=null;}
    }
    private void write(int slot)throws Exception{
        if(first<0)first=info.presentationTimeUs;
        long pts=interval?frames*1000000L/fps:info.presentationTimeUs-first;
        if(convert25 && !interval)pts=Math.max(frames==0?0:last+40000,Profile.slot25(0,pts*1000)/1000);
        if(frames>0 && pts<=last)throw new IOException("Video timestamp reversal");
        if(frames>0 && !interval){
            maxGapUs=Math.max(maxGapUs,pts-last);
            missed+=Math.max(0,Math.round((pts-last)*fps/1e6)-1);
        }
        long originalPts=pts;
        if(playback!=0)pts=Math.round(pts*(double)fps/playback);
        if(audio!=null)audio.pump(first*1000,(first+pts)*1000,false);
        if(requested && (info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0){
            finishPart();
            mux=new MediaMuxer(next.open(pts),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            begin(pts);
        }
        info.presentationTimeUs=pts-origin;
        ByteBuffer data=codec.getOutputBuffer(slot);
        mux.writeSampleData(video,data,info);
        frames++;
        bytes+=info.size;
        last=originalPts;
        if(!requested && bytes>=limit-Math.min(limit/4,128L<<20)){
            android.os.Bundle sync=new android.os.Bundle();
            sync.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);
            codec.setParameters(sync);
            requested=true;
        }
    }
    void drain(boolean finishing)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+5000;
        for(int i=0;finishing || i<12;i++){
            int index=codec.dequeueOutputBuffer(info,finishing?10000:0);
            if(index==MediaCodec.INFO_TRY_AGAIN_LATER){
                if(!finishing)return;
                if(SystemClock.elapsedRealtime()>deadline)throw new IOException("Video EOS timeout");
            }else if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                stream=codec.getOutputFormat();
                begin(0);
            }else if(index>=0){
                try{
                    if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0)write(index);
                }finally{codec.releaseOutputBuffer(index,false);}
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)return;
            }
        }
    }
    void stop()throws Exception{
        codec.signalEndOfInputStream();
        drain(true);
        if(frames==0)return;
        if(audio!=null)audio.pump(first*1000,(first+last+1000000/fps)*1000,true);
        finishPart();
        android.util.Log.i("TurtleCam","Ordinary frames="+frames+" durationUs="+last+" maxGapUs="+maxGapUs+" estimatedDrops="+missed);
    }
    void release(){close();}
    @Override public void close(){
        if(mux!=null)try{finishPart();}catch(Exception e){android.util.Log.w("TurtleCam","Retaining interrupted part",e);}
        if(audio!=null){audio.close();audio=null;}
        if(input!=null){input.release();input=null;}
        if(codec!=null){codec.release();codec=null;}
    }
}

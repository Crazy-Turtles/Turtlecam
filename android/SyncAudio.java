package dev.turtle.cam;

import android.media.*;
import android.os.SystemClock;
import android.util.Log;
import java.io.*;
import java.nio.*;

// One reader owns the mic. The meter sees each block immediately while the muxer consumes the timestamp-aligned prefix.
// Sample zero is the first accepted Bayer frame in the BOOTTIME clock.
final class SyncAudio implements AutoCloseable {
    private static final int RATE=48000;
    private AudioRecord mic;
    private MediaCodec codec;
    private TakeMux mux;
    private int track,priming;
    private long position,origin=-1,written,packets;
    private final byte[] scratch=new byte[4096];
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    private FileOutputStream wav;
    private RemoteLink.Sink remote;
    private final AudioTimestamp clock=new AudioTimestamp();

    private float gain=1;
    private byte[] ring;
    private int channels=1,frameBytes=2;
    private long different;
    private int head,used;
    private volatile boolean stopping;
    private volatile IOException failure;
    private Thread reader;
    private volatile int peak,left,right;
    private volatile long lastBlock;
    private int polls;
    private long ageSum,maxAge;
    int peak(){return SystemClock.elapsedRealtime()-lastBlock<100?peak:0;}
    synchronized int meter(){
        long age=SystemClock.elapsedRealtime()-lastBlock;
        if(lastBlock==0 || stopping)return 0;
        polls++;ageSum+=age;maxAge=Math.max(maxAge,age);
        if(age>=100)return 0;
        // Two 15-bit amplitudes plus a stereo flag, sampled atomically.
        return Math.min(32767,left) | (channels==2?(1<<30)|(Math.min(32767,right)<<15):0);
    }
    private void capture(){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        byte[] block=new byte[RATE/100*frameBytes];
        try{
            while(!stopping){
                int n=mic.read(block,0,block.length,AudioRecord.READ_BLOCKING);
                if(stopping)return;
                if(n<=0)throw new IOException("Microphone read failed "+n);
                int l=0,r=0;
                for(int i=0;i<n;i+=frameBytes){
                    int a=(block[i]&255)|(block[i+1]<<8);
                    l=Math.max(l,Math.abs(a));
                    if(channels==2){
                        int b=(block[i+2]&255)|(block[i+3]<<8);
                        r=Math.max(r,Math.abs(b));
                        if(a!=b)different++;
                    }
                }
                synchronized(this){
                    if(n>ring.length-used)throw new IOException("Microphone queue overflow");
                    int tail=(head+used)%ring.length;
                    int first=Math.min(n,ring.length-tail);
                    System.arraycopy(block,0,ring,tail,first);
                    System.arraycopy(block,first,ring,0,n-first);
                    used+=n;
                    // Instant attack and a short decay so transients survive a UI tick.
                    left=Math.max(Math.min(32768,Math.round(l*gain)),left*8/10);
                    right=Math.max(Math.min(32768,Math.round(r*gain)),right*8/10);
                    peak=Math.max(left,right);
                    lastBlock=SystemClock.elapsedRealtime();
                }
            }
        }catch(Exception e){if(!stopping)failure=new IOException("Microphone capture failed",e);}
    }
    private synchronized int readPcm(int bytes)throws IOException{
        if(failure!=null)throw failure;
        if(used<bytes)return 0;
        int first=Math.min(bytes,ring.length-head);
        System.arraycopy(ring,head,scratch,0,first);
        System.arraycopy(ring,0,scratch,first,bytes-first);
        head=(head+bytes)%ring.length;
        used-=bytes;
        return bytes;
    }
    private void stopReader(){
        if(reader==null)return;
        stopping=true;
        try{mic.stop();}catch(IllegalStateException ignored){}
        try{reader.join(500);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        reader=null;
    }
    private void applyGain(int bytes){
        for(int i=0;i<bytes;i+=2){
            int pcm=(scratch[i]&255)|(scratch[i+1]<<8);
            int v=Math.max(-32768,Math.min(32767,Math.round(pcm*gain)));
            scratch[i]=(byte)v;scratch[i+1]=(byte)(v>>8);
        }
    }
    void startRemote(RemoteLink link,String stem,int gainDb)throws Exception{
        openMic();
        remote=link.open("PCM",stem,"{\"channels\":"+channels+"}");
        start(0,null,gainDb);
    }
    private void openMic()throws IOException{
        for(int count:new int[]{2,1}){
            try{
                mic=new AudioRecord(MediaRecorder.AudioSource.CAMCORDER,RATE,
                    count==2?AudioFormat.CHANNEL_IN_STEREO:AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,4*RATE*2*count);
                mic.startRecording();
                if(mic.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING && mic.getChannelCount()==count){
                    channels=count;frameBytes=count*2;ring=new byte[4*RATE*frameBytes];
                    Log.i("TurtleCam","LiveMic channels="+channels);return;
                }
            }catch(IllegalArgumentException|IllegalStateException e){Log.w("TurtleCam","Mic route rejected",e);}
            if(mic!=null){mic.release();mic=null;}
        }
        throw new IOException("Microphone unavailable");
    }
    void start(int kbps,FileOutputStream sidecar,int gainDb)throws Exception{
        gain=(float)Math.pow(10,gainDb/20.0);
        if(mic==null)openMic();
        wav=sidecar;
        if(wav!=null)wav.write(header(0));
        else if(remote==null){
            MediaFormat f=format(kbps);
            codec=MediaCodec.createEncoderByType("audio/mp4a-latm");
            codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
        }
        reader=new Thread(this::capture,"LiveMic");
        reader.start();
    }
    static void impulseCheck(File file)throws Exception{
        TakeMux target=new TakeMux(new MediaMuxer(file.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4));
        try(SyncAudio audio=new SyncAudio()){
            audio.codec=MediaCodec.createEncoderByType("audio/mp4a-latm");
            audio.codec.configure(audio.format(128),null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            audio.codec.start();
            Log.i("TurtleCam","AAC codec "+audio.codec.getName());
            audio.attach(target,128);target.start();
            for(int i=0;i<24;i++){
                audio.scratch[1]=(byte)(i==8?100:0);
                audio.feed(2048,false);audio.written+=1024;
            }
            audio.feed(0,true);
            target.stop();
        }finally{target.release();}
        RawCheck.audio(file,true);
    }
    private MediaFormat format(int kbps){
        MediaFormat f=MediaFormat.createAudioFormat("audio/mp4a-latm",RATE,channels);
        f.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        f.setInteger(MediaFormat.KEY_BIT_RATE,kbps*1000);
        return f;
    }
    private long segmentOrigin;
    void reattach(TakeMux target,int kbps,long origin){
        int remaining=priming;
        attach(target,kbps);
        priming=remaining;
        segmentOrigin=origin;
    }
    void attach(TakeMux target,int kbps){
        mux=target;
        // Measured via impulseCheck on Android's AAC-LC implementation.
        priming="c2.android.aac.encoder".equals(codec.getName())?2:0;
        MediaFormat f=format(kbps);
        // AudioSpecificConfig for AAC-LC, 48 kHz, negotiated channel count.
        f.setByteBuffer("csd-0",ByteBuffer.wrap(new byte[]{0x11,(byte)(0x80 | channels<<3)}));
        track=mux.addTrack(f);
    }
    private byte[] header(long n){
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x46464952).putInt((int)n+36).putInt(0x45564157).putInt(0x20746d66)
            .putInt(16).putShort((short)1).putShort((short)channels).putInt(RATE).putInt(RATE*frameBytes)
            .putShort((short)frameBytes).putShort((short)16).putInt(0x61746164).putInt((int)n).array();
    }
    private static long samples(long ns){return Math.round(ns*(RATE/1e9));}
    void pump(long first,long end,boolean finish)throws Exception{
        if(origin<0){
            if(mic.getTimestamp(clock,AudioTimestamp.TIMEBASE_BOOTTIME)!=AudioRecord.SUCCESS){
                if(!finish)return;
                throw new IOException("Missing microphone clock");
            }
            origin=clock.framePosition+samples(first-clock.nanoTime);
            if(origin<0 || origin>=RATE*4)throw new IOException("Incompatible audio clock");
            Log.i("TurtleCam","Audio trim samples="+origin);
        }
        long target=samples(end-first);
        long deadline=SystemClock.elapsedRealtime()+1500;
        while(position<origin+target){
            int count=(int)Math.min(1024,position<origin?origin-position:origin+target-position);
            if(!finish && position>=origin && count<1024)break;
            int n=readPcm(count*frameBytes);
            if(n<0 || SystemClock.elapsedRealtime()>deadline)throw new IOException("Microphone stalled");
            if(n==0){if(!finish)break;SystemClock.sleep(2);continue;}
            if(position>=origin){
                applyGain(n);
                if(wav!=null){
                    if(written*frameBytes+n>0xffffffffL-36)throw new IOException("WAV length limit");
                    wav.write(scratch,0,n);
                }else if(remote!=null)remote.append(ByteBuffer.wrap(scratch,0,n));else feed(n,false);
                written+=n/frameBytes;
            }
            position+=n/frameBytes;
        }
        if(finish){
            long drift=mic.getTimestamp(clock,AudioTimestamp.TIMEBASE_BOOTTIME)==AudioRecord.SUCCESS?
                clock.framePosition+samples(first-clock.nanoTime)-origin:Long.MIN_VALUE;
            stopReader();
            if(polls>0)Log.i("TurtleCam","Meter polls="+polls+" meanBlockAgeMs="+(ageSum/(double)polls)+" maxBlockAgeMs="+maxAge);
            if(codec!=null)feed(0,true);
            if(remote!=null){long count=remote.finish();if(count!=written*frameBytes)throw new IOException("Laptop audio byte mismatch");Log.i("TurtleCam","Laptop confirmed audio bytes="+count);}
            Log.i("TurtleCam","Stereo differing frames="+different);
            Log.i("TurtleCam","Audio samples="+written+" packets="+packets+" clockDriftSamples="+drift);
        }
    }
    private void feed(int n,boolean eos)throws Exception{
        drain(false);
        int i=codec.dequeueInputBuffer(100000);
        if(i<0)throw new IOException("AAC input stalled");
        if(n>0)codec.getInputBuffer(i).put(scratch,0,n);
        codec.queueInputBuffer(i,0,n,written*1000000/RATE,eos?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
        drain(eos);
    }
    private void drain(boolean eos)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+2000;
        while(true){
            int i=codec.dequeueOutputBuffer(info,eos?10000:0);
            if(i==MediaCodec.INFO_TRY_AGAIN_LATER){
                if(!eos)return;
                if(SystemClock.elapsedRealtime()>deadline)throw new IOException("AAC drain timeout");
            }else if(i>=0){
                try{
                    if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                        if(priming>0){priming--;continue;}
                        if(eos && packets*1024>=written){
                            if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)return;
                            continue;
                        }
                        info.presentationTimeUs=Math.max(0,packets*1024L*1000000/RATE-segmentOrigin);
                        mux.writeSampleData(track,codec.getOutputBuffer(i),info);packets++;
                    }
                }finally{codec.releaseOutputBuffer(i,false);}
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)return;
            }
        }
    }
    public void close(){
        if(remote!=null){remote.close();remote=null;}
        stopReader();
        if(mic!=null){mic.release();mic=null;}
        if(codec!=null){codec.release();codec=null;}
        if(wav!=null){
            try(FileOutputStream file=wav){
                file.getChannel().position(0);
                file.write(header(written*frameBytes));file.getFD().sync();
            }catch(IOException e){Log.e("TurtleCam","WAV finalization failed",e);}
            wav=null;
        }
    }
}

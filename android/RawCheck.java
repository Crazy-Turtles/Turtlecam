package dev.turtle.cam;
import java.io.*;
import java.util.zip.CRC32;
import java.nio.*;
import android.util.Log;
import android.media.*;

final class RawCheck {
    static void audio(File file,boolean impulse)throws Exception{
        MediaExtractor ext=new MediaExtractor();
        MediaCodec decoder=null;
        try{
            ext.setDataSource(file.getAbsolutePath());
            int track=-1;
            long video=0;
            for(int i=0;i<ext.getTrackCount();i++){
                MediaFormat f=ext.getTrackFormat(i);
                if(f.getString(MediaFormat.KEY_MIME).startsWith("audio/"))track=i;
                else video=f.getLong(MediaFormat.KEY_DURATION);
            }
            if(track<0)throw new IOException("Missing audio");
            ext.selectTrack(track);
            MediaFormat f=ext.getTrackFormat(track);
            decoder=MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            decoder.configure(f,null,null,0);decoder.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            int frameBytes=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)*2;
            long last=-1,frames=0,peakAt=0,first=-1;
            int peak=0;
            boolean eos=false;
            long deadline=android.os.SystemClock.elapsedRealtime()+90000;
            while(true){
                if(android.os.SystemClock.elapsedRealtime()>deadline)throw new IOException("Audio decode timeout");
                if(!eos){
                    int i=decoder.dequeueInputBuffer(1000);
                    if(i>=0){
                        int n=ext.readSampleData(decoder.getInputBuffer(i),0);
                        eos=n<0;
                        long pts=eos?0:ext.getSampleTime();
                        if(!eos){
                            if(first<0)first=pts;
                            if(pts<=last)throw new IOException("Audio presentation order");
                            last=pts;ext.advance();
                        }
                        decoder.queueInputBuffer(i,0,Math.max(0,n),pts,eos?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
                    }
                }
                int j=decoder.dequeueOutputBuffer(info,1000);
                if(j<0)continue;
                if(impulse && info.size>0){
                    ByteBuffer data=decoder.getOutputBuffer(j).order(ByteOrder.LITTLE_ENDIAN);
                    for(int i=0;i<info.size;i+=2){
                        int value=Math.abs((int)data.getShort(info.offset+i));
                        if(value>peak){peak=value;peakAt=frames+i/frameBytes;}
                    }
                }
                frames+=info.size/frameBytes;
                decoder.releaseOutputBuffer(j,false);
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
            }
            if(impulse)Log.i("TurtleCam","AAC delay samples="+(peakAt-8192)+" peak="+peak);
            else Log.i("TurtleCam","AV check firstUs="+first+" decodedSamples="+frames+" videoUs="+video+" endDeltaUs="+(first+frames*1000000/48000-video));
        }finally{if(decoder!=null)decoder.release();ext.release();}
    }
    static void decode(File file,int expected){decode(file,expected,null,null);}
    static void decode(File file,int expected,android.content.Context context,android.net.Uri uri){
        long markers=0,checked=0;
        MediaExtractor extractor=new MediaExtractor();
        MediaCodec decoder=null;
        try{
            if(uri==null)extractor.setDataSource(file.getAbsolutePath());
            else extractor.setDataSource(context,uri,null);
            extractor.selectTrack(0);
            MediaFormat f=extractor.getTrackFormat(0);
            Log.i("TurtleCam","Saved track "+f);
            decoder=MediaCodec.createDecoderByType("video/hevc");
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010);
            decoder.configure(f,null,null,0);
            decoder.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            int decoded=0;
            boolean eos=false;
            long deadline=android.os.SystemClock.elapsedRealtime()+180000;
            long pts=-1;
            long maxGapUs=0;
            long payload=0;
            double priorEven=-1,priorOdd=-1;
            int lo=1024,hi=0,bits=0;
            while(true){
                if(android.os.SystemClock.elapsedRealtime()>deadline)throw new IOException("Decode timeout");
                if(!eos){
                    int i=decoder.dequeueInputBuffer(2000);
                    if(i>=0){
                        int n=extractor.readSampleData(decoder.getInputBuffer(i),0);
                        if(n>0)payload+=n;
                        eos=n<0;
                        decoder.queueInputBuffer(i,0,Math.max(0,n),eos?0:extractor.getSampleTime(),eos?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
                        if(!eos)extractor.advance();
                    }
                }
                int j=decoder.dequeueOutputBuffer(info,2000);
                if(j==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)Log.i("TurtleCam","Decoded format "+decoder.getOutputFormat());
                if(j<0)continue;
                if(info.size>0){
                    if(info.presentationTimeUs<=pts)throw new IOException("Presentation order");
                    if(pts>=0)maxGapUs=Math.max(maxGapUs,info.presentationTimeUs-pts);
                    pts=info.presentationTimeUs;
                    decoded++;
                    if(uri!=null && decoder.getOutputFormat().getInteger(MediaFormat.KEY_COLOR_FORMAT)==54){
                        MediaFormat layout=decoder.getOutputFormat();
                        int width=layout.getInteger("width"),height=layout.getInteger("height");
                        int stride=layout.getInteger("stride",width*2);
                        int base=info.offset+stride*layout.getInteger("slice-height",height);
                        ByteBuffer data=decoder.getOutputBuffer(j).duplicate().order(ByteOrder.LITTLE_ENDIAN);
                        // Count saturated chroma near the two display marker colors in P010.
                        if(base+(height/2-1)*stride+2*width<=data.limit()){
                            for(int y=0;y<height/2;y+=2)for(int x=0;x<width;x+=4){
                                int pos=base+y*stride+x*2;
                                int u=(data.getShort(pos)&65535)>>6,v=(data.getShort(pos+2)&65535)>>6;
                                if((u<308 && v>740) || (u>860 && Math.abs(v-512)<80))markers++;
                                checked++;
                            }
                        }
                    }
                    if((decoded==1 || decoded==2 || decoded==100) && decoder.getOutputFormat().getInteger(MediaFormat.KEY_COLOR_FORMAT)==54){
                        MediaFormat layout=decoder.getOutputFormat();
                        int width=layout.getInteger("width"),height=layout.getInteger("height");
                        int stride=layout.getInteger("stride",width*2);
                        ByteBuffer yPlane=decoder.getOutputBuffer(j).duplicate().order(ByteOrder.LITTLE_ENDIAN);
                        long[] sums=new long[2];
                        long[] edges=new long[2];
                        for(int row=0;row<height;row++){
                            for(int x=0;x<width;x+=8){
                                int value=(yPlane.getShort(info.offset+row*stride+x*2)&65535)>>6;
                                sums[row&1]+=value;
                                if(x<width/8 || x>=7*width/8)edges[row&1]+=value;
                            }
                        }
                        double even=sums[0]*16.0/(width*height),odd=sums[1]*16.0/(width*height);
                        Log.i("TurtleCam","Decoded sample="+decoded+" rowEven="+even+" rowOdd="+odd+" edgeMean="+(edges[0]+edges[1])*32.0/(width*height)
                            +" deltaEven="+(even-priorEven)+" deltaOdd="+(odd-priorOdd));
                        priorEven=even;priorOdd=odd;
                        if(Math.abs(even-odd)>20)throw new IOException("Row mismatch at "+decoded);
                        ByteBuffer data=decoder.getOutputBuffer(j).order(ByteOrder.LITTLE_ENDIAN);
                        for(int k=info.offset;k<info.offset+info.size/2;k+=512){
                            int v=(data.getShort(k)&65535)>>6;
                            lo=Math.min(lo,v);hi=Math.max(hi,v);bits|=1<<(v&3);
                        }
                    }
                }
                decoder.releaseOutputBuffer(j,false);
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
            }
            if(decoded!=expected)throw new IOException("Decoded "+decoded+" expected "+expected);
            if(uri!=null)Log.i("TurtleCam","Log marker candidates="+markers+" sampled="+checked);
            else if(extractor.getTrackCount()>1)audio(file,false);
            Log.i("TurtleCam","Decoded frames="+decoded+" maxGapUs="+maxGapUs+" payloadMbps="+payload*8.0/Math.max(1,pts+41667)+" lastUs="+pts+" min="+lo+" max="+hi+" lowBits="+bits);
        }catch(Exception e){Log.e("TurtleCam","Decode check failed",e);}
        finally{if(decoder!=null)decoder.release();extractor.release();}
    }
    private static native long verifyCompressed(String path);
    static void verify(File file){
        long result=verifyCompressed(file.getAbsolutePath());
        if(result<0){Log.e("TurtleCam","RAW decode or CRC failed");return;}
        Log.i("TurtleCam","Native decoded RAW frames="+(result>>>32)+" gap="+(result&0xffffffffL));
    }
}

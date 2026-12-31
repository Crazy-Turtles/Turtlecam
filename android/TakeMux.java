package dev.turtle.cam;

import android.media.*;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;

// Android generates codec sample descriptions including hvcC/avcC, colr and esds.
// The fragmented path writes encoded bytes directly to the destination. The
// reserved header is a free box until all payload and sample tables are durable.
final class TakeMux {
    // A free header of HEADER bytes is the uncommitted tail marker. Preserve its
    // payload as padding, never touch third-party files or ordinary MP4 recordings.
    static void recover(FileDescriptor descriptor)throws IOException{
        try(FileOutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(descriptor));
            FileInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor))){
            FileChannel channel=in.getChannel();
            long size=channel.size();
            if(size<28)return;
            ByteBuffer b=ByteBuffer.allocate(28);
            if(channel.read(b,0)!=28 || b.getInt(0)!=28 || b.getInt(4)!=0x66747970 || b.getInt(24)!=0x74636d32)return;
            int pairs=0;
            for(long pos=28;pos+8<=size;){
                b.clear().limit(8);
                if(channel.read(b,pos)!=8)return;
                int length=b.getInt(0),kind=b.getInt(4);
                if(kind==0x66726565 && length==HEADER && pairs>0 && size-pos<Integer.MAX_VALUE){
                    ByteBuffer tail=ByteBuffer.wrap(ints((int)(size-pos),0x66726565));
                    if(out.getChannel().write(tail,pos)!=8)throw new IOException("Short recovery marker");
                    out.getChannel().force(true);
                    Log.i("TurtleCam","Sealed fragmented movie after "+pairs+" fragments");
                    return;
                }
                if(length<8 || pos+length>size)return;
                if(kind==0x6d646174)pairs++;
                pos+=length;
            }
        }
    }
    private static final int HEADER=65536;
    private final FileDescriptor fd;
    private MediaMuxer normal;
    private final List<MediaFormat> formats=new ArrayList<>();
    private FileOutputStream output;
    private FileChannel file;
    private int rotation,seq;
    private long start=-1,first=-1;
    private boolean broken;
    private final List<Sample> samples=new ArrayList<>();
    private static final class Sample {
        long pts;
        int track,size,offset,flags;
    }
    TakeMux(MediaMuxer ordinary){normal=ordinary;fd=null;}
    TakeMux(FileDescriptor descriptor,boolean fragments)throws IOException{
        fd=descriptor;
        if(!fragments)normal=new MediaMuxer(fd,0);
    }
    boolean fragmented(){return normal==null;}
    void setOrientationHint(int angle){rotation=angle;if(normal!=null)normal.setOrientationHint(angle);}
    int addTrack(MediaFormat format){
        if(normal!=null)return normal.addTrack(format);
        formats.add(format);
        return formats.size()-1;
    }
    private static byte[] ints(int... nums){
        ByteBuffer b=ByteBuffer.allocate(4*nums.length);
        for(int n:nums)b.putInt(n);
        return b.array();
    }
    private static byte[] box(String name,byte[]... chunks){
        int size=8;
        for(byte[] data:chunks)size+=data.length;
        ByteBuffer b=ByteBuffer.allocate(size);
        b.putInt(size).put(name.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        for(byte[] data:chunks)b.put(data);
        return b.array();
    }
    private static byte[] child(byte[] parent,String name,int index)throws IOException{
        ByteBuffer b=ByteBuffer.wrap(parent);
        int type=ByteBuffer.wrap(name.getBytes(java.nio.charset.StandardCharsets.US_ASCII)).getInt();
        for(int i=8;i<=parent.length-8;){
            int len=b.getInt(i);
            if(len<8 || len>parent.length-i)break;
            if(b.getInt(i+4)==type && index--==0)return Arrays.copyOfRange(parent,i,i+len);
            i+=len;
        }
        throw new IOException("Missing "+name);
    }
    private byte[] init()throws IOException{
        File temp=File.createTempFile("turtle-init",".mp4");
        byte[] moov;
        try{
            MediaMuxer seed=new MediaMuxer(temp.getPath(),0);
            try{
                seed.setOrientationHint(rotation);
                for(MediaFormat f:formats)seed.addTrack(f);
                seed.start();
                for(int i=0;i<formats.size();i++){
                    MediaCodec.BufferInfo sample=new MediaCodec.BufferInfo();
                    sample.set(0,6,0,1);
                    seed.writeSampleData(i,ByteBuffer.wrap(new byte[]{0,0,0,1,38,1}),sample);
                }
                seed.stop();
            }finally{seed.release();}
            try(RandomAccessFile in=new RandomAccessFile(temp,"r")){
                while(true){
                    long pos=in.getFilePointer();
                    int len=in.readInt(),kind=in.readInt();
                    if(len<8 || pos+len>in.length())throw new IOException("Bad initialization segment");
                    if(kind==0x6d6f6f76){
                        if(len>2097152)throw new IOException("Oversized initialization");
                        moov=new byte[len];in.seek(pos);in.readFully(moov);break;
                    }
                    in.seek(pos+len);
                }
            }
        }finally{temp.delete();}
        List<byte[]> tracks=new ArrayList<>(),defaults=new ArrayList<>();
        byte[] mvhd=child(moov,"mvhd",0);
        if(mvhd[8]!=0)throw new IOException("Unsupported movie header");
        ByteBuffer.wrap(mvhd).putInt(20,1000000).putInt(24,0);
        tracks.add(mvhd);
        for(int i=0;i<formats.size();i++){
            byte[] trak=child(moov,"trak",i),tk=child(trak,"tkhd",0);
            byte[] media=child(trak,"mdia",0),md=child(media,"mdhd",0),handler=child(media,"hdlr",0);
            if(tk[8]!=0 || md[8]!=0 || ByteBuffer.wrap(handler).getInt(16)!=(i==0?0x76696465:0x736f756e))
                throw new IOException("Unexpected track layout");
            ByteBuffer.wrap(tk).putInt(20,i+1).putInt(28,0);
            ByteBuffer.wrap(md).putInt(20,1000000).putInt(24,0);
            byte[] minf=child(media,"minf",0);
            byte[] stsd=child(child(minf,"stbl",0),"stsd",0);
            byte[] table=box("stbl",stsd,box("stts",ints(0,0)),box("stsc",ints(0,0)),
                box("stsz",ints(0,0,0)),box("stco",ints(0,0)));
            byte[] info=box("minf",child(minf,i==0?"vmhd":"smhd",0),child(minf,"dinf",0),table);
            tracks.add(box("trak",tk,box("mdia",md,handler,info)));
            defaults.add(box("trex",ints(0,i+1,1,0,0,0)));
        }
        tracks.add(box("mvex",defaults.toArray(new byte[0][])));
        return box("moov",tracks.toArray(new byte[0][]));
    }
    void start(){
        if(normal!=null){normal.start();return;}
        try{
            byte[] header=init();
            output=new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd));
            file=output.getChannel();
            write(ByteBuffer.wrap(box("ftyp",ints(0x69736f36,1,0x69736f36,0x6d703431,0x74636d32))));
            write(ByteBuffer.wrap(header));
            file.force(true);
            Log.i("TurtleCam","Fragmented MP4 initialized");
        }catch(Exception e){
            Log.w("TurtleCam","Fragment initialization unavailable, using segmented MP4",e);
            try{
                if(output!=null){file.truncate(0);file.position(0);output.close();output=null;}
                normal=new MediaMuxer(fd,0);normal.setOrientationHint(rotation);
                for(MediaFormat f:formats)normal.addTrack(f);
                normal.start();
            }catch(IOException err){throw new UncheckedIOException(err);}
        }
    }
    private void write(ByteBuffer data)throws IOException{
        while(data.hasRemaining())if(file.write(data)<=0)throw new IOException("Short movie write");
    }
    private static int prefix(ByteBuffer data,int at){
        if(at+3>data.limit() || data.get(at)!=0 || data.get(at+1)!=0)return 0;
        if(data.get(at+2)==1)return 3;
        return at+4<=data.limit() && data.get(at+2)==0 && data.get(at+3)==1?4:0;
    }
    private void video(ByteBuffer data)throws IOException{
        int p=data.position(),prefix=prefix(data,p);
        if(prefix==0){write(data);return;}
        ByteBuffer size=ByteBuffer.allocate(4);
        while(prefix!=0){
            int begin=p+prefix;
            p=begin;
            while(p<data.limit() && prefix(data,p)==0)p++;
            if(begin==p)throw new IOException("Empty NAL");
            size.clear();size.putInt(p-begin).flip();write(size);
            write(data.duplicate().position(begin).limit(p));
            prefix=prefix(data,p);
        }
    }
    void writeSampleData(int track,ByteBuffer buffer,MediaCodec.BufferInfo info){
        if(normal!=null){normal.writeSampleData(track,buffer,info);return;}
        try{
            boolean key=track==0 && (info.flags&1)!=0;
            if(key && first>=0 && info.presentationTimeUs-first>=500000)finish(info.presentationTimeUs);
            if(start<0){
                start=file.position();
                write(ByteBuffer.wrap(ints(HEADER,0x66726565)));
                file.position(start+HEADER);
            }
            if(track==0 && first<0){
                if(!key)throw new IOException("First frame not sync");
                first=info.presentationTimeUs;
            }
            Sample sample=new Sample();
            sample.track=track;sample.pts=info.presentationTimeUs;
            sample.flags=track!=0 || key?0x02000000:0x01010000;
            sample.offset=Math.toIntExact(file.position()-start);
            ByteBuffer bytes=buffer.duplicate().position(info.offset).limit(info.offset+info.size);
            if(track==0)video(bytes);else write(bytes);
            sample.size=Math.toIntExact(file.position()-start-sample.offset);
            samples.add(sample);
            if(samples.size()>1750)throw new IOException("Keyframe interval exceeds fragment budget");
        }catch(IOException e){broken=true;throw new UncheckedIOException(e);}
    }
    private void finish(long next)throws IOException{
        if(start<0 || first<0 || broken)return;
        long end=file.position();
        List<byte[]> boxes=new ArrayList<>();
        boxes.add(box("mfhd",ints(0,++seq)));
        for(int i=0;i<formats.size();i++){
            List<Sample> stream=new ArrayList<>();
            for(Sample sample:samples)if(sample.track==i)stream.add(sample);
            if(stream.isEmpty())continue;
            long base=stream.get(0).pts;
            ByteArrayOutputStream runs=new ByteArrayOutputStream();
            for(int j=0;j<stream.size();j++){
                Sample s=stream.get(j);
                long duration=j+1<stream.size()?stream.get(j+1).pts-s.pts:
                    i==1?21333:next>s.pts?next-s.pts:j>0?s.pts-stream.get(j-1).pts:41667;
                if(duration<=0 || duration>Integer.MAX_VALUE)throw new IOException("Invalid sample duration");
                runs.write(box("trun",ints(0x701,1,s.offset,(int)duration,s.size,s.flags)));
            }
            boxes.add(box("traf",box("tfhd",ints(0x20000,i+1)),box("tfdt",ints(0x01000000,(int)(base>>>32),(int)base)),runs.toByteArray()));
        }
        byte[] moof=box("moof",boxes.toArray(new byte[0][]));
        int padding=HEADER-moof.length-8;
        if(padding<8)throw new IOException("Oversized fragment");
        file.position(start+8);
        write(ByteBuffer.wrap(moof,8,moof.length-8));
        write(ByteBuffer.wrap(ints(padding,0x66726565)));
        file.position(start+HEADER-8);
        write(ByteBuffer.wrap(ints(Math.toIntExact(end-start-HEADER+8),0x6d646174)));
        file.force(false);
        file.position(start);write(ByteBuffer.wrap(moof,0,8));file.force(true);
        file.position(end);
        samples.clear();first=start=-1;
    }
    void stop(){
        if(normal!=null){normal.stop();return;}
        try{finish(-1);}catch(IOException e){broken=true;throw new UncheckedIOException(e);}
    }
    void release(){
        if(normal!=null){normal.release();return;}
        if(output!=null)try{output.close();}catch(IOException e){Log.w("TurtleCam","Closing fragments",e);}
    }
}

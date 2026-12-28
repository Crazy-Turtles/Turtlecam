package dev.turtle.cam;

import android.app.*;
import android.content.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Log;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;

/** Serialized, lossless MP4 remux. Only published parts are inputs. */
public final class JoinService extends IntentService {
    public JoinService(){super("TurtleJoin");}
    static final class Take {
        final ArrayList<Uri> parts=new ArrayList<>();
        final ArrayList<Long> starts=new ArrayList<>();
        final String name;
        final boolean log;
        Take(String name,boolean log){this.name=name;this.log=log;}
        void add(Uri uri,long us){parts.add(uri);starts.add(us);}
        void finish(Context c,long reserve,long frames){
            if(parts.size()<2)return;
            long[] times=new long[starts.size()];
            for(int i=0;i<times.length;i++)times[i]=starts.get(i);
            try{
                c.startForegroundService(new Intent(c,JoinService.class)
                    .putParcelableArrayListExtra("parts",parts).putExtra("times",times)
                    .putExtra("frames",frames).putExtra("log",log).putExtra("name",name).putExtra("reserve",reserve));
            }catch(RuntimeException e){Log.w("TurtleCam","Cannot start join, parts retained",e);}
        }
    }
    private Notification notice(String text){
        return new Notification.Builder(this,"join").setContentTitle("TurtleCam")
            .setContentText(text).setSmallIcon(android.R.drawable.ic_menu_save).build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("join","Saving video",NotificationManager.IMPORTANCE_LOW));
        startForeground(23,notice("Joining video · keep storage available"));
        return super.onStartCommand(intent,flags,id);
    }
    @Override protected void onHandleIntent(Intent job){
        PowerManager.WakeLock lock=getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TurtleCam:Join");
        String result="Video joined";
        try{
            lock.acquire(3600000);
            join(job);
        }catch(Exception e){
            Log.w("TurtleCam","Join incomplete",e);
            result="Check saved parts · "+e.getMessage();
        }finally{
            if(lock.isHeld())lock.release();
        }
        Log.i("TurtleCam",result);
        try{getSystemService(NotificationManager.class).notify(24,notice(result));}
        catch(RuntimeException ignored){}
    }

    private static final class Track {
        final MessageDigest digest=MessageDigest.getInstance("SHA-256");
        long count,last=-1;
        Track()throws Exception{}
        void accept(ByteBuffer data,long pts)throws IOException{
            if(pts<=last)throw new IOException("Non-increasing timestamp");
            last=pts;count++;
            digest.update(data.duplicate());
        }
    }
    private long reserve;
    private void space(long size)throws IOException{
        if(Environment.getExternalStorageDirectory().getUsableSpace()<reserve+size+(64L<<20))
            throw new IOException("Insufficient merge space");
    }
    private void join(Intent job)throws Exception{
        ArrayList<Uri> parts=job.getParcelableArrayListExtra("parts",Uri.class);
        long[] times=job.getLongArrayExtra("times");
        reserve=job.getLongExtra("reserve",0);
        ContentResolver cr=getContentResolver();
        long length=0;
        for(Uri part:parts)try(ParcelFileDescriptor fd=cr.openFileDescriptor(part,"r")){
            if(fd.getStatSize()<=0)throw new IOException("Empty part");
            length+=fd.getStatSize();
        }
        space(length);
        boolean log=job.getBooleanExtra("log",false);
        ContentValues row=new ContentValues();
        row.put("_display_name","Joining_"+System.currentTimeMillis()+".mp4");
        row.put("mime_type","video/mp4");
        row.put("relative_path",log?"Download/TurtleCam":"Movies/TurtleCam");
        row.put("is_pending",1);
        Uri out=cr.insert(log?MediaStore.Downloads.EXTERNAL_CONTENT_URI:MediaStore.Video.Media.EXTERNAL_CONTENT_URI,row);
        if(out==null)throw new IOException("Cannot create video");
        boolean published=false;
        try{
            try(ParcelFileDescriptor fd=cr.openFileDescriptor(out,"rw")){
                MediaMuxer mux=new MediaMuxer(fd.getFileDescriptor(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                try{
                    for(int i=0;i<parts.size();i++)copy(parts.get(i),mux,i==0,times[i]);
                    mux.stop();
                }finally{mux.release();}
                fd.getFileDescriptor().sync();
            }
            Track[] original=tracks;
            copy(out,null,true,0);
            for(int i=0;i<tracks.length;i++){
                Track a=original[i],b=tracks[i];
                if(formats[i].getString("mime").startsWith("video/") && a.count!=job.getLongExtra("frames",-1))
                    throw new IOException("Incomplete video");
                if(a.count==0 || a.count!=b.count || Math.abs(a.last-b.last)>1000 ||
                   !Arrays.equals(a.digest.digest(),b.digest.digest()))throw new IOException("Sample verification failed");
                Log.i("TurtleCam","Verified join track="+i+" samples="+a.count+" lastUs="+a.last);
            }
            row.clear();
            row.put("_display_name",job.getStringExtra("name"));
            row.put("is_pending",0);
            if(cr.update(out,row,null,null)!=1)throw new IOException("Cannot publish");
            published=true;
            for(Uri part:parts)if(cr.delete(part,null,null)!=1)throw new IOException("Extra part retained");
        }finally{if(!published)getContentResolver().delete(out,null,null);}
    }
    private Track[] tracks;
    private MediaFormat[] formats;
    private ByteBuffer buffer=ByteBuffer.allocateDirect(1024*1024);
    private void copy(Uri uri,MediaMuxer mux,boolean first,long start)throws Exception{
        MediaExtractor reader=new MediaExtractor();
        try{
            reader.setDataSource(this,uri,null);
            int n=reader.getTrackCount();
            if(n<1 || n>2)throw new IOException("Unexpected tracks");
            if(first){
                tracks=new Track[n];
                if(mux!=null)formats=new MediaFormat[n];
            }
            if(formats.length!=n)throw new IOException("Track count changed");
            int audio=-1,rate=0;
            for(int i=0;i<n;i++){
                MediaFormat f=reader.getTrackFormat(i);
                String mime=f.getString("mime");
                if(first)tracks[i]=new Track();
                if(first && mux!=null){
                    formats[i]=f;
                    if(mime.startsWith("video/"))mux.setOrientationHint(f.getInteger("rotation-degrees",0));
                    f.removeKey("durationUs");
                    if(mux.addTrack(f)!=i)throw new IOException("Track order");
                }else if(!mime.equals(formats[i].getString("mime")))throw new IOException("Codec changed");
                if(mime.startsWith("audio/")){audio=i;rate=f.getInteger("sample-rate");}
                reader.selectTrack(i);
            }
            if(first && mux!=null)mux.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            while(reader.getSampleTrackIndex()>=0){
                int i=reader.getSampleTrackIndex();
                long size=reader.getSampleSize();
                if(size<=0 || size>64L<<20)throw new IOException("Invalid packet");
                if(buffer.capacity()<size)buffer=ByteBuffer.allocateDirect((int)size);
                buffer.clear();
                if(reader.readSampleData(buffer,0)!=size)throw new IOException("Short read");
                buffer.position(0).limit((int)size);
                // SyncAudio emits continuous AAC-LC blocks, even across muxer rollovers.
                long pts=mux!=null && i==audio?tracks[i].count*1024000000L/rate:start+reader.getSampleTime();
                tracks[i].accept(buffer,pts);
                if(mux!=null){
                    if(tracks[i].count%128==1)space(0);
                    info.set(0,(int)size,pts,reader.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC);
                    mux.writeSampleData(i,buffer,info);
                }
                reader.advance();
            }
        }finally{reader.release();}
    }
}

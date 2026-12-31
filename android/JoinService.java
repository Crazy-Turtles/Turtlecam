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
    private static SharedPreferences queue(Context c){return c.getSharedPreferences("join-v1",MODE_PRIVATE);}
    static int retry(Context c){
        int count=0;
        for(String name:queue(c).getAll().keySet()){
            try{enqueue(c,name);count++;}
            catch(RuntimeException e){Log.w("TurtleCam","Cannot resume join",e);}
        }
        return count;
    }
    private static void enqueue(Context c,String name){
        c.startForegroundService(new Intent(c,JoinService.class).putExtra("name",name));
    }
    private boolean restore(Intent job)throws Exception{
        String name=job.getStringExtra("name");
        String text=queue(this).getString(name,null);
        if(text==null)return false;
        org.json.JSONObject info=new org.json.JSONObject(text);
        if(info.has("output")){
            Uri out=Uri.parse(info.getString("output"));
            ContentResolver resolver=getContentResolver();
            boolean pending=false;
            try(android.database.Cursor row=resolver.query(out,new String[]{"is_pending","_display_name","owner_package_name"},null,null,null)){
                if(row==null)throw new IOException("Cannot check previous output");
                if(row.moveToFirst()){
                    if(!getPackageName().equals(row.getString(2)))throw new IOException("Previous output owner changed");
                    pending=row.getInt(0)==1;
                    if(pending){
                        if(!row.getString(1).contains("Joining_"))throw new IOException("Unexpected temporary output");
                    }else{
                        if(!name.equals(row.getString(1)))throw new IOException("Inspect previous output");
                        if(!queue(this).edit().remove(name).commit())throw new IOException("Cannot clear completed join");
                        return false;
                    }
                }
            }
            // Only discard the temporary destination. Recheck pending state at deletion.
            if(pending){
                if(resolver.delete(out,"is_pending=1 AND owner_package_name=?",new String[]{getPackageName()})!=1)
                    throw new IOException("Cannot remove previous pending join");
                Log.i("TurtleCam","Removed pending join id="+out.getLastPathSegment());
            }
            info.remove("output");
            if(!queue(this).edit().putString(name,info.toString()).commit())throw new IOException("Cannot reset join journal");
        }
        if(info.has("trim")){
            job.putExtra("edit",info.toString());
            return true;
        }
        org.json.JSONArray list=info.getJSONArray("parts");
        ArrayList<Uri> parts=new ArrayList<>();
        long[] times=new long[list.length()];
        for(int i=0;i<times.length;i++){
            parts.add(Uri.parse(list.getJSONArray(i).getString(0)));
            times[i]=list.getJSONArray(i).getLong(1);
        }
        job.putParcelableArrayListExtra("parts",parts).putExtra("times",times)
            .putExtra("frames",info.getLong("frames")).putExtra("log",info.getBoolean("log")).putExtra("reserve",info.getLong("reserve"));
        return true;
    }
    static void edit(Context c,Uri source,long start,long end,boolean mute,long floor,org.json.JSONObject grade,Lut lut)throws Exception{
        if(start<0 || end<=start)throw new IOException("Invalid trim range");
        String name="TurtleCam_"+System.currentTimeMillis()+"_edit.mp4";
        if(lut!=null)lut.save(new File(c.getFilesDir(),name+".lut"));
        String data=new org.json.JSONObject().put("grade",grade).put("lut",lut!=null).put("trim",source.toString()).put("in",start)
            .put("out",end).put("mute",mute).put("reserve",floor).toString();
        if(!queue(c).edit().putString(name,data).commit())throw new IOException("Cannot queue export");
        enqueue(c,name);
    }
    // Copy encoded samples. A decodable copy starts at the previous sync frame.
    private void trim(String name,org.json.JSONObject edit)throws Exception{
        ContentResolver resolver=getContentResolver();
        MediaExtractor input=new MediaExtractor();
        long start=edit.getLong("in"),end=edit.getLong("out");
        reserve=edit.getLong("reserve");
        try{
            input.setDataSource(this,Uri.parse(edit.getString("trim")),null);
            int picture=-1,sound=-1;
            for(int i=0;i<input.getTrackCount();i++){
                String type=input.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if(type.startsWith("video/"))picture=i;
                if(type.startsWith("audio/") && !edit.getBoolean("mute"))sound=i;
            }
            if(picture<0)throw new IOException("No video track");
            input.selectTrack(picture);
            MediaFormat video=input.getTrackFormat(picture);
            if(video.containsKey(MediaFormat.KEY_DURATION) && start>=video.getLong(MediaFormat.KEY_DURATION))
                throw new IOException("Start outside video");
            input.seekTo(start,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long origin=input.getSampleTime();
            if(origin<0 || origin>=end)throw new IOException("No decodable range");
            if(sound>=0 && !edit.has("grade")){
                input.selectTrack(sound);
                input.seekTo(origin,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            }
            space(0);
            ContentValues row=new ContentValues();
            row.put("_display_name","Joining_"+name);
            row.put("relative_path","Movies/TurtleCam");
            row.put("mime_type","video/mp4");
            row.put("is_pending",1);
            Uri dest=Objects.requireNonNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,row));
            if(!queue(this).edit().putString(name,edit.put("output",dest.toString()).toString()).commit())
                throw new IOException("Cannot journal export");
            int frames=0;
            try(ParcelFileDescriptor file=resolver.openFileDescriptor(dest,"rw")){
                MediaMuxer output=new MediaMuxer(file.getFileDescriptor(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                try{
                    if(edit.has("grade")){
                        try(Grade pipeline=new Grade()){
                            Lut lut=edit.optBoolean("lut")?Lut.restore(new File(getFilesDir(),name+".lut")):null;
                            org.json.JSONObject settings=edit.getJSONObject("grade");
                            settings.put("in",start).put("out",end);
                            frames=pipeline.render(input,picture,sound,output,settings,lut,reserve);
                            Log.i("TurtleCam","Graded frames="+frames);
                        }
                    }else{
                    output.setOrientationHint(video.getInteger(MediaFormat.KEY_ROTATION,0));
                    int v=output.addTrack(video),a=sound<0?-1:output.addTrack(input.getTrackFormat(sound));
                    output.start();
                    MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                    ByteBuffer data=ByteBuffer.allocateDirect(1048576);
                    while(input.getSampleTime()>=0 && input.getSampleTime()<end){
                        long pts=input.getSampleTime()-origin;
                        if(pts>=0){
                            boolean image=input.getSampleTrackIndex()==picture;
                            int flags=input.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC;
                            if(image && frames==0 && flags==0)throw new IOException("Missing keyframe");
                            long size=input.getSampleSize();
                            if(size<=0 || size>67108864)throw new IOException("Invalid packet");
                            if(data.capacity()<size)data=ByteBuffer.allocateDirect((int)size);
                            if(frames%32==0)space(size);
                            data.clear();
                            if(input.readSampleData(data,0)!=size)throw new IOException("Short sample");
                            info.set(0,(int)size,pts,flags);
                            output.writeSampleData(image?v:a,data,info);
                            if(image)frames++;
                        }
                        if(!input.advance())break;
                    }
                    if(frames==0)throw new IOException("No video frames");
                    output.stop();
                    }
                }finally{output.release();}
                file.getFileDescriptor().sync();
            }
            row.clear();row.put("_display_name",name);row.put("is_pending",0);
            if(resolver.update(dest,row,null,null)!=1)throw new IOException("Cannot publish edit");
            if(queue(this).edit().remove(name).commit() && edit.optBoolean("lut"))new File(getFilesDir(),name+".lut").delete();
        }finally{input.release();}
    }
    static final class Take {
        final ArrayList<Uri> parts=new ArrayList<>();
        final ArrayList<Long> starts=new ArrayList<>();
        final String name;
        final boolean log;
        Take(String name,boolean log){this.name=name;this.log=log;}
        void add(Uri uri,long us){parts.add(uri);starts.add(us);}
        void finish(Context c,long reserve,long frames){
            if(parts.size()<2)return;
            try{
                org.json.JSONArray list=new org.json.JSONArray();
                for(int i=0;i<parts.size();i++)list.put(new org.json.JSONArray().put(parts.get(i).toString()).put(starts.get(i).longValue()));
                String text=new org.json.JSONObject().put("parts",list).put("frames",frames).put("log",log).put("reserve",reserve).toString();
                if(!queue(c).edit().putString(name,text).commit())throw new IOException("Cannot save join");
                enqueue(c,name);
            }catch(Exception e){Log.w("TurtleCam","Cannot start join, parts retained",e);}
        }
    }
    private Notification notice(String text){
        return new Notification.Builder(this,"join").setContentTitle("TurtleCam")
            .setContentText(text).setSmallIcon(android.R.drawable.ic_menu_save).build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("join","Saving video",NotificationManager.IMPORTANCE_LOW));
        startForeground(23,notice("Saving video · keep storage available"));
        return super.onStartCommand(intent,flags,id);
    }
    @Override protected void onHandleIntent(Intent job){
        PowerManager.WakeLock lock=getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TurtleCam:Join");
        String result="Video joined";
        try{
            lock.acquire(3600000);
            if(!restore(job))return;
            if(job.hasExtra("edit")){
                trim(job.getStringExtra("name"),new org.json.JSONObject(job.getStringExtra("edit")));
                result="Edited copy saved";
            }else join(job);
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
        void accept(long pts)throws IOException{
            if(pts<=last)throw new IOException("Non-increasing timestamp");
            last=pts;count++;

        }
    }
    private long reserve;
    private void space(long size)throws IOException{
        if(Environment.getExternalStorageDirectory().getUsableSpace()<reserve+size+(64L<<20))
            throw new IOException("Insufficient merge space");
    }
    private long readNs,writeNs,syncNs;
    private final java.util.concurrent.atomic.AtomicLong hashNs=new java.util.concurrent.atomic.AtomicLong();
    private void hash(Track track,ByteBuffer packet){
        long t=System.nanoTime();
        track.digest.update(packet);
        hashNs.addAndGet(System.nanoTime()-t);
    }
    private void join(Intent job)throws Exception{
        long started=System.nanoTime();
        readNs=writeNs=syncNs=0;hashNs.set(0);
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
            String name=job.getStringExtra("name");
            SharedPreferences jobs=queue(this);
            String text=new org.json.JSONObject(jobs.getString(name,null)).put("output",out.toString()).toString();
            if(!jobs.edit().putString(name,text).commit())throw new IOException("Cannot journal output");
            Log.i("TurtleCam","Journaled join id="+out.getLastPathSegment()+" parts="+parts.size());
            try(ParcelFileDescriptor fd=cr.openFileDescriptor(out,"rw")){
                MediaMuxer mux=new MediaMuxer(fd.getFileDescriptor(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                try{
                    for(int i=0;i<parts.size();i++){
                        copy(parts.get(i),mux,i==0,times[i]);
                        if(i==0)Log.i("TurtleCam","Join first part written id="+out.getLastPathSegment());
                    }
                    mux.stop();
                }finally{mux.release();}
                long syncStart=System.nanoTime();fd.getFileDescriptor().sync();syncNs=System.nanoTime()-syncStart;
            }
            long verifyStart=System.nanoTime();
            Track[] original=tracks;
            copy(out,null,true,0);
            for(int i=0;i<tracks.length;i++){
                Track a=original[i],b=tracks[i];
                if(formats[i].getString("mime").startsWith("video/") && a.count!=job.getLongExtra("frames",-1))
                    throw new IOException("Incomplete video");
                if(a.count==0 || a.count!=b.count || Math.abs(a.last-b.last)>1000 ||
                   !Arrays.equals(a.digest.digest(),b.digest.digest()))throw new IOException("Sample verification failed");
                if(i==0)Log.i("TurtleCam","Join ms read="+readNs/1000000+" write="+writeNs/1000000+" sync="+syncNs/1000000+" hash="+hashNs.get()/1000000);
                Log.i("TurtleCam","Verified join track="+i+" samples="+a.count+" lastUs="+a.last);
            }
            row.clear();
            long publishStart=System.nanoTime();
            row.put("_display_name",job.getStringExtra("name"));
            row.put("is_pending",0);
            if(cr.update(out,row,null,null)!=1)throw new IOException("Cannot publish");
            long now=System.nanoTime();
            Log.i("TurtleCam","Join inputBytes="+length+" verifyMs="+(publishStart-verifyStart)/1000000+
                " publishMs="+(now-publishStart)/1000000+" totalMs="+(now-started)/1000000);
            published=true;
            if(!jobs.edit().remove(name).commit())throw new IOException("Joined, parts retained");
            for(Uri part:parts)if(cr.delete(part,null,null)!=1)throw new IOException("Extra part retained");
        }finally{if(!published)getContentResolver().delete(out,null,null);}
    }
    private Track[] tracks;
    private MediaFormat[] formats;
    // Let the extractor/muxer and SHA-256 consume the same direct packets concurrently.
    // Wait before reusing a slot and before comparing (or publishing) either digest.
    private final ByteBuffer[] buffers=new ByteBuffer[3];
    private final java.util.concurrent.Future<?>[] pending=new java.util.concurrent.Future<?>[3];
    private void await(int slot)throws Exception{
        if(pending[slot]!=null){pending[slot].get();pending[slot]=null;}
    }
    private void copy(Uri uri,MediaMuxer mux,boolean first,long start)throws Exception{
        MediaExtractor reader=new MediaExtractor();
        java.util.concurrent.ExecutorService hashes=java.util.concurrent.Executors.newSingleThreadExecutor();
        int slot=0;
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
                slot=(slot+1)%buffers.length;
                await(slot);
                // Keep unusually large keyframes out of the retained buffer pool.
                boolean large=size>4*1024*1024;
                if(!large && (buffers[slot]==null || buffers[slot].capacity()<size))
                    buffers[slot]=ByteBuffer.allocateDirect(Math.max(1024*1024,(int)size));
                ByteBuffer buffer=large?ByteBuffer.allocateDirect((int)size):buffers[slot];
                buffer.clear();
                long readStart=System.nanoTime();
                if(reader.readSampleData(buffer,0)!=size)throw new IOException("Short read");
                readNs+=System.nanoTime()-readStart;
                buffer.position(0).limit((int)size);
                // SyncAudio emits continuous AAC-LC blocks, even across muxer rollovers.
                long pts=mux!=null && i==audio?tracks[i].count*1024000000L/rate:start+reader.getSampleTime();
                Track track=tracks[i];
                track.accept(pts);
                ByteBuffer packet=buffer.duplicate();
                if(large || i==audio){
                    if(large && i!=audio)for(int j=0;j<pending.length;j++)await(j);
                    hash(track,packet);
                }else pending[slot]=hashes.submit(()->hash(track,packet));
                if(mux!=null){
                    if(tracks[i].count%128==1)space(0);
                    info.set(0,(int)size,pts,reader.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC);
                    long writeStart=System.nanoTime();mux.writeSampleData(i,buffer,info);writeNs+=System.nanoTime()-writeStart;
                }
                reader.advance();
            }
            for(int j=0;j<pending.length;j++)await(j);
        }finally{
            hashes.shutdown();
            reader.release();
            for(int j=0;j<pending.length;j++){
                if(pending[j]!=null){buffers[j]=null;pending[j]=null;}
            }
        }
    }
}

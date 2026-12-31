package dev.turtle.cam;

import android.media.Image;
import android.util.Log;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

// Transfer Image ownership instead of copying multi-megabyte buffers.
// The reader and descriptor must outlive finish(). Never drop a frame silently.
final class RawWriter {
    int cropHeight;
    private java.nio.ByteBuffer cropped(Image image){
        Image.Plane plane=image.getPlanes()[0];
        java.nio.ByteBuffer data=plane.getBuffer().duplicate();
        int top=(image.getHeight()-cropHeight)/2;
        data.position(data.position()+top*plane.getRowStride());
        return data.slice();
    }
    private final ThreadPoolExecutor io;
    private final int fd;
    private final android.os.ParcelFileDescriptor file;
    private final RemoteLink.Sink remote;
    private final ExecutorService compressors=Executors.newFixedThreadPool(2,r->new Thread(r,"RAW compression"));
    private final ArrayBlockingQueue<java.nio.ByteBuffer> buffers=new ArrayBlockingQueue<>(8);
    private final int frameCapacity;
    private static native int encode(java.nio.ByteBuffer source,java.nio.ByteBuffer target,int w,int h,int stride,long timestamp,boolean half,boolean quarter,boolean compress);
    private volatile boolean failed;
    private final AtomicInteger completed=new AtomicInteger();
    int savedFrames(){return completed.get();}
    private int peak;
    int queuePeak(){return peak;}
    private android.content.SharedPreferences journal;
    private String progressKey;
    private long nextCheckpoint;
    void journal(android.content.SharedPreferences prefs,android.net.Uri uri){
        journal=prefs;progressKey="rawProgress."+uri.getLastPathSegment();
        journal.edit().putString(progressKey,"0,0,0").apply();
    }
    // Serialized on the disk worker, after successful whole-frame writes only.
    private void committed(long timestamp){
        committedTimestamp=timestamp;
        int frames=completed.incrementAndGet();
        if(journal==null || timestamp<nextCheckpoint)return;
        nextCheckpoint=timestamp+1000000000L;
        try{
            long end=android.system.Os.lseek(file.getFileDescriptor(),0,android.system.OsConstants.SEEK_CUR);
            journal.edit().putString(progressKey,frames+","+timestamp+","+end).apply();
        }catch(android.system.ErrnoException e){Log.w("TurtleCam","RAW checkpoint unavailable",e);journal=null;}
    }
    private volatile long committedTimestamp;
    long committedTimestamp(){return committedTimestamp;}
    final int capacity;
    RawWriter(android.os.ParcelFileDescriptor file,RemoteLink.Sink remote,long bytes,long targetBytes,long budget){
        this.fd=file==null?-1:file.getFd();this.file=file;this.remote=remote;frameCapacity=(int)targetBytes;
        capacity=(int)Math.max(2,Math.min(12,(budget-3*bytes)/(bytes+targetBytes)));
        io=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(capacity),
            runnable->new Thread(runnable,"RAW disk"));
    }
    boolean failed(){return failed;}
    boolean enqueue(Image image,boolean packed,boolean half,boolean quarter,boolean compress){
        if(failed)return false;
        if(remote!=null || quarter || (compress && packed && !half))return enqueueCompressed(image,half,quarter,compress);
        try{
            io.execute(()->{
                try(Image owned=image){
                    if(failed)return;
                    Image.Plane p=owned.getPlanes()[0];
                    if(p.getPixelStride()!=(packed?0:2) ||
                        !Capture.appendRaw(fd,cropped(owned),owned.getWidth(),cropHeight,
                            p.getRowStride(),owned.getTimestamp(),packed,half,compress))failed=true;
                    else{committed(owned.getTimestamp());}
                }catch(RuntimeException e){failed=true;Log.e("TurtleCam","RAW write",e);}
            });
            peak=Math.max(peak,io.getQueue().size());
            return true;
        }catch(RejectedExecutionException e){return false;}
    }
    private int allocated;
    private boolean enqueueCompressed(Image image,boolean half,boolean quarter,boolean compress){
        java.nio.ByteBuffer buffer=buffers.poll();
        if(buffer==null){
            if(allocated>=Math.min(capacity,8))return false;
            try{buffer=java.nio.ByteBuffer.allocateDirect(frameCapacity);allocated++;}
            catch(OutOfMemoryError e){failed=true;return false;}
        }
        final java.nio.ByteBuffer target=buffer;
        final long timestamp=image.getTimestamp();
        Future<Integer> prepared=compressors.submit(()->{
            try(Image owned=image){
                Image.Plane p=owned.getPlanes()[0];
                if(p.getPixelStride()!=0)return -1;
                return encode(cropped(owned),target,owned.getWidth(),cropHeight,p.getRowStride(),owned.getTimestamp(),half,quarter,compress);
            }
        });
        // The buffer limit is below the I/O queue capacity. Submission order
        // defines the frame order even when compression finishes out of order.
        io.execute(()->{
            try{
                int length=prepared.get();
                if(failed)return;
                if(length<=0){failed=true;return;}
                target.position(0);target.limit(length);
                if(remote!=null){remote.append(target);committed(timestamp);return;}
                long start=android.system.Os.lseek(file.getFileDescriptor(),0,android.system.OsConstants.SEEK_CUR);
                try{
                    while(target.hasRemaining()){
                        if(android.system.Os.write(file.getFileDescriptor(),target)<=0)throw new java.io.IOException("Short RAW write");
                    }
                    committed(timestamp);
                }catch(Exception e){
                    android.system.Os.ftruncate(file.getFileDescriptor(),start);
                    throw e;
                }
            }catch(Exception e){failed=true;Log.e("TurtleCam","Compressed RAW write",e);}
            finally{target.clear();buffers.offer(target);}
        });
        peak=Math.max(peak,io.getQueue().size());
        return true;
    }
    int finish(Runnable progress){
        compressors.shutdown();
        io.shutdown();
        boolean interrupted=false;
        int previous=completed.get();
        long deadline=android.os.SystemClock.elapsedRealtime()+10000;
        while(!io.isTerminated() || !compressors.isTerminated()){
            if(android.os.SystemClock.elapsedRealtime()>=deadline){
                failed=true;
                Log.e("TurtleCam","RAW drain timeout, committed="+completed.get()+" timestamp="+committedTimestamp);
                if(interrupted)Thread.currentThread().interrupt();
                return -1;
            }
            int current=completed.get();
            if(current!=previous){
                previous=current;
                progress.run();
            }
            try{(io.isTerminated()?compressors:io).awaitTermination(1,TimeUnit.SECONDS);}
            catch(InterruptedException e){interrupted=true;}
        }
        if(interrupted)Thread.currentThread().interrupt();
        if(remote!=null){
            try{
                long count=remote.finish();
                if(count!=completed.get()){failed=true;Log.e("TurtleCam","Remote count mismatch "+count);}
                else Log.i("TurtleCam","Laptop confirmed frames="+count);
            }catch(Exception e){failed=true;Log.e("TurtleCam","Laptop finalization failed",e);}
            finally{remote.close();}
        }
        Log.i("TurtleCam","Disk writer peak="+peak+" capacity="+capacity+" completed="+completed+" failed="+failed);
        return completed.get();
    }
}

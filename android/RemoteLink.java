package dev.turtle.cam;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import android.util.Log;

/** Private transport endpoints. ADB forward/reverse carries traffic over the paired connection. */
final class RemoteLink implements AutoCloseable {
    private final Capture capture;
    private volatile long available=-1,reportedAt;
    long usableBytes(){
        return android.os.SystemClock.elapsedRealtime()-reportedAt<7000?available:-1;
    }
    private final String token;
    private ServerSocket listener;
    RemoteLink(Capture capture,String token){this.capture=capture;this.token=token;}
    void start()throws IOException{
        listener=new ServerSocket();
        listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),47652));
        new Thread(()->{
            while(!listener.isClosed()){
                try{Socket accepted=listener.accept();new Thread(()->handle(accepted),"Remote peer").start();}
                catch(IOException e){if(!listener.isClosed())Log.w("TurtleCam","Remote accept",e);}
            }
        },"Remote commands").start();
    }
    private final java.util.concurrent.atomic.AtomicBoolean viewing=new java.util.concurrent.atomic.AtomicBoolean();
    private void handle(Socket accepted){
                try(Socket peer=accepted){
                    peer.setSoTimeout(2000);
                    BufferedInputStream input=new BufferedInputStream(peer.getInputStream());
                    PrintWriter out=new PrintWriter(peer.getOutputStream(),true);
                    String request=line(input);
                    if(request==null || !request.startsWith(token+" ")){out.println("DENIED");return;}
                    String[] args=request.substring(token.length()+1).split(" ");
                    switch(args[0]){
                        case "BENCH":
                            if((capture.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0){out.println("DENIED");break;}
                            syntheticBandwidth();out.println("OK");break;
                        case "TEST":
                            if((capture.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0){out.println("DENIED");break;}
                            synthetic();out.println("OK");break;
                        case "LUT":
                            int length=Integer.parseInt(args[1]);
                            if(length<=0 || length>=16777216){out.println("INVALID");break;}
                            byte[] lut=input.readNBytes(length);
                            if(lut.length!=length){out.println("INVALID");break;}
                            capture.importRemoteLut(lut);out.println("OK");break;
                        case "LIVE_LOW": case "LIVE":
                            if(!viewing.compareAndSet(false,true))break;
                            try{capture.streamPreview(peer.getOutputStream(),"LIVE_LOW".equals(args[0]));}finally{viewing.set(false);}
                            break;
                        case "UI_CHECK":
                            out.println(capture.checkPanel(Integer.parseInt(args[1]))?"OK":"DENIED");break;
                        case "SPACE":
                            long bytes=Long.parseLong(args[1]);
                            if(bytes<0){out.println("INVALID");break;}
                            available=bytes;reportedAt=android.os.SystemClock.elapsedRealtime();
                            out.println("OK");break;
                        case "WATCH":out.println(capture.heartbeat());break;
                        case "SNAP":out.println(capture.snapshot());break;
                        case "CMD":
                            int cmd=Integer.parseInt(args[1]);
                            if(cmd<0 || (cmd>15 && cmd<1000) || (cmd>=10400 && cmd<100000) || cmd>300000){out.println("INVALID");break;}
                            capture.exchange(cmd);out.println("OK");break;
                        case "FOCUS":
                            int x=Integer.parseInt(args[1]),y=Integer.parseInt(args[2]);
                            if(x<0 || x>10000 || y<0 || y>10000){out.println("INVALID");break;}
                            capture.focusAt(x,y);out.println("OK");break;
                        default:out.println("INVALID");
                    }
                }catch(Exception e){if(!listener.isClosed())Log.w("TurtleCam","Remote command failed",e);}
    }
    private static String line(InputStream input)throws IOException{
        ByteArrayOutputStream text=new ByteArrayOutputStream();
        for(int n;(n=input.read())!=-1;){
            if(n=='\n')return text.toString("UTF-8");
            if(text.size()>=1024)throw new IOException("Control header too large");
            text.write(n);
        }
        return null;
    }
    private void syntheticBandwidth()throws IOException{
        String stem="TurtleCam_"+System.currentTimeMillis();
        int bytes=4096*3072*5/4;
        ByteBuffer frame=ByteBuffer.allocate(bytes+24).order(ByteOrder.LITTLE_ENDIAN);
        frame.put(new byte[]{'T','R','1','0'}).putInt(4096).putInt(3072);
        frame.position(bytes+24);frame.flip();
        long start=android.os.SystemClock.elapsedRealtime();
        try(Sink sink=open("RAW",stem,"{\"synthetic\":true,\"width\":4096,\"height\":3072}")){
            for(int i=1;i<=16;i++){
                frame.putLong(12,i*41666667L);
                java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(frame.array(),0,bytes+20);
                frame.putInt(bytes+20,(int)crc.getValue());frame.position(0);sink.append(frame);
            }
            if(sink.finish()!=16)throw new IOException("Synthetic bandwidth count");
        }
        Log.i("TurtleCam","Remote synthetic transport MB/s="+(16.0*bytes/Math.max(1,android.os.SystemClock.elapsedRealtime()-start)/1000));
    }
    private void synthetic()throws IOException{
        String stem="TurtleCam_"+System.currentTimeMillis();
        try(Sink sink=open("RAW",stem,"{\"synthetic\":true,\"width\":4,\"height\":2}")){
            for(int i=1;i<=3;i++){
                ByteBuffer frame=ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN);
                frame.put(new byte[]{'T','R','1','0'}).putInt(4).putInt(2).putLong(i*41666667L);
                for(int n=0;n<10;n++)frame.put((byte)n);
                java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(frame.array(),0,30);
                frame.putInt((int)crc.getValue());frame.flip();sink.append(frame);
            }
            if(sink.finish()!=3)throw new IOException("Synthetic frame count");
        }
        try(Sink pcm=open("PCM",stem,"{}")){
            pcm.append(ByteBuffer.allocate(4800));
            if(pcm.finish()!=4800)throw new IOException("Synthetic PCM count");
        }
        Log.i("TurtleCam","Remote synthetic RAW and PCM verified");
    }
    Sink open(String kind,String stem,String metadata)throws IOException{return new Sink(token,kind,stem,metadata);}
    public void close(){if(listener!=null)try{listener.close();}catch(IOException ignored){}}
    static final class Sink implements AutoCloseable {
        private SocketChannel channel;
        private Selector selector;
        private boolean finalized;
        private final boolean acknowledgeFrames;
        Sink(String token,String kind,String stem,String metadata)throws IOException{
            acknowledgeFrames="RAW".equals(kind);
            try{
                channel=SocketChannel.open();
                channel.socket().connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),47651),2000);
                channel.configureBlocking(false);
                selector=Selector.open();channel.register(selector,SelectionKey.OP_WRITE);
                send(ByteBuffer.wrap((token+" "+kind+" "+stem+" "+metadata+"\n").getBytes(StandardCharsets.UTF_8)));
                ByteBuffer status=ByteBuffer.allocate(1);read(status);
                if(status.array()[0]!=1)throw new IOException("Laptop rejected recording");
            }catch(IOException e){close();throw e;}
        }
        private void transfer(ByteBuffer buffer,boolean writing)throws IOException{
            long deadline=android.os.SystemClock.elapsedRealtime()+5000;
            channel.keyFor(selector).interestOps(writing?SelectionKey.OP_WRITE:SelectionKey.OP_READ);
            while(buffer.hasRemaining()){
                int n=writing?channel.write(buffer):channel.read(buffer);
                if(n<0)throw new IOException("Laptop disconnected");
                if(n>0){deadline=android.os.SystemClock.elapsedRealtime()+5000;continue;}
                long left=deadline-android.os.SystemClock.elapsedRealtime();
                if(left<=0)throw new IOException("Laptop connection stalled");
                selector.select(left);selector.selectedKeys().clear();
            }
        }
        private void send(ByteBuffer buffer)throws IOException{transfer(buffer,true);}
        private void read(ByteBuffer buffer)throws IOException{transfer(buffer,false);}
        void append(ByteBuffer data)throws IOException{
            int size=data.remaining();
            ByteBuffer length=ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(size);
            length.flip();send(length);send(data);
            if(acknowledgeFrames){ByteBuffer ack=ByteBuffer.allocate(1);read(ack);if(ack.array()[0]!=1)throw new IOException("Laptop rejected RAW frame");}
        }
        OutputStream output(){
            return new OutputStream(){
                private long bytes;
                private boolean closed;
                public void write(int val)throws IOException{write(new byte[]{(byte)val},0,1);}
                public void write(byte[] data,int offset,int length)throws IOException{
                    if(closed)throw new IOException("Remote output closed");
                    if(length>0){append(ByteBuffer.wrap(data,offset,length));bytes+=length;}
                }
                public void close()throws IOException{
                    if(closed)return;closed=true;
                    try{if(finish()!=bytes)throw new IOException("Laptop byte count mismatch");}
                    finally{Sink.this.close();}
                }
            };
        }
        long finish()throws IOException{
            if(finalized)throw new IOException("Remote already finalized");
            send(ByteBuffer.allocate(4));
            ByteBuffer ack=ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN);read(ack);ack.flip();
            long count=ack.getLong();if(count<0)throw new IOException("Laptop could not finalize");
            finalized=true;return count;
        }
        public void close(){
            try{if(channel!=null)channel.close();}catch(IOException ignored){}
            try{if(selector!=null)selector.close();}catch(IOException ignored){}
        }
    }
}

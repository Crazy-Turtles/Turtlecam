package dev.turtle.cam;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;
import java.util.regex.*;

final class ClipDng {
    private static native long nextFrame(int fd,ByteBuffer pixels);
    private static final Pattern NUMBER=Pattern.compile("-?\\d+(?:\\.\\d+)?(?:/\\d+)?");
    private static double[] numbers(String field,int count)throws IOException{
        double[] values=new double[count];
        Matcher match=NUMBER.matcher(field);
        for(int i=0;i<count;i++){
            if(!match.find())throw new IOException("Incomplete calibration");
            String[] parts=match.group().split("/");
            values[i]=Double.parseDouble(parts[0])/(parts.length==2?Double.parseDouble(parts[1]):1);
            if(!Double.isFinite(values[i]))throw new IOException("Invalid matrix");
        }
        return values;
    }
    private static List<String> columns(String line)throws IOException{
        if(line==null)throw new IOException("Missing shot metadata");
        List<String> fields=new ArrayList<>();
        StringBuilder field=new StringBuilder();
        boolean quoted=false;
        for(int i=0;i<line.length();i++){
            char ch=line.charAt(i);
            if(ch=='"')quoted=!quoted;
            else if(ch==',' && !quoted){fields.add(field.toString());field.setLength(0);}
            else field.append(ch);
        }
        fields.add(field.toString());
        if(quoted || fields.size()<18)throw new IOException("Malformed report");
        return fields;
    }
    private ByteBuffer header=ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
    private int count,external,strip;
    private void tag(int id,int kind,int... values){
        int size=kind<=2?1:kind==3?2:4;
        header.position(10+count++*12);
        header.putShort((short)id).putShort((short)kind).putInt(kind>=5?values.length/2:values.length);
        if(id==273)strip=header.position();
        boolean extra=size*values.length>4;
        if(extra){header.putInt(external);header.position(external);}
        for(int v:values){
            if(size==1)header.put((byte)v);
            else if(size==2)header.putShort((short)v);
            else header.putInt(v);
        }
        if(extra)external=(header.position()+3)&~3;
    }
    private void ratios(int id,int kind,double... values){
        int[] parts=new int[values.length*2];
        for(int i=0;i<values.length;i++){
            if(!Double.isFinite(values[i]) || Math.abs(values[i])>200000 || (kind==5 && values[i]<0))
                throw new IllegalArgumentException("Invalid colour metadata");
            parts[i*2]=(int)Math.round(values[i]*10000);
            parts[i*2+1]=10000;
        }
        tag(id,kind,parts);
    }
    private Map<Integer,double[]> profile;
    private static Map<Integer,double[]> readProfile(InputStream stream)throws IOException{
        byte[] data=stream.readNBytes(16777217);
        if(data.length>16777216 || data.length<10 || data[0]!=data[1] || data[0]!=73 && data[0]!=77)
            throw new IOException("Invalid DCP header");
        ByteBuffer b=ByteBuffer.wrap(data).order(data[0]==73?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
        int magic=b.getShort(2)&65535,offset=b.getInt(4);
        if((magic!=42 && magic!=0x4352) || offset<8 || offset>data.length-2)throw new IOException("Invalid DCP directory");
        int entries=b.getShort(offset)&65535;
        if(offset+2+12*entries>data.length)throw new IOException("Truncated DCP");
        Map<Integer,double[]> result=new HashMap<>();
        for(int i=0;i<entries;i++){
            int pos=offset+2+i*12,id=b.getShort(pos)&65535,kind=b.getShort(pos+2),n=b.getInt(pos+4),start=b.getInt(pos+8);
            if(result.containsKey(id))throw new IOException("Duplicate DCP entry");
            if(id==50778 || id==50779){
                if(kind!=3 || n!=1)throw new IOException("Invalid illuminant");
                result.put(id,new double[]{b.getShort(pos+8)&65535});
            }else if(id==50721 || id==50722 || id==50964 || id==50965){
                if(kind!=10 || n!=9 || start<0 || start>data.length-72)throw new IOException("Expected RGB DCP");
                double[] m=new double[9];
                for(int j=0;j<9;j++){
                    int d=b.getInt(start+j*8+4);
                    if(d<=0 || Math.abs(m[j]=b.getInt(start+j*8)/(double)d)>64)throw new IOException("Invalid DCP coefficient");
                }
                double det=m[0]*(m[4]*m[8]-m[5]*m[7])-m[1]*(m[3]*m[8]-m[5]*m[6])+m[2]*(m[3]*m[7]-m[4]*m[6]);
                if(Math.abs(det)<.000001)throw new IOException("Singular DCP matrix");
                result.put(id,m);
            }
        }
        if(!result.containsKey(50721)||!result.containsKey(50778)||result.containsKey(50722)!=result.containsKey(50779)
            || result.containsKey(50965)&&!result.containsKey(50722))throw new IOException("Incomplete RGB profile");
        return result;
    }
    private ByteBuffer directory(int w,int h,List<String> meta,long delta,boolean packed)throws IOException{
        byte[] shading=meta.size()>30 && !meta.get(30).isEmpty()?android.util.Base64.decode(meta.get(30),0):null;
        if(shading!=null){
            if(shading.length<8 || shading.length>4194312)throw new IOException("Invalid shading length");
            if(header.capacity()<shading.length+4096)header=ByteBuffer.allocate(shading.length+4096).order(ByteOrder.LITTLE_ENDIAN);
        }
        count=0;external=512;
        Arrays.fill(header.array(),(byte)0);
        header.clear();
        header.putShort((short)0x4949).putShort((short)42).putInt(8);
        int phase=Integer.parseInt(meta.get(10));
        int[] bayer={0,1,1,2};
        int angle=Integer.parseInt(meta.get(15));
        double green=(Double.parseDouble(meta.get(7))+Double.parseDouble(meta.get(8)))*.5;
        int illuminant=profile==null?Integer.parseInt(meta.get(16)):(int)profile.get(50778)[0];
        int white=Integer.parseInt(meta.get(12));
        double[] black=numbers(meta.get(11),4);
        if(meta.size()>23){
            try{
                int dynamic=Integer.parseInt(meta.get(23));
                double[] levels=numbers(meta.get(22),4);
                if(dynamic>0 && dynamic<=65535 && Arrays.stream(levels).allMatch(v->v>=0 && v<dynamic)){
                    white=dynamic;black=levels;
                }
            }catch(IOException|NumberFormatException ignored){}
        }
        if(white>65535)throw new IOException("Invalid white");
        for(int i=0;i<4;i++){
            if(black[i]<0 || black[i]>=white)throw new IOException("Invalid black");
            if(packed && white>1023)black[i]*=1023.0/white;
        }
        if(packed)white=Math.min(white,1023);
        if(phase<0 || phase>3 || white<=0 || green<=0)throw new IOException("Unsupported calibration");
        tag(254,4,0);
        tag(256,4,w);tag(257,4,h);tag(258,3,16);
        tag(259,3,1);tag(262,3,32803);
        tag(271,2,84,117,114,116,108,101,0);
        tag(272,2,84,117,114,116,108,101,67,97,109,0);
        tag(273,4,0);
        tag(274,3,new int[]{1,6,3,8}[angle/90]);
        tag(277,3,1);tag(278,4,h);tag(279,4,w*h*2);tag(284,3,1);
        tag(33421,3,2,2);
        tag(33422,1,bayer[phase],bayer[phase^1],bayer[phase^2],bayer[phase^3]);
        tag(50706,1,1,4,0,0);tag(50707,1,1,1,0,0);
        tag(50708,2,84,117,114,116,108,101,67,97,109,0);
        tag(50713,3,2,2);
        ratios(50714,5,black);
        tag(50717,4,white);
        tag(50719,4,0,0);tag(50720,4,w,h);
        ratios(50721,10,profile==null?numbers(meta.get(13),9):profile.get(50721));
        if(profile!=null && profile.containsKey(50722))ratios(50722,10,profile.get(50722));
        ratios(50728,5,green/Double.parseDouble(meta.get(6)),1,green/Double.parseDouble(meta.get(9)));
        tag(50778,3,illuminant);
        if(profile!=null){
            if(profile.containsKey(50779))tag(50779,3,(int)profile.get(50779)[0]);
            for(int id:new int[]{50964,50965})if(profile.containsKey(id))ratios(id,10,profile.get(id));
        }
        if(shading!=null){
            ByteBuffer src=ByteBuffer.wrap(shading);
            int rows=src.getInt(),cols=src.getInt(),height=Integer.parseInt(meta.get(29)),top=Integer.parseInt(meta.get(28));
            if(rows<2 || cols<2 || rows>512 || cols>512 || shading.length!=8+16*rows*cols ||
                top<0 || top%2!=0 || height<=2L*top)throw new IOException("Invalid gain map");
            int span=height-2*top;
            ByteBuffer map=ByteBuffer.allocate(4+4*(92+4*rows*cols)).putInt(4);
            for(int i=0;i<4;i++){
                map.putInt(9).putInt(0x01030000).putInt(1).putInt(76+4*rows*cols);
                for(int v:new int[]{i/2,i%2,h,w,0,1,2,2,rows,cols})map.putInt(v);
                map.putDouble((double)height/span/(rows-1)).putDouble(1.0/(cols-1)).putDouble(-(double)top/span).putDouble(0).putInt(1);
                for(int j=0;j<rows*cols;j++){
                    float gain=src.getFloat(8+16*j+4*(phase^i));
                    if(!Float.isFinite(gain)||gain<=0)throw new IOException("Invalid shading gain");
                    map.putFloat(gain);
                }
            }
            header.position(10+count++*12);
            header.putShort((short)51009).putShort((short)7).putInt(map.capacity()).putInt(external);
            header.position(external);header.put(map.array());external=header.position();
        }
        if(delta>0)ratios(51044,10,1e9/delta);
        header.putShort(8,(short)count);
        header.putInt(strip,external);
        header.position(0).limit(external);
        return header;
    }
    private static int srgb(double v){
        v=Math.max(0,Math.min(1,v));
        return (int)Math.round(255*(v<.0031308?12.92*v:1.055*Math.pow(v,1/2.4)-.055));
    }
    // Keep three rows of linear samples. The interpolation never changes the source mosaic.
    private static double shadingAt(ByteBuffer map,int x,int y,int w,int h,int top,int sensor,int channel){
        if(map==null)return 1;
        int rows=map.getInt(0),cols=map.getInt(4);
        double u=(x+.5)*(cols-1)/w,v=(top+(y+.5)*(sensor-2.0*top)/h)*(rows-1)/sensor;
        int a=(int)u,b=(int)v,offset=8+16*(b*cols+a)+4*channel;
        u-=a;v-=b;
        double upper=map.getFloat(offset)*(1-u)+map.getFloat(offset+16)*u;
        offset+=cols*16;
        return upper*(1-v)+(map.getFloat(offset)*(1-u)+map.getFloat(offset+16)*u)*v;
    }
    static android.graphics.Bitmap develop(ContentResolver resolver,Uri clip,Uri report,int frame,float ev,float warmth)throws Exception{
        try(ParcelFileDescriptor file=resolver.openFileDescriptor(clip,"r");
            BufferedReader rows=new BufferedReader(new InputStreamReader(resolver.openInputStream(report),"UTF-8"))){
            byte[] prefix=new byte[12];
            if(android.system.Os.pread(file.getFileDescriptor(),prefix,0,12,0)!=12)throw new IOException("Missing RAW header");
            ByteBuffer info=ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN);
            int w=info.getInt(4),h=info.getInt(8);
            if(w<=0 || h<=0 || (w|h)%2!=0 || (long)w*h>33554432)throw new IOException("Unsupported mosaic size");
            ByteBuffer pixels=ByteBuffer.allocateDirect(w*h*2).order(ByteOrder.LITTLE_ENDIAN);
            rows.readLine();
            List<String> row=null;
            for(int n=1;n<=frame;n++){
                long stamp=nextFrame(file.getFd(),pixels);
                if(stamp<=0)throw new IOException("Frame unavailable or corrupt");
                row=columns(rows.readLine());
                if(Integer.parseInt(row.get(0))!=n || Long.parseLong(row.get(1))!=stamp)throw new IOException("Misaligned metadata");
            }
            boolean packed=info.getInt(0)!=0x31305254;
            new ClipDng().directory(w,h,row,0,packed);
            int phase=Integer.parseInt(row.get(10));
            double[] black=numbers(row.get(11),4);
            double white=Double.parseDouble(row.get(12));
            if(row.size()>23 && !row.get(22).equals("null") && !row.get(22).isEmpty()){
                black=numbers(row.get(22),4);
                if(!row.get(23).equals("null") && !row.get(23).isEmpty())white=Double.parseDouble(row.get(23));
            }
            if(packed && white>1023){for(int j=0;j<4;j++)black[j]*=1023/white;white=1023;}
            double[] gains=new double[4];
            for(int j=0;j<4;j++)gains[j]=Double.parseDouble(row.get(6+j))*Math.pow(2,ev);
            gains[0]*=Math.pow(2,warmth);gains[3]*=Math.pow(2,-warmth);
            if(phase>=2){double swap=gains[1];gains[1]=gains[2];gains[2]=swap;}
            double[] matrix=numbers(row.get(24),9);
            ByteBuffer map=row.size()>30 && !row.get(30).isEmpty()?ByteBuffer.wrap(android.util.Base64.decode(row.get(30),0)):null;
            int top=map==null?0:Integer.parseInt(row.get(28)),sensor=map==null?h:Integer.parseInt(row.get(29));
            int[] line=new int[w];
            double[][] strip=new double[3][w];
            android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888);
            for(int next=0;next<=h;next++){
                if(next<h)for(int x=0;x<w;x++){
                    int site=2*(next&1)+(x&1),color=site^phase;
                    double sample=pixels.getShort(2*(next*w+x))&65535;
                    strip[next%3][x]=Math.max(0,(sample-black[site])/(white-black[site]))*gains[color]
                        *shadingAt(map,x,next,w,h,top,sensor,color);
                }
                if(next==0)continue;
                int y=next-1;
                double[] center=strip[y%3],up=strip[(y==0?1:y-1)%3],down=strip[(next==h?h-2:next)%3];
                for(int x=0;x<w;x++){
                    int left=x==0?1:x-1,right=x==w-1?w-2:x+1;
                    int site=(2*(y&1)+(x&1))^phase;
                    double horizontal=(center[left]+center[right])*.5,vertical=(up[x]+down[x])*.5;
                    double r,g,blue;
                    if(site==0 || site==3){
                        double diagonal=(up[left]+up[right]+down[left]+down[right])*.25;
                        r=site==0?center[x]:diagonal;
                        blue=site==3?center[x]:diagonal;
                        double dx=Math.abs(center[left]-center[right]),dy=Math.abs(up[x]-down[x]);
                        g=(horizontal*(dy+.001)+vertical*(dx+.001))/(dx+dy+.002);
                    }else{
                        g=center[x];r=site==1?horizontal:vertical;blue=site==1?vertical:horizontal;
                    }
                    line[x]=android.graphics.Color.rgb(srgb(matrix[0]*r+matrix[1]*g+matrix[2]*blue),
                        srgb(matrix[3]*r+matrix[4]*g+matrix[5]*blue),srgb(matrix[6]*r+matrix[7]*g+matrix[8]*blue));
                }
                bitmap.setPixels(line,0,w,0,y,w,1);
            }
            int degrees=Integer.parseInt(row.get(15));
            if(degrees==0)return bitmap;
            android.graphics.Matrix rotate=new android.graphics.Matrix();rotate.postRotate(degrees);
            return android.graphics.Bitmap.createBitmap(bitmap,0,0,w,h,rotate,true);
        }
    }
    static int export(ContentResolver resolver,Uri clip,Uri report,long reserve,Uri dcp)throws Exception{
        try(ParcelFileDescriptor file=resolver.openFileDescriptor(clip,"r");
            BufferedReader rows=new BufferedReader(new InputStreamReader(resolver.openInputStream(report),"UTF-8"))){
            FileDescriptor fd=file.getFileDescriptor();
            byte[] prefix=new byte[12];
            if(android.system.Os.pread(fd,prefix,0,12,0)!=12)throw new IOException("Missing RAW header");
            ByteBuffer info=ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN);
            int w=info.getInt(4),h=info.getInt(8);
            if(w<=0 || h<=0 || (w|h)%2!=0 || (long)w*h>33554432)throw new IOException("Unsupported mosaic size");
            ByteBuffer pixels=ByteBuffer.allocateDirect(w*h*2);
            ClipDng dng=new ClipDng();
            if(dcp!=null)try(InputStream stream=resolver.openInputStream(dcp)){dng.profile=readProfile(stream);}
            String directory="Download/TurtleCam/DNG_"+System.currentTimeMillis()+"/";
            rows.readLine();
            int index=0;
            long previous=0;
            for(;;){
                long ts=nextFrame(file.getFd(),pixels);
                if(ts==0 && index>0)return index;
                if(ts<=previous)throw new IOException("Invalid frame or CRC at "+index);
                List<String> row=columns(rows.readLine());
                if(Long.parseLong(row.get(1))!=ts)throw new IOException("Timestamp mismatch at "+index);
                ByteBuffer tags=dng.directory(w,h,row,previous==0?0:ts-previous,info.getInt(0)!=0x31305254);
                if(Environment.getExternalStorageDirectory().getUsableSpace()<reserve+pixels.capacity()+tags.remaining()+65536L)
                    throw new IOException("Reserve reached at "+index);
                ContentValues entry=new ContentValues();
                entry.put(MediaStore.Downloads.DISPLAY_NAME,String.format(Locale.ROOT,"frame_%07d.dng",index));
                entry.put(MediaStore.Downloads.RELATIVE_PATH,directory);
                entry.put(MediaStore.Downloads.MIME_TYPE,"image/x-adobe-dng");
                entry.put(MediaStore.Downloads.IS_PENDING,1);
                Uri output=Objects.requireNonNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,entry));
                try{
                    try(ParcelFileDescriptor dest=resolver.openFileDescriptor(output,"w");
                        FileChannel channel=new ParcelFileDescriptor.AutoCloseOutputStream(dest).getChannel()){
                        pixels.clear();
                        while(tags.hasRemaining())channel.write(tags);
                        while(pixels.hasRemaining())channel.write(pixels);
                    }
                    entry.clear();
                    entry.put(MediaStore.Downloads.IS_PENDING,0);
                    if(resolver.update(output,entry,null,null)!=1)throw new IOException("Publication failed");
                }catch(Exception error){resolver.delete(output,null,null);throw error;}
                previous=ts;
                index++;
            }
        }
    }
}

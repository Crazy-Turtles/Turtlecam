package dev.turtle.cam;

import java.io.*;
import java.nio.*;
import android.graphics.*;

final class Lut {
    String name="Imported LUT";
    private static short half(float v){return android.util.Half.toHalf(v);}
    static Lut display(int mode,int gamut)throws IOException{
        float[] inverse=new float[16],matrix=new float[16];
        matrix[15]=1;
        for(int i=0;i<9;i++)matrix[i/3*4+i%3]=RawEncoder.GAMUTS[gamut][i];
        if(!android.opengl.Matrix.invertM(inverse,0,matrix,0))throw new IOException("Invalid gamut");
        Lut lut=new Lut(33);lut.name=mode==6?"S-Log3 to Rec.709":mode==8?"LogC3 to Rec.709":"HLG to Rec.709";
        for(int z=0;z<33;z++)for(int y=0;y<33;y++)for(int x=0;x<33;x++){
            double[] v={x/32.,y/32.,z/32.};
            for(int i=0;i<3;i++){
                double t=v[i],code=t*1023;
                v[i]=mode==6?(code<171.21029469?(code-95)*.01125/76.21029469:.19*Math.pow(10,(code-420)/261.5)-.01):
                    mode==8?(t<=.1496582?(t-.092809)/5.367655:(Math.pow(10,(t-.385537)/.247190)-.052272)/5.555556):
                    (t<=.5?t*t/3:(Math.exp((t-.55991073)/.17883277)+.28466892)/12);
            }
            double r=v[0],g=v[1],b=v[2];
            for(int i=0;i<3;i++)v[i]=inverse[i]*r+inverse[i+4]*g+inverse[i+8]*b;
            for(double value:v)lut.pixels.putShort(half((float)Math.min(1,Math.max(0,value<.018?value*4.5:1.099*Math.pow(value,.45)-.099))));
            lut.pixels.putShort(half(1));
        }
        lut.pixels.flip();return lut;
    }
    final int size;
    final ByteBuffer pixels;
    final float[] minimum={0,0,0},maximum={1,1,1};
    Lut(int n) throws IOException {
        if(n<2 || n>65)throw new IOException();
        size=n;
        pixels=ByteBuffer.allocateDirect(n*n*n*8).order(ByteOrder.nativeOrder());
    }
    void save(File path)throws IOException{
        android.util.AtomicFile file=new android.util.AtomicFile(path);
        FileOutputStream out=file.startWrite();
        try{
            DataOutputStream encoded=new DataOutputStream(out);
            encoded.writeByte(255);encoded.writeByte(size);encoded.writeUTF(name);
            for(float v:minimum)encoded.writeFloat(v);
            for(float v:maximum)encoded.writeFloat(v);
            ByteBuffer source=pixels.asReadOnlyBuffer();
            source.rewind();
            byte[] data=new byte[source.remaining()];source.get(data);out.write(data);
            file.finishWrite(out);
        }catch(IOException e){file.failWrite(out);throw e;}
    }
    static Lut restore(File path)throws IOException{
        android.util.AtomicFile file=new android.util.AtomicFile(path);
        try(DataInputStream in=new DataInputStream(file.openRead())){
            int marker=in.readUnsignedByte();
            Lut lut=new Lut(marker==0 || marker==255?in.readUnsignedByte():marker);
            if(marker==255)lut.name=in.readUTF();
            if(marker==0 || marker==255){for(int i=0;i<3;i++)lut.minimum[i]=in.readFloat();for(int i=0;i<3;i++)lut.maximum[i]=in.readFloat();lut.validateDomain();}
            byte[] data=new byte[lut.pixels.capacity()/(marker==255?1:2)];
            in.readFully(data);
            if(in.read()!=-1)throw new IOException("Unexpected LUT data");
            if(marker==255)lut.pixels.put(data);else for(byte c:data)lut.pixels.putShort(half((c&255)/255f));lut.pixels.flip();
            return lut;
        }
    }
    private void validateDomain()throws IOException{for(int i=0;i<3;i++)if(!Float.isFinite(minimum[i]) || !Float.isFinite(maximum[i]) || maximum[i]<=minimum[i])throw new IOException("Invalid LUT domain");}
    private static short channel(String value)throws IOException{
        float v=Float.parseFloat(value);
        if(!Float.isFinite(v))throw new IOException();
        return half(Math.max(-65504,Math.min(65504,v)));
    }
    static void checkInterpolation()throws IOException{
        String ramp="LUT_1D_SIZE 2\n0 0 1\n1 1 0\n";
        Lut table=read(new ByteArrayInputStream(ramp.getBytes("UTF-8")));
        int offset=8*(65*65*16+65*32+48);
        if(table.pixels.getShort(offset)!=half(.75f) || table.pixels.getShort(offset+2)!=half(.5f)
            || table.pixels.getShort(offset+4)!=half(.75f))throw new IOException("LUT ramp mismatch");
        try{
            read(new ByteArrayInputStream("LUT_3D_SIZE 2\n0 0 0\n".getBytes("UTF-8")));
            throw new IllegalStateException("Incomplete LUT accepted");
        }catch(IOException expected){
            android.util.Log.i("TurtleCam","LUT shaper interpolation and incomplete cube checks passed");
        }
    }
    private float sample(float[] xyz,int c){
        float result=0;
        for(int corner=0;corner<8;corner++){
            float weight=1;
            int index=0;
            for(int i=2;i>=0;i--){
                float u=Math.min(1,Math.max(0,xyz[i]))*(size-1);
                int a=(int)u;
                boolean high=(corner&(1<<i))!=0;
                index=index*size+Math.min(size-1,a+(high?1:0));
                weight*=high?u-a:1-(u-a);
            }
            result+=weight*android.util.Half.toFloat(pixels.getShort(index*8+2*c));
        }
        return result;
    }
    static Lut read(InputStream input)throws IOException{
        byte[] bytes=new byte[16777216];
        int len=0,n;
        while(len<bytes.length && (n=input.read(bytes,len,bytes.length-len))>0)len+=n;
        if(len==0 || len==bytes.length)throw new IOException();
        if(bytes[0]==(byte)137){
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,len,opts);
            boolean hald=opts.outWidth==opts.outHeight;
            int level=(int)Math.round(Math.cbrt(opts.outWidth));
            if(hald && (level<2 || level*level*level!=opts.outWidth))throw new IOException("Hald dimensions");
            Lut lut=new Lut(hald?level*level:opts.outHeight);
            if(!hald && opts.outWidth!=lut.size*lut.size)throw new IOException();
            Bitmap b=BitmapFactory.decodeByteArray(bytes,0,len);
            for(int z=0;z<lut.size;z++)for(int y=0;y<lut.size;y++)for(int x=0;x<lut.size;x++){
                int index=(z*lut.size+y)*lut.size+x;
                int c=hald?b.getPixel(index%opts.outWidth,index/opts.outWidth):b.getPixel(z*lut.size+x,y);
                for(int shift:new int[]{16,8,0})lut.pixels.putShort(half(((c>>shift)&255)/255f));lut.pixels.putShort(half(1));
            }
            b.recycle();
            lut.pixels.flip();
            return lut;
        }
        BufferedReader reader=new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes,0,len),"UTF-8"));
        Lut lut=null;
        float[] lo={0,0,0},hi={1,1,1};
        float[][] one=null;int oneCount=0;
        String title="Imported LUT";
        for(String line;(line=reader.readLine())!=null;){
            int comment=line.indexOf('#');
            line=(comment<0?line:line.substring(0,comment)).trim();
            if(line.startsWith("TITLE ")){title=line.substring(6).replace("\"","").trim();continue;}
            if(line.isEmpty())continue;
            String[] v=line.split("\\s+");
            if(v[0].equals("LUT_1D_SIZE") && lut==null && one==null){int count=Integer.parseInt(v[1]);if(count<2 || count>4096)throw new IOException();one=new float[count][3];continue;}
            if(v[0].equals("LUT_3D_SIZE") && lut==null){lut=new Lut(Integer.parseInt(v[1]));continue;}
            if(v[0].equals("DOMAIN_MIN") || v[0].equals("DOMAIN_MAX")){
                if(v.length!=4)throw new IOException();
                for(int i=1;i<4;i++)(v[0].endsWith("MIN")?lo:hi)[i-1]=Float.parseFloat(v[i]);
                continue;
            }
            if(v[0].equals("LUT_3D_INPUT_RANGE") && v.length==3){java.util.Arrays.fill(lo,Float.parseFloat(v[1]));java.util.Arrays.fill(hi,Float.parseFloat(v[2]));continue;}
            if(one!=null && oneCount<one.length){if(v.length!=3)throw new IOException();for(int i=0;i<3;i++){float value=Float.parseFloat(v[i]);if(!Float.isFinite(value))throw new IOException();one[oneCount][i]=value;}oneCount++;continue;}
            if(lut==null || v.length!=3 || !lut.pixels.hasRemaining())throw new IOException();
            lut.pixels.putShort(channel(v[0])).putShort(channel(v[1])).putShort(channel(v[2])).putShort(half(1));
        }
        if(one!=null){
            if(oneCount!=one.length || lut!=null && lut.pixels.hasRemaining())throw new IOException("Incomplete shaper");
            Lut cube=lut;float[] shaped=new float[3];
            lut=new Lut(65);
            for(int z=0;z<65;z++)for(int y=0;y<65;y++)for(int x=0;x<65;x++){
                int[] coordinate={x,y,z};
                for(int c=0;c<3;c++){
                    float p=coordinate[c]*(one.length-1)/64f;int a=(int)p,b=Math.min(a+1,one.length-1);
                    float value=one[a][c]+(one[b][c]-one[a][c])*(p-a);
                    shaped[c]=value;
                }
                for(int c=0;c<3;c++)lut.pixels.putShort(half(cube==null?shaped[c]:cube.sample(shaped,c)));
                lut.pixels.putShort(half(1));
            }
        }
        if(lut==null || lut.pixels.hasRemaining())throw new IOException();
        lut.name=title;
        System.arraycopy(lo,0,lut.minimum,0,3);System.arraycopy(hi,0,lut.maximum,0,3);lut.validateDomain();
        lut.pixels.flip();
        return lut;
    }
}

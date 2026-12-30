package dev.turtle.cam;

public class FramingTest {
    static void check(Framing f,float x,float y){
        if(Math.abs(f.streamX-x)>.0001 || Math.abs(f.streamY-y)>.0001)
            throw new AssertionError(f.streamX+" x "+f.streamY);
    }
    public static void main(String[] args){
        check(new Framing(4f/3,1440,1080,4096,3072,4096,3072,false),1,1);
        check(new Framing(4f/3,1440,1080,4096,3072,1920,1080,false),1,.75f);
        check(new Framing(4f/3,1440,1080,4096,3072,3840,2160,true),.9375f,.703125f);
        check(new Framing(4f/3,1920,1080,4096,3072,3840,2160,true),.9375f,.9375f);
        check(new Framing(4f/3,1440,1080,4096,3072,4096,1712,false),1,1712f/3072);
        System.out.println("5 framing cases passed");
    }
}

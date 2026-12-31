package dev.turtle.cam;
import java.util.Arrays;
public final class ProfileTest {
    static void require(boolean valid){if(!valid)throw new AssertionError();}
    public static void main(String[] args){
        require(Profile.criticalBattery(3,false) && !Profile.criticalBattery(-1,false));
        require(!Profile.criticalBattery(3,true) && !Profile.criticalBattery(4,false));
        require(Profile.throttlePreview(false,2,Float.NaN));
        require(Profile.throttlePreview(false,0,.86f));
        require(Profile.throttlePreview(true,0,.71f) && !Profile.throttlePreview(false,0,.71f));
        require(!Profile.throttlePreview(true,0,.6f));
        require(Profile.lowerNativeRate(Arrays.asList(60,25,24,15),30,true)==24);
        require(Profile.lowerNativeRate(Arrays.asList(60,25,24,15),30,false)==25);
        require(Profile.lowerNativeRate(Arrays.asList(30,24),24,false)==0);
        require(Profile.snapAngle(0,359)==0 && Profile.snapAngle(0,59)==0);
        require(Profile.snapAngle(0,60)==90 && Profile.snapAngle(270,330)==0);
        require(Profile.snapAngle(180,240)==270 && Profile.snapAngle(90,150)==180);
        require(!Profile.sustained(999,1,24) && !Profile.sustained(995,5,24));
        require(Profile.sustained(990,10,24) && !Profile.sustained(210,5,24));
        require(!Profile.sustained(216,0,24) && Profile.sustained(214,2,24));
        require(Profile.lowerRaw(false,false,false)==1 && Profile.lowerRaw(false,true,false)==-1);
        require(Profile.lowerRaw(true,true,false)==2 && Profile.lowerRaw(true,true,true)==-1);
        require(!Profile.excessiveDrops(199,1) && Profile.excessiveDrops(198,1));
        require(Profile.autoShutter(25,1,5000000L,800,100,3200,1000,33333333)==20000000L);
        require(Profile.autoShutter(25,0,5000000L,100,100,3200,1000,33333333)==5000000L);
        require(Profile.autoShutter(25,2,5000000L,800,100,3200,1000,33333333)==16666666L);
        require(Profile.autoShutter(25,1,30000000L,3200,100,3200,1000,33333333)==30000000L);
        require(Profile.noise(1080,30)==50 && Profile.noise(2160,24)==0 && Profile.noise(1080,60)==0);
        require(Profile.risk(Float.NaN,false,500,10)==0 && Profile.risk(.86f,false,500,10)==1);
        require(Profile.risk(.2f,false,149,10)==2 && Profile.risk(.2f,true,100,10)==3);
        for(int i=0;i<9;i++){
            int[] migration=Profile.migrate(i+2,1,0,true);
            require(Arrays.equals(migration,new int[]{5,1,i}));
            require(Profile.output(migration[0],migration[1],migration[2])==i+2);
        }
        for(int raw=0;raw<2;raw++){
            require(Profile.output(4,raw,7)==raw);
            require(Profile.migrate(raw,1,0,true)[1]==raw);
        }
        require(Profile.migrate(1,1,0,false)[1]==0);
        require(Profile.migrate(-1,0,0,true)[0]==0);
        require(Profile.migrate(1,0,2,true)[0]==3);
        require(Profile.suggested(0)==2 && Profile.suggested(2)==0);
        for(int i=9;i<=12;i++){
            require(Profile.output(Profile.LOG,0,i)==i+2);
            require(Profile.suggested(i)==new int[]{6,1,8,1}[i-9]);
        }
        require(Profile.CURVE.length==24 && Profile.GAMUT.length==14);
        require(Profile.suffix(0,9).equals("_SLog3_SGamut3.mp4"));
        require(Profile.suffix(0,2).equals("_SLog3_SGamut3Cine.mp4"));
        require(Profile.suffix(5,Profile.suggested(5)).equals("_LogC3_AWG3.mp4"));
        for(int i=13;i<Profile.CURVE.length;i++){
            require(Profile.suggested(i)==new int[]{10,11,0,0,12,12,13,7,4,1,9}[i-13]);
            require(Profile.output(Profile.LOG,0,i)==i+2);
        }
        long prior=-1;
        int kept=0;
        for(int i=0;i<300;i++){
            long tick=Profile.slot25(0,i*1000000000L/30);
            if(tick==prior)continue;
            require(tick==kept*40000000L);
            prior=tick;kept++;
        }
        require(kept==250);
        System.out.println("Profile output, migration and gamut suggestions passed");
    }
}

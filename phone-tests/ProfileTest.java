package dev.turtle.cam;
import java.util.Arrays;
public final class ProfileTest {
    static void require(boolean valid){if(!valid)throw new AssertionError();}
    public static void main(String[] args){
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

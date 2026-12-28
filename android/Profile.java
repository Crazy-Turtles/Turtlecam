package dev.turtle.cam;

/** Stable preference IDs. Output numbers also identify existing benchmark profiles. */
final class Profile {
    static final int VIDEO=0, PHOTO=1, BURST=2, INTERVAL=3, RAW=4, LOG=5;
    // Nearest 40 ms output tick. Leave missing ticks empty so audio stays synchronized.
    static long slot25(long first,long ts){
        return first+((ts-first+20000000L)/40000000L)*40000000L;
    }
    static int output(int mode,int raw,int transfer){
        return mode==LOG?2+transfer:mode==RAW?raw:0;
    }
    // Append only. Values are persisted on phones and used by paired laptops.
    static final String[] GAMUT={"BT2020","BT709","SGamut3Cine","AWG3","AP1","DWG","AWG4","P3D65","AdobeRGB",
        "SGamut3","VGamut","REDWideGamutRGB","CinemaGamut","BMDWideGamut"};
    static final String[] CURVE={"SLog3","HLG","PQ1000","Rec709","Linear","LogC3","AppleLog","ACEScct","DI","LogC4","sRGB","Gamma22","Gamma24",
        "VLog","Log3G10","FLog","FLog2","CanonLog2","CanonLog3","FilmGen5","Gamma26"};
    static final int[] DEFAULT_SPACE={2,0,0,1,0,3,0,4,5,6,1,8,1,10,11,0,0,12,12,13,7};
    static String suffix(int transfer,int space){
        return "_"+CURVE[transfer]+"_"+GAMUT[space]+".mp4";
    }
    static int suggested(int transfer){
        return DEFAULT_SPACE[transfer];
    }
    static int[] migrate(int old,int continuous,int interval,boolean ten){
        int mode=continuous==1?(old>=2?LOG:RAW):interval>0?INTERVAL:VIDEO;
        return new int[]{mode,old==0?0:ten?1:0,old>=2 && old<=10?old-2:0};
    }
}

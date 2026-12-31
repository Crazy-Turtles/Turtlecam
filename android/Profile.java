package dev.turtle.cam;

/** Stable preference IDs. Output numbers also identify existing benchmark profiles. */
final class Profile {
    static final int VIDEO=0, PHOTO=1, BURST=2, INTERVAL=3, RAW=4, LOG=5;
    // Nearest 40 ms output tick. Leave missing ticks empty so audio stays synchronized.
    static long slot25(long first,long ts){
        return first+((ts-first+20000000L)/40000000L)*40000000L;
    }
    // Preserve metered brightness while trading excess gain for exposure time.
    // 180 degrees at 25p is 20 ms, two full cycles of 50 Hz lighting ripple.
    static long autoShutter(int fps,int flicker,long ns,int iso,int minIso,int maxIso,long minNs,long maxNs){
        long half=500000000L/fps;
        long cycle=flicker==2?8333333L:flicker==1 || fps==25?10000000L:0;
        long target=cycle==0 || cycle>half?half:(half/cycle)*cycle;
        long light=ns*iso;
        long value=Math.min(light/minIso,Math.max(target,light/maxIso));
        // Don't shorten a longer low-light exposure just to increase gain.
        if(fps!=25 && ns>target)value=ns;
        return Math.max(minNs,Math.min(value,Math.min(maxNs,1000000000L/fps)));
    }
    static int snapAngle(int previous,int measured){
        int delta=(measured-previous+540)%360-180;
        return Math.abs(delta)<60?previous:((measured+45)/90*90)%360;
    }
    static boolean sustained(int saved,int missed,int fps){
        return fps>0 && saved+(long)missed>=9L*fps && excessiveDrops(saved,missed);
    }
    static int lowerRaw(boolean packed,boolean half,boolean quarter){
        return quarter || half && !packed ? -1 : half ? 2 : 1;
    }
    static boolean excessiveDrops(int saved,int missed){
        return missed*200L>saved+(long)missed;
    }
    static int noise(int height,int fps){
        return (height==1080 || height==720) && fps<=30?50:0;
    }
    static boolean criticalBattery(int percent,boolean charging){
        return !charging && percent>=0 && percent<=3;
    }
    static boolean throttlePreview(boolean active,int thermal,float forecast){
        if(thermal>=2 || forecast>=.85f)return true;
        return active && (thermal>0 || forecast>.65f);
    }
    static int lowerNativeRate(Iterable<Integer> rates,int current,boolean converted25){
        int best=0;
        for(int rate:rates)if(rate>best && rate<current && !(converted25 && rate==25))best=rate;
        return best;
    }
    static int risk(float heat,boolean moderate,long bytes,long bytesPerSecond){
        return (moderate || heat>=.85f?1:0) | (bytesPerSecond>0 && bytes<15*bytesPerSecond?2:0);
    }
    static int output(int mode,int raw,int transfer){
        return mode==LOG?2+transfer:mode==RAW?raw:0;
    }
    // Append only. Values are persisted on phones and used by paired laptops.
    static final String[] GAMUT={"BT2020","BT709","SGamut3Cine","AWG3","AP1","DWG","AWG4","P3D65","AdobeRGB",
        "SGamut3","VGamut","REDWideGamutRGB","CinemaGamut","BMDWideGamut"};
    static final String[] CURVE={"SLog3","HLG","PQ1000","Rec709","Linear","LogC3","AppleLog","ACEScct","DI","LogC4","sRGB","Gamma22","Gamma24",
        "VLog","Log3G10","FLog","FLog2","CanonLog2","CanonLog3","FilmGen5","Gamma26","ACEScc","Cineon","SLog2"};
    static final int[] DEFAULT_SPACE={2,0,0,1,0,3,0,4,5,6,1,8,1,10,11,0,0,12,12,13,7,4,1,9};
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

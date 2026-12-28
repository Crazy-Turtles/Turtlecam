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
    static int suggested(int transfer){
        return new int[]{2,0,0,1,0,3,0,4,5,6,1,8,1}[transfer];
    }
    static int[] migrate(int old,int continuous,int interval,boolean ten){
        int mode=continuous==1?(old>=2?LOG:RAW):interval>0?INTERVAL:VIDEO;
        return new int[]{mode,old==0?0:ten?1:0,old>=2 && old<=10?old-2:0};
    }
}

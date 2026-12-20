package replay.app;

/** Bounded device-local presentation settings (no lyric or account data). */
public final class LyricsAppearancePolicy {
    private LyricsAppearancePolicy(){}
    public static final int MIN_SIZE=16,MAX_SIZE=40,DEFAULT_SIZE=24;
    public static final int MIN_WIDTH=60,MAX_WIDTH=100,DEFAULT_WIDTH=100;
    public static int size(int v){return Math.max(MIN_SIZE,Math.min(MAX_SIZE,v));}
    public static int width(int v){return Math.max(MIN_WIDTH,Math.min(MAX_WIDTH,v));}
    public static int font(int v){return v>=0&&v<=2?v:0;}
    public static int align(int v){return v>=0&&v<=3?v:0;}
    public static int spacing(int v){return v>=0&&v<=2?v:1;}
}

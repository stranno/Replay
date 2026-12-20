package replay.app;

public final class LyricsAppearancePolicyTest {
    private static void require(boolean value,String label){
        if(!value)throw new AssertionError(label);
    }
    public static void main(String[] args){
        require(LyricsAppearancePolicy.size(-100)==16&&LyricsAppearancePolicy.size(900)==40,"size limits");
        require(LyricsAppearancePolicy.size(24)==24,"default size");
        require(LyricsAppearancePolicy.width(0)==60&&LyricsAppearancePolicy.width(200)==100,"block limits");
        require(LyricsAppearancePolicy.width(85)==85,"custom block");
        require(LyricsAppearancePolicy.font(2)==2&&LyricsAppearancePolicy.font(5)==0,"font fallback");
        require(LyricsAppearancePolicy.align(3)==3&&LyricsAppearancePolicy.align(-1)==0,"alignment fallback");
        require(LyricsAppearancePolicy.spacing(0)==0&&LyricsAppearancePolicy.spacing(9)==1,"spacing fallback");
        System.out.println("Lyrics appearance bounds OK");
    }
}

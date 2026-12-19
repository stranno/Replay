package replay.app;

/** Bounded, network-aware idle enrichment policy. No unlimited file requests. */
public final class MetadataPolicy {
    public static final int SLOTS=4;
    public static final long CAP=8L*1024*1024;
    public static final long FIRST=64L*1024;
    private static final long MAX_GROWTH=256L*1024;
    private MetadataPolicy(){}
    public static boolean networkAllowed(boolean wifi,boolean mobile,boolean allowMobile){
        return wifi||(mobile&&allowMobile);
    }
    public static long nextLimit(long available,long needed,long ceiling){
        if(ceiling<=0||available>=ceiling||needed>ceiling)return 0;
        long growth=Math.max(FIRST,Math.min(MAX_GROWTH,available/2));
        long wanted=Math.max(needed,available+growth);
        long rounded=((wanted+FIRST-1)/FIRST)*FIRST;
        return Math.min(ceiling,rounded);
    }
    public static boolean deferRemainder(boolean finishing,String album){
        return !finishing&&album!=null&&!album.trim().isEmpty();
    }
}

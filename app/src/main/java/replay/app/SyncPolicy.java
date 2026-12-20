package replay.app;

/** Separate remote reconciliation from publication; keep compact snapshots bounded. */
public final class SyncPolicy {
    private SyncPolicy() {}
    public static final long PUBLISH_INTERVAL_MS=30*60*1000L;
    public static final long PENDING_RETRY_MS=10*60*1000L;
    public static final int COMPACT_AT=8, SMALL_SNAPSHOT_BYTES=1024*1024;
    public static boolean publicationDue(long now,long lastUpload,boolean manual){
        return manual||lastUpload<=0||now<lastUpload||now-lastUpload>=PUBLISH_INTERVAL_MS;
    }
    public static boolean checkpointDue(int documents,boolean hasCheckpoint,boolean dirty,boolean due,boolean manual){
        if(documents>=3&&(!hasCheckpoint||manual))return true; // migrate old journals promptly
        if(documents>=COMPACT_AT&&(due||manual))return true;
        return due&&dirty;
    }
    /** An equal version must contain the same value; newer versions supersede it. */
    public static boolean dominates(long winnerTime,String winnerDevice,String winnerValue,long oldTime,String oldDevice,String oldValue){
        if(winnerTime!=oldTime)return winnerTime>oldTime;
        int order=winnerDevice.compareTo(oldDevice);
        return order>0||(order==0&&winnerValue.equals(oldValue));
    }
    public static boolean canPrune(long candidate,long replacement,long backup){
        return candidate>0&&replacement>candidate&&candidate!=backup;
    }
}

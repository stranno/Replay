package replay.app;

public final class SyncPolicyTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
    public static void main(String[] args) {
        long now=36000000L, interval=SyncPolicy.PUBLISH_INTERVAL_MS;
        check(!SyncPolicy.publicationDue(now,now-300000L,false));
        check(SyncPolicy.publicationDue(now,now-interval,false));
        check(SyncPolicy.publicationDue(now,now,true));
        check(SyncPolicy.publicationDue(now,0,false));
        check(SyncPolicy.checkpointDue(41,false,false,false,false));
        check(!SyncPolicy.checkpointDue(2,true,true,false,false));
        check(SyncPolicy.checkpointDue(2,true,true,true,false));
        check(!SyncPolicy.checkpointDue(2,true,false,true,false));
        check(SyncPolicy.checkpointDue(8,true,false,true,false));
        check(SyncPolicy.checkpointDue(3,true,false,false,true));
        int removed=0;
        for(long i=1;i<=41;i++)if(SyncPolicy.canPrune(i,42,41))removed++;
        check(removed==40);
        check(!SyncPolicy.canPrune(0,42,41));
        check(!SyncPolicy.canPrune(42,42,41));
        check(!SyncPolicy.canPrune(43,42,41));
        check(!SyncPolicy.canPrune(41,42,41));
    }
}

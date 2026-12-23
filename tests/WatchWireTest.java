import replay.wire.WatchWire;
public class WatchWireTest {
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args) {
        check(WatchWire.validSession("c0da233e-8df9-4c48-903e-a39eb4d02b00"));
        check(!WatchWire.validSession("test"));
        check(WatchWire.validOp("playGroup") && !WatchWire.validOp("delete") && !WatchWire.validOp("download"));
        check(!WatchWire.validSeq(0) && WatchWire.validSeq(1) && !WatchWire.validSeq(Long.MAX_VALUE));
        check(WatchWire.validPage(0) && !WatchWire.validPage(-1) && !WatchWire.validPage(Integer.MAX_VALUE));
        check(WatchWire.live(0) && !WatchWire.live(WatchWire.LEASE_MS) && !WatchWire.live(-1));
        check(WatchWire.position(1000,2500,10000,true,1f)==3500);
        check(WatchWire.position(1000,2500,10000,true,2f)==6000);
        check(WatchWire.position(1000,2500,10000,false,2f)==1000);
        check(WatchWire.position(9000,2500,10000,true,1f)==10000);
        check(WatchWire.position(100,Long.MAX_VALUE,0,true,1f)<=100+WatchWire.STALE_MS);
        check(WatchWire.matches("key","key",1,2) && !WatchWire.matches("key","other",1,2));
        check(!WatchWire.matches("key","key",2,2));
        System.out.println("Replay Watch protocol, bounds, stale state and seek checks passed");
    }
}

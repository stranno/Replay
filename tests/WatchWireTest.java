import replay.wire.WatchWire;
public class WatchWireTest {
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args) {
        WatchWire.CommandOrder order = new WatchWire.CommandOrder();
        check(order.accept(1,"subscribe") && order.accept(2,"playGroup"));
        check(order.accept(3,"subscribe") && order.accept(4,"volume"));
        check(order.accept(5,"browse") && order.accept(6,"queue") && order.current(2));
        check(!order.accept(6,"pause") && !order.accept(2,"playGroup") && order.current(2));
        check(order.accept(7,"resume") && !order.current(2) && order.current(7));
        check(order.accept(8,"pause") && !order.current(7));
        check(!new WatchWire.CommandOrder().current(7));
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
        check(WatchWire.surfaceLifetime(20000,80000,2f)==150000);
        check(WatchWire.surfaceLifetime(0,0,1f)==WatchWire.SURFACE_UNKNOWN_MS);
        check(WatchWire.surfaceLifetime(0,Long.MAX_VALUE/2,1f)==86400000L);
        check(WatchWire.freshSurface(149999,20000,80000,2f,true));
        check(!WatchWire.freshSurface(150001,20000,80000,2f,true));
        check(!WatchWire.freshSurface(-31000,0,0,1f,true));
        check(!WatchWire.freshSurface(86400001,0,0,1f,false));
        System.out.println("Replay Watch protocol, bounds, stale state and seek checks passed");
    }
}

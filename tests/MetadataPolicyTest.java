package replay.app;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

public final class MetadataPolicyTest {
    private static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        long k=1024, cap=MetadataPolicy.CAP;
        check(MetadataPolicy.SLOTS==4,"bounded concurrency");
        check(MetadataPolicy.networkAllowed(true,false,false),"wifi allowed");
        check(!MetadataPolicy.networkAllowed(false,true,false),"mobile opt-in");
        check(MetadataPolicy.networkAllowed(false,true,true),"mobile opt-in accepted");
        check(!MetadataPolicy.networkAllowed(false,false,true),"unknown network denied");
        check(MetadataPolicy.nextLimit(0,64*k,cap)==64*k,"initial prefix");
        check(MetadataPolicy.nextLimit(64*k,64*k+1,cap)==128*k,"coalesce small reads");
        check(MetadataPolicy.nextLimit(0,31*k,31*k)==31*k,"small file ceiling");
        check(MetadataPolicy.nextLimit(64*k,cap+1,cap)==0,"oversize deferred");
        check(MetadataPolicy.nextLimit(cap,cap,cap)==0,"never request beyond cap");
        check(MetadataPolicy.nextLimit(7*1024*k,cap-1,cap)==cap,"range cap");
        check(MetadataPolicy.deferRemainder(false,"Album"),"first pass yields after album");
        check(!MetadataPolicy.deferRemainder(true,"Album"),"second pass finishes");
        check(!MetadataPolicy.deferRemainder(false,""),"missing album must continue");

        MetadataEvents<Integer> events=new MetadataEvents<>(0);
        long old=events.snapshot().generation;
        events.publish(64);
        check(events.awaitChange(old,100).value==64,"update before await is not lost");
        long latest=events.snapshot().generation;
        check(events.awaitChange(latest,5).generation==latest,"timeout leaves generation unchanged");
        CountDownLatch waiting=new CountDownLatch(1);
        AtomicReference<MetadataEvents.Snapshot<Integer>> result=new AtomicReference<>();
        Thread thread=new Thread(()->{
            try{waiting.countDown();result.set(events.awaitChange(latest,3000));}
            catch(InterruptedException e){Thread.currentThread().interrupt();}
        });
        thread.start();check(waiting.await(1,TimeUnit.SECONDS),"waiter started");
        events.cancel();thread.join(1000);
        check(!thread.isAlive()&&result.get()!=null&&result.get().cancelled,"revocation wakes waiter");
        events.publish(128);
        check(events.snapshot().value==64,"late callback ignored after cancellation");
        MetadataEvents<Integer> failed=new MetadataEvents<>(0);
        check(failed.fail("TDLib error"),"failure notified");
        check("TDLib error".equals(failed.awaitChange(0,100).error),"failure visible");
        check(!failed.fail("another error"),"first failure retained");
        failed.publish(1);check(failed.snapshot().value==0,"late result ignored after failure");
        System.out.println("Metadata range, network and event policy checks passed");
    }
}

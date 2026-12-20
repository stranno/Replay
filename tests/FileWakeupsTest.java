package replay.app;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FileWakeupsTest {
    private static void check(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        FileWakeups<String> files=new FileWakeups<>();
        FileWakeups.Ticket<String> a=files.subscribe(12), b=files.subscribe(12), other=files.subscribe(13);
        check(a==b&&a!=other);
        long before=a.snapshot(), otherBefore=other.snapshot();
        files.signal(12,"first");files.signal(12,"latest");
        FileWakeups.Update<String> update=a.awaitUpdate(before,200);
        check(update!=null&&update.generation==before+2&&update.value.equals("latest"));
        check(other.snapshot()==otherBefore);
        check(a.awaitUpdate(a.snapshot(),15)==null);
        long generation=a.snapshot();
        CountDownLatch entered=new CountDownLatch(1);
        AtomicBoolean woke=new AtomicBoolean();
        Thread waiter=new Thread(()->{
            try{entered.countDown();FileWakeups.Update<String> u=a.awaitUpdate(generation,2000);woke.set(u!=null&&u.value.equals("next"));}
            catch(InterruptedException ignored){}
        });
        waiter.start();check(entered.await(1,TimeUnit.SECONDS));
        files.signal(12,"next");waiter.join(2500);check(!waiter.isAlive()&&woke.get());
        files.release(12,a);long after=b.snapshot();files.signal(12,"shared");
        check(b.awaitUpdate(after,200).value.equals("shared"));
        files.release(12,b);files.signal(12,"ignored");
        FileWakeups.Ticket<String> fresh=files.subscribe(12);
        check(fresh!=a&&fresh.snapshot()==0&&fresh.awaitUpdate(0,15)==null);
        CountDownLatch awaiting=new CountDownLatch(1);AtomicBoolean interrupted=new AtomicBoolean();
        Thread t=new Thread(()->{try{awaiting.countDown();fresh.awaitUpdate(0,2000);}catch(InterruptedException e){interrupted.set(true);}});
        t.start();check(awaiting.await(1,TimeUnit.SECONDS));t.interrupt();t.join(2500);check(!t.isAlive()&&interrupted.get());
        files.release(12,fresh);files.release(13,other);
        System.out.println("File update wakeup, freshness, coalescing, timeout and release checks passed");
    }
}

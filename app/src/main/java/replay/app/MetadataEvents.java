package replay.app;

import java.util.concurrent.TimeUnit;

/** Latest-value notification for a single owned metadata transfer.
 * Cancelling or failing wakes a waiter immediately. No unbounded update queue. */
public final class MetadataEvents<T> {
    public static final class Snapshot<T> {
        public final long generation;
        public final T value;
        public final boolean cancelled;
        public final String error;
        private Snapshot(long generation,T value,boolean cancelled,String error){
            this.generation=generation;this.value=value;this.cancelled=cancelled;this.error=error;
        }
    }
    private long generation;
    private T value;
    private boolean cancelled;
    private String error;
    public MetadataEvents(T initial){value=initial;}
    public synchronized Snapshot<T> snapshot(){return new Snapshot<>(generation,value,cancelled,error);}
    public synchronized void publish(T next){
        if(cancelled||error!=null)return;
        value=next;generation++;notifyAll();
    }
    public synchronized boolean fail(String message){
        if(cancelled||error!=null)return false;
        error=message;generation++;notifyAll();return true;
    }
    public synchronized void cancel(){if(!cancelled){cancelled=true;generation++;notifyAll();}}
    public synchronized Snapshot<T> awaitChange(long previous,long timeoutMillis)throws InterruptedException{
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while(generation==previous&&!cancelled&&error==null){
            long remaining=deadline-System.nanoTime();
            if(remaining<=0)break;
            TimeUnit.NANOSECONDS.timedWait(this,remaining);
        }
        return snapshot();
    }
}

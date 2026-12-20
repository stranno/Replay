package replay.app;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** At most the latest update for each actively subscribed file; no global file cache. */
public final class FileWakeups<T> {
    private final Map<Integer,Ticket<T>> slots=new HashMap<>();
    public static final class Update<T> {
        public final long generation;
        public final T value;
        private Update(long generation,T value){this.generation=generation;this.value=value;}
    }
    public static final class Ticket<T> {
        private int subscribers;
        private long generation;
        private T latest;
        public synchronized long snapshot(){return generation;}
        private synchronized void signal(T value){latest=value;generation++;notifyAll();}
        public synchronized Update<T> awaitUpdate(long previous,long timeoutMs) throws InterruptedException {
            long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while(generation==previous){
                long remaining=deadline-System.nanoTime();
                if(remaining<=0)return null;
                wait(remaining/1000000L,(int)(remaining%1000000L));
            }
            return new Update<>(generation,latest);
        }
    }
    public synchronized Ticket<T> subscribe(int id){
        Ticket<T> t=slots.computeIfAbsent(id,k->new Ticket<>());t.subscribers++;return t;
    }
    public synchronized void release(int id,Ticket<T> ticket){
        if(slots.get(id)==ticket&&--ticket.subscribers==0)slots.remove(id);
    }
    public synchronized void signal(int id,T value){
        Ticket<T> t=slots.get(id);if(t!=null)t.signal(value);
    }
}

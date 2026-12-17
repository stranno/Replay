package replay.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

fun main() {
    val a = FileWakeups.subscribe(12)
    val b = FileWakeups.subscribe(12)
    val other = FileWakeups.subscribe(13)
    check(a === b)
    check(a !== other)
    val before = a.snapshot()
    val otherBefore = other.snapshot()
    FileWakeups.signal(12) // signal between GetFile and awaitChange
    check(a.awaitChange(before, 200))
    check(other.snapshot() == otherBefore)
    check(!a.awaitChange(a.snapshot(), 15)) // missing notification: safety poll
    val entered = CountDownLatch(1)
    val woke = AtomicBoolean(false)
    val generation = a.snapshot()
    val waiter = thread { entered.countDown(); woke.set(a.awaitChange(generation, 2000)) }
    check(entered.await(1, TimeUnit.SECONDS))
    FileWakeups.signal(12)
    waiter.join(2500)
    check(!waiter.isAlive && woke.get())
    FileWakeups.release(12,a)
    val after = b.snapshot()
    FileWakeups.signal(12)
    check(b.awaitChange(after,200))
    FileWakeups.release(12,b)
    val fresh = FileWakeups.subscribe(12)
    check(fresh !== a && fresh.snapshot() == 0L)
    val interrupted = AtomicBoolean(false)
    val awaiting = CountDownLatch(1)
    val interruptedWaiter = thread {
        try { val snapshot=fresh.snapshot();awaiting.countDown();fresh.awaitChange(snapshot,2000) }
        catch (_: InterruptedException) { interrupted.set(true) }
    }
    check(awaiting.await(1,TimeUnit.SECONDS))
    interruptedWaiter.interrupt();interruptedWaiter.join(2500)
    check(!interruptedWaiter.isAlive && interrupted.get())
    FileWakeups.release(12,fresh);FileWakeups.release(13,other)
    println("11 file notification checks passed")
}

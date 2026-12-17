package replay.app

/** Per-file notification generations; no retained TDLib file snapshots or unbounded file map. */
internal object FileWakeups {
    private val slots = mutableMapOf<Int, Ticket>()

    internal class Ticket {
        internal var subscribers = 0 // protected by slots monitor
        private val monitor = java.lang.Object()
        private var generation = 0L

        fun snapshot(): Long = synchronized(monitor) { generation }
        fun signal() = synchronized(monitor) { generation++; monitor.notifyAll() }

        /** Capture before GetFile to avoid losing an update between its reply and waiting. */
        @Throws(InterruptedException::class)
        fun awaitChange(previous: Long, timeoutMs: Long): Boolean = synchronized(monitor) {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (generation == previous) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) return@synchronized false
                monitor.wait(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
            }
            true
        }
    }

    fun subscribe(id: Int): Ticket = synchronized(slots) {
        slots.getOrPut(id) { Ticket() }.also { it.subscribers++ }
    }
    fun release(id: Int, ticket: Ticket) = synchronized(slots) {
        if (slots[id] === ticket && --ticket.subscribers == 0) slots.remove(id)
        Unit
    }
    fun signal(id: Int) { synchronized(slots) { slots[id] }?.signal() }
}

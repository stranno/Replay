package replay.app;

/** Pure decision policy. Media3 supplies playback state and buffered media time. */
public final class PrefetchPolicy {
    public static final long START_MS = 15_000;
    public static final long LOW_MS = 7_500;
    public enum Gate { DISABLED, IDLE, BUFFERING, PAUSED, STARTING, BUILDING_BUFFER, LOW_BUFFER, RUNNING }

    private PrefetchPolicy() {}

    public static Gate decide(boolean enabled, boolean hasTrack, boolean ready,
                              boolean playing, boolean advanced, boolean running,
                              long bufferedMs, long remainingMs) {
        if (!enabled) return Gate.DISABLED;
        if (!hasTrack) return Gate.IDLE;
        if (!ready) return Gate.BUFFERING;
        if (!playing) return Gate.PAUSED;
        if (!advanced) return Gate.STARTING;

        // A short track or its tail may never have 15 s left; a fully buffered tail is safe.
        boolean bufferedToEnd = remainingMs >= 0
                && bufferedMs >= Math.max(0, remainingMs - 250);
        if (bufferedToEnd || bufferedMs >= (running ? LOW_MS : START_MS)) return Gate.RUNNING;
        return running ? Gate.LOW_BUFFER : Gate.BUILDING_BUFFER;
    }
}

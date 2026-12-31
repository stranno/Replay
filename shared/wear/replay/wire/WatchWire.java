package replay.wire;

import java.util.Set;
import java.util.HashSet;
import java.util.Arrays;
import java.util.regex.Pattern;

/** Shared, versioned and bounded phone/watch protocol. No Telegram credentials or audio. */
public final class WatchWire {
    private WatchWire() {}
    public static final int VERSION = 1, MAX_BYTES = 60 * 1024, MAX_REQUEST = 4096, PAGE = 24;
    public static final int ART_TARGET = 192, ART_BUDGET = 12 * 1024, ART_BLUR_EDGE = 96;
    public static final long LEASE_MS = 90000, RENEW_MS = 40000, STALE_MS = 95000;
    public static final String REQUEST = "/replay/watch/v1/request", RESPONSE = "/replay/watch/v1/response";
    public static final String PHONE = "replay_phone_v1", WATCH = "replay_watch_surfaces_v1";
    public static final String SURFACE = "/replay/watch/v1/surface", SURFACE_ART = "/replay/watch/v1/surface-art";
    public static final long SURFACE_UNKNOWN_MS = 15 * 60 * 1000L;
    /** A cached snapshot cannot indefinitely claim that a lost phone is still playing. */
    public static long surfaceLifetime(long position,long duration,float speed) {
        if (duration <= 0) return SURFACE_UNKNOWN_MS;
        long remaining = (long)Math.min(24*60*60*1000L, Math.max(0,duration-Math.max(0,position)) / (double)Math.max(.1f,Math.min(speed,4f)));
        return Math.max(120000L, Math.min(24*60*60*1000L,remaining+120000L));
    }
    public static boolean freshSurface(long age,long position,long duration,float speed,boolean playing) {
        return age >= -30000L && age <= (playing ? surfaceLifetime(position,duration,speed) : 24*60*60*1000L);
    }
    private static final Pattern SESSION = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Set<String> OPS = new HashSet<>(Arrays.asList("subscribe","unsubscribe","play","pause","previous","next","seek","volume","favorite","shuffle","repeat","queue","jump","browse","playGroup","resume"));
    /** One per lease, confined to the phone's main thread. */
    public static final class CommandOrder {
        private long lastMessage, lastTransport;

        public boolean accept(long id, String op) {
            if (!validSeq(id) || id <= lastMessage || !validOp(op)) return false;
            lastMessage = id;
            switch (op) {
                case "subscribe": case "browse": case "queue": case "volume": case "favorite":
                    break;
                default:
                    lastTransport = id;
            }
            return true;
        }

        public boolean current(long id) { return id > 0 && lastTransport == id; }
    }

    public static boolean validSession(String value) { return SESSION.matcher(value).matches(); }
    public static boolean validOp(String value) { return OPS.contains(value); }
    public static boolean validPage(int page) { return page >= 0 && page <= 10000; }
    public static boolean validSeq(long n) { return n > 0 && n < Long.MAX_VALUE; }
    public static long position(long base,long elapsed,long duration,boolean advancing,float speed) {
        long start = Math.max(0,base);
        double value = start + (advancing ? Math.max(0,Math.min(elapsed,STALE_MS)) * (double)Math.max(0,Math.min(speed,4f)) : 0);
        if (!Double.isFinite(value)) value=start;
        return duration > 0 ? Math.min(duration,(long)value) : (long)value;
    }
    public static boolean live(long elapsed) { return elapsed >= 0 && elapsed < LEASE_MS; }
    public static boolean matches(String expected,String actual,int index,int count) {
        return !expected.isEmpty() && expected.equals(actual) && index >= 0 && index < count;
    }
}

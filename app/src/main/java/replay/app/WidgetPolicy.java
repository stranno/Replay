package replay.app;

import java.util.regex.Pattern;

/** Launcher policy independent of Android and of the media session. */
public final class WidgetPolicy {
    private WidgetPolicy() {}
    public enum Kind { MINI, COMPACT, PLAYER, QUICK, QUEUE }
    public enum Layout { MINI, STRIP, PLAYER, TALL, QUICK, QUEUE }
    public static final long PROGRESS_INTERVAL_MS = 15_000;
    public static final int MAX_UP_NEXT = 5;
    public static final int ART_EDGE = 192;
    public static final int BG_EDGE = 256;
    private static final Pattern CUSTOM = Pattern.compile("(album|artist|genre|topic|source|playlist)/[a-f0-9]{64}");

    public static Layout layout(Kind kind, int width, int height) {
        if (kind == Kind.QUICK) return Layout.QUICK;
        if (kind == Kind.QUEUE) return Layout.QUEUE;
        if (width < 224) return Layout.MINI;
        if (height < 116) return Layout.STRIP;
        return height < 184 ? Layout.PLAYER : Layout.TALL;
    }
    public static boolean progress(Layout layout) {
        return layout == Layout.PLAYER || layout == Layout.TALL;
    }
    public static int queueRows(int height) {
        return Math.max(2, Math.min(MAX_UP_NEXT, (height - 44) / 46));
    }
    public static int permille(long position, long duration) {
        if (duration <= 0 || position <= 0) return 0;
        if (position >= duration) return 1000;
        return (int)(1000.0 * position / duration);
    }
    public static boolean shouldTick(boolean playing, boolean screenOn, long elapsed) {
        return playing && screenOn && elapsed >= PROGRESS_INTERVAL_MS;
    }
    public static boolean builtin(String group) {
        return "continue".equals(group) || "favorites".equals(group) || "smart".equals(group) || "podcasts".equals(group);
    }
    public static boolean validPreset(String group, long account) {
        return group != null && (builtin(group) ? account == 0 : account > 0 && CUSTOM.matcher(group).matches());
    }
    public static boolean accountMatches(long expected, long actual) {
        return actual > 0 && (expected == 0 || expected == actual);
    }
    public static boolean matchesRow(String expected, String current, int index, int count) {
        return index >= 0 && index < count && CarPolicy.validKey(expected) && expected.equals(current);
    }
}

package replay.app;

public final class BrowseRangesTest {
    private static void check(boolean value) {
        if (!value) throw new AssertionError("Invalid browser hierarchy");
    }
    private static void verify(int start, int end) {
        var ranges = BrowseRanges.children(start, end);
        if (end - (long) start <= BrowseRanges.LIMIT) {
            check(ranges.isEmpty());
            return;
        }
        check(ranges.size() >= 2 && ranges.size() <= BrowseRanges.LIMIT);
        int next = start;
        for (var range : ranges) {
            check(range.start == next && range.end > range.start && range.end <= end);
            check(range.end - (long) range.start < end - (long) start);
            next = range.end;
        }
        check(next == end);
        // Verify recursive boundaries without enumerating billions of songs.
        verify(ranges.get(0).start, ranges.get(0).end);
        var last = ranges.get(ranges.size() - 1);
        verify(last.start, last.end);
    }
    public static void main(String[] args) {
        for (int count : new int[]{0, 1, 99, 100, 101, 934, 9999, 10000, 10001, 1000001, Integer.MAX_VALUE})
            verify(0, count);
        verify(100, 434);
        verify(Integer.MAX_VALUE - 1000, Integer.MAX_VALUE);
        var ranges = BrowseRanges.children(0, 934);
        check(ranges.size() == 10 && ranges.get(9).start == 900 && ranges.get(9).end == 934);
        try {
            BrowseRanges.children(-1, 100);
            throw new AssertionError("Invalid range accepted");
        } catch (IllegalArgumentException expected) {}
    }
}

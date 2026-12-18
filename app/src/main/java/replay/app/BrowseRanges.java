package replay.app;

import java.util.ArrayList;
import java.util.List;

/** Explicit folders: Android Auto never requests subsequent pagination pages. */
public final class BrowseRanges {
    public static final int LIMIT = 100;
    private BrowseRanges() {}

    public static final class Span {
        public final int start, end;
        Span(int start, int end) { this.start = start; this.end = end; }
    }

    /** Partition a non-leaf interval into at most LIMIT smaller, contiguous intervals. */
    public static List<Span> children(int start, int end) {
        if (start < 0 || end < start) throw new IllegalArgumentException("Invalid range");
        long count = (long) end - start;
        List<Span> result = new ArrayList<>();
        if (count <= LIMIT) return result;
        long step = LIMIT;
        while ((count + step - 1) / step > LIMIT) step *= LIMIT;
        for (long i = start; i < end; i += step)
            result.add(new Span((int) i, (int) Math.min(i + step, end)));
        return result;
    }
}

import java.util.Arrays;
import replay.wire.WatchArtwork;
import replay.wire.WatchWire;

public final class WatchArtworkTest {
    private static void check(boolean b) { if (!b) throw new AssertionError(); }
    public static void main(String[] args) {
        check(WatchWire.ART_TARGET == 192);
        check(WatchWire.ART_BUDGET == 12 * 1024);
        final int edge = WatchWire.ART_BLUR_EDGE;
        check(edge == 96);
        int[] pixels = new int[edge * edge];
        Arrays.fill(pixels, 0xFF468ACF);
        WatchArtwork.blur(pixels, edge);
        for (int c : pixels) check(c == 0xFF468ACF);

        // A hard red/blue edge becomes a smooth, narrow transition without
        // destroying detail across large uniform regions.
        for (int y = 0; y < edge; y++)
            for (int x = 0; x < edge; x++)
                pixels[y * edge + x] = x < edge / 2 ? 0xFFFF0000 : 0xFF0000FF;
        WatchArtwork.blur(pixels, edge);
        final int y = edge / 2;
        check(pixels[y * edge + 4] == 0xFFFF0000);
        check(pixels[y * edge + edge - 5] == 0xFF0000FF);
        int middle = pixels[y * edge + edge / 2];
        check(((middle >>> 16) & 255) > 0 && (middle & 255) > 0);
        check(((middle >>> 8) & 255) == 0);
        check((middle >>> 24) == 255);
        for (int x = 1; x < edge; x++)
            check((pixels[y * edge + x] & 255) >= (pixels[y * edge + x - 1] & 255));
        try {
            WatchArtwork.blur(new int[1], edge + 1);
            throw new AssertionError("Oversized artwork accepted");
        } catch (IllegalArgumentException expected) { }
        System.out.println("Replay Watch artwork bounds and blur checks passed");
    }
}

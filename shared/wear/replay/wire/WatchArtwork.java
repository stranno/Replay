package replay.wire;

/** Fixed-size, separable binomial low pass. Only used when a new cover is shown. */
public final class WatchArtwork {
    private static final int[] WEIGHTS = {1, 4, 6, 4, 1};
    private WatchArtwork() {}

    public static void blur(int[] pixels, int edge) {
        if (edge < 1 || edge > WatchWire.ART_BLUR_EDGE || pixels.length != edge * edge)
            throw new IllegalArgumentException("Invalid artwork dimensions");
        int[] scratch = new int[pixels.length];
        // Two rounds give a modest, smooth Gaussian-like blur without reducing
        // the cover to a 12x12 mosaic or using a continuously evaluated effect.
        for (int pass = 0; pass < 2; pass++) {
            filter(pixels, scratch, edge, true);
            filter(scratch, pixels, edge, false);
        }
    }

    private static void filter(int[] src, int[] dst, int edge, boolean horizontal) {
        for (int y = 0; y < edge; y++) {
            for (int x = 0; x < edge; x++) {
                int r = 0, g = 0, b = 0;
                for (int k = -2; k <= 2; k++) {
                    int xx = horizontal ? clamp(x + k, edge) : x;
                    int yy = horizontal ? y : clamp(y + k, edge);
                    int c = src[yy * edge + xx], w = WEIGHTS[k + 2];
                    r += ((c >>> 16) & 255) * w;
                    g += ((c >>> 8) & 255) * w;
                    b += (c & 255) * w;
                }
                dst[y * edge + x] = 0xFF000000 | ((r + 8) >> 4) << 16 | ((g + 8) >> 4) << 8 | ((b + 8) >> 4);
            }
        }
    }

    private static int clamp(int x, int edge) {
        return Math.max(0, Math.min(edge - 1, x));
    }
}

package replay.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Independent, bounded wire format for immutable personal record batches. */
public final class PersonalWire {
    private PersonalWire() {}
    public static String digest(String text) throws Exception {
        byte[] raw = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(64);
        for (byte b : raw) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }
    public static void write(File file, String text) throws IOException {
        try (GZIPOutputStream out = new GZIPOutputStream(new FileOutputStream(file))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
    public static String read(File file, int maximum) throws IOException {
        try (InputStream in = new GZIPInputStream(new FileInputStream(file));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n > maximum - out.size()) throw new IOException("Personal batch exceeds decompression limit");
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
    }
}

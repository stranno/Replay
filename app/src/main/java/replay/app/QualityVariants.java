package replay.app;

import java.text.Normalizer;
import java.util.*;

/** Conservative recording matching. File IDs and streaming URIs never change. */
public final class QualityVariants {
    private QualityVariants() {}
    public static final class Entry {
        public final String key, scope, title, artist, album, stem, format;
        public final int seconds;
        public final long bytes;
        public Entry(String key, String scope, String title, String artist, String album,
                     String filename, String format, int seconds, long bytes) {
            this.key=key; this.scope=scope; this.title=norm(title); this.artist=norm(artist);
            this.album=norm(album); this.format=format; this.seconds=seconds; this.bytes=bytes;
            int dot=filename.lastIndexOf('.');
            this.stem=norm(dot>0?filename.substring(0,dot):filename);
        }
        public double rate() { return seconds>0 && bytes>0 ? bytes*8.0/seconds : 0; }
    }
    static String norm(String text) {
        // Android's regex engine does not support Java's inline (?U) flag.
        // Collapse Unicode whitespace directly, including NBSP, NEL and
        // Unicode separators, and ignore leading/trailing whitespace.
        String normalized=Normalizer.normalize(text, Normalizer.Form.NFKC).trim();
        StringBuilder out=new StringBuilder(normalized.length());
        boolean pendingSpace=false;
        for(int i=0;i<normalized.length();) {
            int cp=normalized.codePointAt(i);
            i+=Character.charCount(cp);
            if(Character.isWhitespace(cp)||Character.isSpaceChar(cp)||cp==0x85) {
                pendingSpace=out.length()>0;
            } else {
                if(pendingSpace) out.append(' ');
                out.appendCodePoint(cp);
                pendingSpace=false;
            }
        }
        return out.toString().toLowerCase(Locale.ROOT);
    }
    static boolean lossless(String format) {
        return Arrays.asList("FLAC","ALAC","WAV","WAVE","AIFF","AIF","APE","WV","DSF","DFF").contains(format);
    }
    // A group cannot span more than two seconds, even via intermediate variants.
    public static List<List<Entry>> groups(List<Entry> rows) {
        Map<List<String>,List<Entry>> buckets=new LinkedHashMap<>();
        List<List<Entry>> result=new ArrayList<>();
        for(Entry e:rows) {
            if(e.title.isEmpty()||e.artist.isEmpty()||e.seconds<=0||e.bytes<=0||
                    (e.album.isEmpty()&&e.stem.isEmpty())) {
                result.add(Collections.singletonList(e)); continue;
            }
            List<String> key=Arrays.asList(e.scope,e.title,e.artist,e.album,e.album.isEmpty()?e.stem:"");
            buckets.computeIfAbsent(key,k->new ArrayList<>()).add(e);
        }
        for(List<Entry> bucket:buckets.values()) {
            bucket.sort(Comparator.comparingInt((Entry e)->e.seconds).thenComparing(e->e.key));
            List<Entry> group=null; int first=0;
            for(Entry e:bucket) {
                if(group==null||e.seconds-first>2) {
                    group=new ArrayList<>(); result.add(group); first=e.seconds;
                }
                group.add(e);
            }
        }
        return result;
    }
    public static Entry choose(List<Entry> group, boolean saver) {
        if(saver) {
            // Prefer the light MP3 when it is a smaller alternative to high quality;
            // otherwise use the smallest available version.
            Entry high=choose(group,false);
            List<Entry> mp3=new ArrayList<>();
            for(Entry e:group) if("MP3".equals(e.format)&&e.rate()<high.rate()) mp3.add(e);
            return Collections.min(mp3.isEmpty()?group:mp3,Comparator.comparingDouble(Entry::rate)
                    .thenComparingInt(e->"MP3".equals(e.format)?0:1).thenComparing(e->e.key));
        }
        return Collections.min(group, Comparator.comparingInt((Entry e)->lossless(e.format)?0:1)
                .thenComparing(Comparator.comparingDouble(Entry::rate).reversed()).thenComparing(e->e.key));
    }
}

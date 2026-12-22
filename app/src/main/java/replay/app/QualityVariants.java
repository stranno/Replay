package replay.app;

import java.text.Normalizer;
import java.util.*;

/** Conservative recording matching. File IDs and streaming URIs never change. */
public final class QualityVariants {
    private QualityVariants() {}
    public static final class Entry {
        public final String key, scope, title, artist, album, stem, format, recordingId;
        public final int seconds;
        public final long bytes, durationMs, measuredBitrate;
        public Entry(String key, String scope, String title, String artist, String album,
                     String filename, String format, int seconds, long bytes) {
            this(key,scope,title,artist,album,filename,format,seconds,bytes,"",0,0);
        }
        public Entry(String key, String scope, String title, String artist, String album,
                     String filename, String format, int seconds, long bytes, String recordingId,
                     long durationMs,long measuredBitrate) {
            this.recordingId=recordingId;this.durationMs=durationMs>0?durationMs:seconds*1000L;
            this.measuredBitrate=measuredBitrate;
            this.key=key; this.scope=scope; this.title=norm(title); this.artist=norm(artist);
            this.album=norm(album); this.format=format; this.seconds=seconds; this.bytes=bytes;
            int dot=filename.lastIndexOf('.');
            this.stem=norm(dot>0?filename.substring(0,dot):filename);
        }
        public double rate() { return measuredBitrate>0?measuredBitrate:durationMs>0 && bytes>0 ? bytes*8000.0/durationMs : 0; }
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
    private static List<String> heuristicKey(Entry e) {
        if(e.title.isEmpty()||e.artist.isEmpty()||e.seconds<=0||e.bytes<=0||
                (e.album.isEmpty()&&e.stem.isEmpty())) return null;
        return Arrays.asList(e.scope,e.title,e.artist,e.album,e.album.isEmpty()?e.stem:"");
    }
    private static List<List<Entry>> partition(Map<List<String>,List<Entry>> buckets) {
        List<List<Entry>> result=new ArrayList<>();
        for(List<Entry> bucket:buckets.values()) {
            bucket.sort(Comparator.comparingLong((Entry e)->e.durationMs).thenComparing(e->e.key));
            List<Entry> group=null; long first=0;
            for(Entry e:bucket) {
                if(group==null||e.durationMs-first>2000) {
                    group=new ArrayList<>(); result.add(group); first=e.durationMs;
                }
                group.add(e);
            }
        }
        return result;
    }
    private static boolean compatible(List<Entry> a,List<Entry> b) {
        long min=Long.MAX_VALUE,max=0;
        for(List<Entry> group:Arrays.asList(a,b)) for(Entry e:group) {
            min=Math.min(min,e.durationMs);max=Math.max(max,e.durationMs);
        }
        return max-min<=2000;
    }
    // Explicit IDs remain authoritative. An untagged legacy group can join a
    // uniquely compatible explicit group, but can never bridge explicit IDs
    // or expand a recording to span more than two seconds.
    public static List<List<Entry>> groups(List<Entry> rows) {
        Map<List<String>,List<Entry>> explicit=new LinkedHashMap<>(),legacy=new LinkedHashMap<>();
        List<List<Entry>> result=new ArrayList<>();
        for(Entry e:rows) {
            if(!e.recordingId.isEmpty()) {
                if(e.durationMs<=0||e.bytes<=0){result.add(Collections.singletonList(e));continue;}
                explicit.computeIfAbsent(Arrays.asList(e.scope,e.recordingId),k->new ArrayList<>()).add(e);
            } else {
                List<String> key=heuristicKey(e);
                if(key==null){result.add(Collections.singletonList(e));continue;}
                legacy.computeIfAbsent(key,k->new ArrayList<>()).add(e);
            }
        }
        List<List<Entry>> identified=partition(explicit),untagged=partition(legacy);
        Map<List<String>,Set<List<Entry>>> byText=new HashMap<>();
        for(List<Entry> group:identified) for(Entry e:group) {
            List<String> key=heuristicKey(e);
            if(key!=null)byText.computeIfAbsent(key,k->Collections.newSetFromMap(new IdentityHashMap<>())).add(group);
        }
        Map<List<Entry>,List<List<Entry>>> proposals=new IdentityHashMap<>();
        for(List<Entry> group:untagged) {
            Set<List<Entry>> candidates=byText.get(heuristicKey(group.get(0)));
            if(candidates==null)continue;
            List<Entry> unique=null;
            boolean ambiguous=false;
            for(List<Entry> candidate:candidates) {
                // Check individual overlap as well as the final group span:
                // a partially overlapping competing identity is still ambiguous.
                boolean overlaps=false;
                for(Entry known:candidate) if(Objects.equals(heuristicKey(known),heuristicKey(group.get(0)))) {
                    for(Entry old:group) if(Math.abs(known.durationMs-old.durationMs)<=2000) {overlaps=true;break;}
                    if(overlaps)break;
                }
                if(!overlaps)continue;
                if(unique!=null){ambiguous=true;break;}
                unique=candidate;
            }
            if(!ambiguous&&unique!=null&&compatible(unique,group))
                proposals.computeIfAbsent(unique,k->new ArrayList<>()).add(group);
        }
        Set<List<Entry>> merged=Collections.newSetFromMap(new IdentityHashMap<>());
        for(List<Entry> group:identified) {
            List<List<Entry>> additions=proposals.get(group);
            if(additions!=null) {
                List<Entry> combined=new ArrayList<>();
                for(List<Entry> addition:additions)combined.addAll(addition);
                // Evaluate all candidates together, never choose by input order.
                if(compatible(group,combined)){group.addAll(combined);merged.addAll(additions);}
            }
            result.add(group);
        }
        for(List<Entry> group:untagged)if(!merged.contains(group))result.add(group);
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

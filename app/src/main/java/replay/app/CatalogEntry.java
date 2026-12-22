package replay.app;

import java.util.*;

public final class CatalogEntry {
    public final long message,bytes,durationMs,bitrate;
    public final String digest,document,file,recording,codec,artwork;
    public final int rate,channels,duration;
    public final Map<String,String> tags;
    public final boolean artComplete,complete;
    CatalogEntry(long message,String digest,String document,String file,long bytes,String recording,long durationMs,
                 String codec,int rate,int channels,long bitrate,Map<String,String> tags,String artwork,boolean artComplete){
        this.message=message;this.digest=digest;this.document=document;this.file=file;this.bytes=bytes;this.recording=recording;
        this.durationMs=durationMs;this.codec=codec;this.rate=rate;this.channels=channels;this.bitrate=bitrate;
        this.tags=Collections.unmodifiableMap(tags);this.artwork=artwork;this.artComplete=artComplete;
        this.duration=(int)((durationMs+500)/1000);
        // Core library metadata is ready when all key tags and cover extraction
        // are known. Optional missing lyrics remain unknown until audio arrives
        // during normal demand/prefetch, not an extra metadata-only download.
        this.complete=durationMs>0&&artComplete&&Arrays.asList("title","artist","album","genre").stream()
                .allMatch(k->tags.containsKey(k)&&!tags.get(k).trim().isEmpty());
    }
    public AudioDsp.Gain gain(){
        AudioDsp.GainTags g=new AudioDsp.GainTags();
        tags.forEach(g::add);
        return g.result();
    }
}

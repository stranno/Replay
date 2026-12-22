package replay.app;

import java.util.*;

public final class CatalogEntry {
    public final long message,bytes,durationMs,bitrate;
    public final String digest,document,file,recording,codec,artwork;
    public final int rate,channels,duration;
    public final Map<String,String> tags;
    public final boolean artComplete,complete,backgroundReady;
    CatalogEntry(long message,String digest,String document,String file,long bytes,String recording,long durationMs,
                 String codec,int rate,int channels,long bitrate,Map<String,String> tags,String artwork,boolean artComplete){
        this.message=message;this.digest=digest;this.document=document;this.file=file;this.bytes=bytes;this.recording=recording;
        this.durationMs=durationMs;this.codec=codec;this.rate=rate;this.channels=channels;this.bitrate=bitrate;
        this.tags=Collections.unmodifiableMap(tags);this.artwork=artwork;this.artComplete=artComplete;
        this.duration=(int)((durationMs+500)/1000);
        // A catalog can populate a useful library without knowing every
        // optional tag. Do not fetch audio solely for album or genre; missing
        // fields are still unknown and may be discovered during normal reads.
        this.backgroundReady=durationMs>0&&artComplete&&Arrays.asList("title","artist").stream()
                .allMatch(k->tags.containsKey(k)&&!tags.get(k).trim().isEmpty());
        this.complete=backgroundReady&&Arrays.asList("album","genre").stream()
                .allMatch(k->tags.containsKey(k)&&!tags.get(k).trim().isEmpty());
    }
    public AudioDsp.Gain gain(){
        AudioDsp.GainTags g=new AudioDsp.GainTags();
        tags.forEach(g::add);
        return g.result();
    }
}

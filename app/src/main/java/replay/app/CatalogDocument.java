package replay.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Strict ReplayCatalogV1 parser, runnable without the Android framework.
 * Only whitelisted tags survive; no paths or network locations are imported.
 */
public final class CatalogDocument {
    public final List<CatalogEntry> entries;
    public final Map<String,byte[]> images;
    private CatalogDocument(List<CatalogEntry> entries,Map<String,byte[]> images){
        this.entries=Collections.unmodifiableList(entries);this.images=Collections.unmodifiableMap(images);
    }
    private static final Set<String> TAGS=new LinkedHashSet<>(Arrays.asList("title","artist","album","album_artist","genre","track","disc","date",
            "musicbrainz_trackid","musicbrainz_albumid","musicbrainz_releasegroupid","lyrics","replaygain_track_gain",
            "replaygain_track_peak","replaygain_album_gain","replaygain_album_peak"));
    private static void require(boolean valid){if(!valid)throw new IllegalArgumentException("Invalid Replay catalog");}
    @SuppressWarnings("unchecked")
    private static Map<String,Object> object(Object v){require(v instanceof Map);return (Map<String,Object>)v;}
    private static long number(Map<String,Object> o,String key,long max){
        Object v=o.get(key);require(v instanceof Long);long n=(Long)v;require(n>=0&&n<=max);return n;
    }
    private static String string(Map<String,Object> o,String key,int max,boolean optional){
        Object v=o.get(key);if(optional&&v==null)return "";
        require(v instanceof String);String s=(String)v;require(s.getBytes(StandardCharsets.UTF_8).length<=max);return s;
    }
    private static String string(Map<String,Object> o,String key,int max){return string(o,key,max,false);}
    public static CatalogDocument read(File file,CatalogWire.Header h)throws IOException{
        require(file.isFile()&&file.length()>0&&file.length()<=CatalogWire.MAX_COMPRESSED);
        byte[] bytes;
        try(InputStream in=new FileInputStream(file)){bytes=CatalogWire.unpack(in,h.digest);}
        return parse(bytes,h);
    }
    static CatalogDocument parse(byte[] data,CatalogWire.Header h)throws IOException{
        require(data.length<=CatalogWire.MAX_JSON&&CatalogWire.sha(data).equals(h.digest));
        Map<String,Object> root=object(CatalogJson.parse(CatalogWire.utf8(data)));
        require("ReplayCatalogV1".equals(string(root,"schema",32))&&number(root,"version",1)==1);
        Map<String,Object> source=object(root.get("source"));
        require("channel".equals(string(source,"peer",16))&&number(source,"chat",Long.MAX_VALUE)==h.chat&&number(source,"topic",Integer.MAX_VALUE)==h.topic);
        Map<String,Object> art=object(root.get("artwork"));require(art.size()<=128);
        Map<String,byte[]> images=new LinkedHashMap<>();
        for(String key:art.keySet()){
            require(key.matches("[0-9a-f]{64}"));
            byte[] image=Base64.getDecoder().decode(string(art,key,((CatalogWire.MAX_ART+2)/3)*4));
            require(image.length<=CatalogWire.MAX_ART&&CatalogWire.sha(image).equals(key)&&jpegDimensions(image));
            images.put(key,image);
        }
        Object raw=root.get("entries");require(raw instanceof List);List<?> rows=(List<?>)raw;
        require(rows.size()==h.count);
        Set<Long> seen=new HashSet<>();List<CatalogEntry> entries=new ArrayList<>();
        for(Object row:rows){
            Map<String,Object> e=object(row);
            long id=CatalogWire.messageId(number(e,"message",Integer.MAX_VALUE));require(seen.add(id));
            String document=string(e,"document",20,true);
            if(!document.isEmpty()){require(document.matches("-?[0-9]+"));Long.parseLong(document);}
            String name=string(e,"file",4096);require(!name.isEmpty());
            long size=number(e,"bytes",Long.MAX_VALUE);require(size>0);
            String recording=string(e,"recording_id",71,true);require(recording.isEmpty()||CatalogWire.recordingId(recording));
            Map<String,Object> ts=object(e.get("tags"));Map<String,String> tags=new LinkedHashMap<>();
            for(String key:TAGS)if(ts.get(key)!=null)tags.put(key,string(ts,key,key.equals("lyrics")?256*1024:4096));
            String artwork=string(e,"artwork",64,true);require(artwork.isEmpty()||images.containsKey(artwork));
            Object complete=e.get("embedded_art_complete");require(complete instanceof Boolean);
            // Document digest binds every entry byte; message ID disambiguates
            // the individual record, with no serialization-dependent hashing.
            String digest=CatalogWire.sha((h.digest+":"+id).getBytes(StandardCharsets.US_ASCII));
            entries.add(new CatalogEntry(id,digest,document,name,size,recording,number(e,"duration_ms",Integer.MAX_VALUE*1000L),
                    string(e,"codec",4096),(int)number(e,"sample_rate",Integer.MAX_VALUE),(int)number(e,"channels",Integer.MAX_VALUE),
                    number(e,"bitrate",Long.MAX_VALUE),tags,artwork,(Boolean)complete));
        }
        return new CatalogDocument(entries,images);
    }
    /** Check the bounded JPEG frame dimensions before Android decodes any pixels.
     * Actual decoding/re-encoding is delegated to ArtCache and must succeed too. */
    static boolean jpegDimensions(byte[] b){
        if(b.length<10||(b[0]&255)!=255||(b[1]&255)!=216||(b[b.length-2]&255)!=255||(b[b.length-1]&255)!=217)return false;
        int i=2;boolean frame=false;
        while(i+2<b.length){
            if((b[i++]&255)!=255)return false;
            while(i<b.length&&(b[i]&255)==255)i++;
            if(i>=b.length)return false;
            int marker=b[i++]&255;
            if(marker==218)return frame; // SOS, image data follows.
            if(marker==217||marker==0||marker==216||i+2>b.length)return false;
            int n=((b[i]&255)<<8)|(b[i+1]&255);
            if(n<2||n>b.length-i)return false;
            if(marker>=192&&marker<=207&&marker!=196&&marker!=200&&marker!=204){
                if(n<8||frame)return false;
                int height=((b[i+3]&255)<<8)|(b[i+4]&255),width=((b[i+5]&255)<<8)|(b[i+6]&255);
                if(width<1||width>600||height<1||height>600)return false;
                frame=true;
            }
            i+=n;
        }
        return false;
    }
}

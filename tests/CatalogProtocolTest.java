package replay.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;

public class CatalogProtocolTest {
    interface Checked {void run()throws Exception;}
    static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
    static void rejects(Checked test,String m)throws Exception{
        try{test.run();}catch(Exception e){return;}throw new AssertionError("Accepted: "+m);
    }
    static byte[] utf8(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static CatalogWire.Header header(String s,long topic,int count){
        String digest=CatalogWire.sha(utf8(s));
        return CatalogWire.header("ReplayCatalogV1 1234567890 "+topic+" "+digest+" "+count+" 20",
                "replay_catalog_v1_1234567890_"+topic+"_"+digest.substring(0,24)+".json.gz");
    }
    static CatalogDocument parse(String s)throws Exception{return CatalogDocument.parse(utf8(s),header(s,42,2));}
    static byte[] gz(byte[] bytes)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(GZIPOutputStream zip=new GZIPOutputStream(out)){zip.write(bytes);}
        return out.toByteArray();
    }
    static QualityVariants.Entry variant(CatalogEntry e,String scope,String id,String format,long dur){
        return new QualityVariants.Entry(Long.toString(e.message),scope,"same title","same artist","same album",e.file,format,180,e.bytes,id,dur,e.bitrate);
    }
    public static void main(String[] args)throws Exception{
        String sample=new String(Files.readAllBytes(Paths.get(args[0])),StandardCharsets.UTF_8);
        var h=header(sample,42,2);
        File tmp=File.createTempFile("replay-catalog-test",".gz");
        try{
            Files.write(tmp.toPath(),gz(utf8(sample)));
            var rows=CatalogDocument.read(tmp,h).entries;
            var a=rows.get(0);var b=rows.get(1);
            check(a.message==100L<<20&&b.message==101L<<20,"MTProto message mapping");
            check(CatalogWire.chatId(h.chat)==-1001234567890L,"MTProto channel mapping");
            check(a.recording.equals(b.recording)&&a.durationMs==180000&&b.bitrate==128000,"Producer fixture");
            check(a.tags.get("album_artist").equals("Various artists"),"Album artist retained by catalog");
            check(a.gain().track==-5.0&&a.gain().trackPeak==0.92,"Finite ReplayGain imported");
            check(a.complete&&a.backgroundReady&&!a.tags.containsKey("lyrics"),"Core metadata ready; missing embedded lyrics remain unknown");
            var explicitA=variant(a,"1/chat/42",a.recording,"FLAC",180000);
            var explicitB=variant(b,"1/chat/42",b.recording,"MP3",180100);
            var pair=QualityVariants.groups(Arrays.asList(explicitA,explicitB)).get(0);
            check(pair.size()==2&&QualityVariants.choose(pair,false)==explicitA&&QualityVariants.choose(pair,true)==explicitB,"Explicit pair and quality");
            var another=variant(b,"1/chat/42","sha256:"+"b".repeat(64),"MP3",180100);
            var otherTopic=variant(b,"1/chat/43",a.recording,"MP3",180100);
            var duration=variant(b,"1/chat/42",a.recording,"MP3",183000);
            var heuristic=variant(b,"1/chat/42","","MP3",180100);
            var groups=QualityVariants.groups(Arrays.asList(explicitA,explicitB,another,otherTopic,duration,heuristic));
            check(groups.size()==5,"Do not merge incompatible duration/scope/explicit IDs or ambiguous legacy files");
            check(QualityVariants.groups(Arrays.asList(explicitA,heuristic)).size()==1,"Unambiguous legacy derivative");
            check(QualityVariants.groups(Arrays.asList(explicitA,another,heuristic)).size()==3,"Ambiguous legacy derivative may not bridge IDs");
            check(QualityVariants.groups(Arrays.asList(otherTopic,heuristic)).size()==2,"Legacy derivative stays in scope");
            check(QualityVariants.groups(Arrays.asList(duration,heuristic)).size()==2,"Legacy derivative duration mismatch");
            var withoutOptional=parse(sample.replace("Example album","").replace("Rock","")).entries.get(0);
            check(withoutOptional.backgroundReady&&!withoutOptional.complete,"Missing optional tags need no background audio but remain unknown");
            check(!parse(sample.replace("Example artist","")).entries.get(0).backgroundReady,"Missing artist needs native fallback");
            check(!parse(sample.replace("Example song\"","\"")).entries.get(0).backgroundReady,"Missing title needs native fallback");
            check(!parse(sample.replace("\"duration_ms\": 180000","\"duration_ms\": 0")).entries.get(0).backgroundReady,"Missing duration needs native fallback");
            check(!parse(sample.replace("\"embedded_art_complete\": true","\"embedded_art_complete\": false")).entries.get(0).backgroundReady,"Incomplete artwork needs native fallback");
            check(CatalogWire.rawTopic(42,false)==42&&CatalogWire.rawTopic(42L<<20,true)==42&&CatalogWire.rawTopic(1,true)==1&&CatalogWire.rawTopic(1L<<20,true)==1,"Legacy and General topics");
            check(CatalogWire.rawTopic(42,true)==-1&&!CatalogWire.serverMessage(123),"Reject raw legacy IDs");
            rejects(()->CatalogWire.chatId(Long.MAX_VALUE),"overflow channel");
            rejects(()->CatalogWire.messageId(Long.MAX_VALUE),"overflow message");
            rejects(()->CatalogWire.header("ReplayCatalogV1 1234567890 42 "+h.digest+" 129 20",h.filename()),"oversized count");
            rejects(()->CatalogWire.header("ReplayCatalogV1 1234567890 42 "+h.digest+" 2 20","wrong.gz"),"wrong filename");
            String caption="ReplayCatalogV1 1234567890 42 "+h.digest+" 2 20";
            check(CatalogWire.header(caption,h.filename().replace(".json.gz","_json.gz")).digest.equals(h.digest),"TDL inner extension normalization");
            rejects(()->CatalogWire.header(caption,h.filename().replace(".json.gz","__json.gz")),"unexpected normalized extension");
            rejects(()->CatalogWire.header(caption,h.filename().replace(h.digest.substring(0,24),"f".repeat(24)).replace(".json.gz","_json.gz")),"wrong normalized digest");
            rejects(()->CatalogWire.header(caption,h.filename().replace("_42_","_43_").replace(".json.gz","_json.gz")),"wrong normalized topic");
            rejects(()->CatalogDocument.parse(utf8(sample),header(sample,43,2)),"scope mismatch");
            rejects(()->CatalogDocument.parse(utf8(sample.replace("24000000","24000001")),h),"wrong digest");
            rejects(()->parse(sample.replace("\"message\": 101","\"message\": 100")),"duplicate entry");
            rejects(()->parse(sample.replace("\"version\": 1","\"version\": 2")),"unknown version");
            rejects(()->parse(sample.replace("\"bytes\": 24000000","\"bytes\": -1")),"negative bytes");
            rejects(()->parse(sample.replace("\"duration_ms\": 180000","\"duration_ms\": \"180000\"")),"string numeric value");
            rejects(()->parse(sample.replace("\"version\": 1","\"version\": 2, \"version\": 1")),"duplicate JSON key");
            rejects(()->parse(sample.replace("\"Example song\"","\""+"x".repeat(4097)+"\"")),"oversized tag");
            rejects(()->parse(sample+"{}"),"trailing JSON data");
            rejects(()->CatalogJson.parse("[".repeat(18)+"]".repeat(18)),"excess nesting");
            rejects(()->CatalogWire.utf8(new byte[]{(byte)0xc3,0x28}),"invalid UTF-8");
            byte[] oversized=new byte[CatalogWire.MAX_JSON+1];
            rejects(()->CatalogWire.unpack(new ByteArrayInputStream(gz(oversized)),CatalogWire.sha(oversized)),"gzip expansion cap");
            byte[] compressed=gz(utf8(sample));compressed[compressed.length-1]^=1;
            rejects(()->CatalogWire.unpack(new ByteArrayInputStream(compressed),h.digest),"corrupt gzip");
            String badGain=sample.replace("-5.0 dB","NaN").replace("0.92","999");
            check(!parse(badGain).entries.get(0).gain().present(),"Reject nonfinite/out-of-range gains");
            // Shared bounded JPEG reference, followed by invalid size/digest checks.
            byte[] jpg=Files.readAllBytes(Paths.get(args[1]));
            check(CatalogDocument.jpegDimensions(jpg),"Actual JPEG dimensions");
            String hash=CatalogWire.sha(jpg),encoded=Base64.getEncoder().encodeToString(jpg);
            String art=sample.replace("\"artwork\": {}","\"artwork\": {\""+hash+"\": \""+encoded+"\"}")
                    .replace("\"embedded_art_complete\": true","\"artwork\": \""+hash+"\", \"embedded_art_complete\": true");
            var shared=parse(art);
            check(shared.images.size()==1&&shared.entries.get(0).artwork.equals(shared.entries.get(1).artwork),"Shared artwork");
            rejects(()->parse(art.replace(hash,"f".repeat(64))),"invalid JPEG hash");
            rejects(()->parse(art.replace("\"artwork\": {\""+hash+"\": \""+encoded+"\"}","\"artwork\": {}")),"missing artwork payload");
            byte[] big=jpg.clone();
            for(int i=2;i+8<big.length;i++)if((big[i]&255)==255&&(big[i+1]&255)==192){big[i+7]=3;big[i+8]=0;break;}
            check(!CatalogDocument.jpegDimensions(big),"Oversized decoded image dimensions");
        }finally{tmp.delete();}
        System.out.println("Replay catalog protocol, scope, variants, gzip, JSON, artwork and gain checks passed");
    }
}

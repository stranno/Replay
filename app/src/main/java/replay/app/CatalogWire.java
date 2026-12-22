package replay.app;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.security.*;
import java.util.regex.*;
import java.util.zip.GZIPInputStream;

/** ReplayCatalogV1 transport guards, shared with host-side regression tests. */
public final class CatalogWire {
    private CatalogWire() {}
    public static final int MAX_JSON=8*1024*1024, MAX_COMPRESSED=9*1024*1024, MAX_ART=512*1024;
    private static final Pattern CAPTION=Pattern.compile("ReplayCatalogV1 ([1-9][0-9]*) (0|[1-9][0-9]*) ([0-9a-f]{64}) ([1-9][0-9]*) (0|[1-9][0-9]*)");
    public static final class Header {
        public final long chat,topic;
        public final int count;
        public final String digest;
        Header(long chat,long topic,int count,String digest){this.chat=chat;this.topic=topic;this.count=count;this.digest=digest;}
        public String filename(){return "replay_catalog_v1_"+chat+"_"+topic+"_"+digest.substring(0,24)+".json.gz";}
    }
    public static Header header(String caption,String filename) {
        Matcher m=CAPTION.matcher(caption);
        if(!m.matches())throw new IllegalArgumentException("Invalid caption");
        long chat=Long.parseLong(m.group(1)),topic=Long.parseLong(m.group(2));
        int count=Integer.parseInt(m.group(4));
        Long.parseLong(m.group(5)); // Informational only.
        if(count<1||count>128||topic>Integer.MAX_VALUE)throw new IllegalArgumentException("Invalid scope/count");
        chatId(chat);
        Header h=new Header(chat,topic,count,m.group(3));
        // TDL can sanitize the inner extension during upload. Accept only the
        // two exact spellings of the same scoped, digest-derived filename.
        if(!h.filename().equals(filename)&&!h.filename().replace(".json.gz","_json.gz").equals(filename))
            throw new IllegalArgumentException("Wrong filename");
        return h;
    }
    public static long chatId(long id){
        if(id<=0||id>Long.MAX_VALUE-1000000000000L)throw new IllegalArgumentException("Invalid channel");
        return -1000000000000L-id;
    }
    public static long messageId(long id){
        if(id<=0||id>Integer.MAX_VALUE)throw new IllegalArgumentException("Invalid server message");
        return id<<20;
    }
    public static boolean serverMessage(long id){return id>0&&(id&((1L<<20)-1))==0&&(id>>>20)<=Integer.MAX_VALUE;}
    public static long rawTopic(long id, boolean legacy){
        if(id==0)return 0;
        if(!legacy)return id>0&&id<=Integer.MAX_VALUE?id:-1;
        if(id==1)return 1; // Some older APIs expose General as the literal 1.
        return serverMessage(id)?id>>>20:-1;
    }
    public static boolean recordingId(String id){return id.matches("sha256:[0-9a-f]{64}");}
    public static String sha(byte[] bytes){
        try {
            byte[] d=MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder s=new StringBuilder(64);
            for(byte b:d)s.append("0123456789abcdef".charAt((b&255)>>>4)).append("0123456789abcdef".charAt(b&15));
            return s.toString();
        }catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    public static byte[] unpack(InputStream in,String digest)throws IOException{
        try(GZIPInputStream gz=new GZIPInputStream(in);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] chunk=new byte[16384];int n;
            while((n=gz.read(chunk))!=-1){
                if(n>MAX_JSON-out.size())throw new IOException("Catalog too large");
                out.write(chunk,0,n);
            }
            byte[] data=out.toByteArray();
            if(!sha(data).equals(digest))throw new IOException("Catalog digest mismatch");
            return data;
        }
    }
    public static String utf8(byte[] data)throws CharacterCodingException{
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
    }
}

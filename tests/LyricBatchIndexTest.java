package replay.app;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
public final class LyricBatchIndexTest {
    private static String fingerprint(int n)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(("song-"+n).getBytes(StandardCharsets.UTF_8)));
    }
    public static void main(String[] args)throws Exception{
        LyricBatchIndex index=new LyricBatchIndex();
        for(int i=0;i<256;i++)index.add(fingerprint(i));
        String encoded=index.encode();
        if(encoded.length()!=683||encoded.length()+64+64+20>1024)throw new AssertionError("caption limit");
        LyricBatchIndex restored=LyricBatchIndex.decode(encoded);
        for(int i=0;i<256;i++)if(!restored.mightContain(fingerprint(i)))throw new AssertionError("false negative");
        int falsePositive=0;
        for(int i=256;i<10256;i++)if(restored.mightContain(fingerprint(i)))falsePositive++;
        if(falsePositive>100)throw new AssertionError("excessive false positives "+falsePositive);
        try{LyricBatchIndex.decode("bad");throw new AssertionError("invalid index accepted");}catch(IllegalArgumentException expected){}
        System.out.println("Lyric index: "+falsePositive+"/10000 false positives");
    }
}

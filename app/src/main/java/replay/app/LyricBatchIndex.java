package replay.app;

import java.util.Base64;

/** A 4096-bit, five-position Bloom index for SHA-256 lyric fingerprints.
 * A negative result is definitive; a positive result only permits checking the
 * actual authenticated-by-digest document. No lyrics or full fingerprints are in captions. */
public final class LyricBatchIndex {
    private static final int BYTES=512, MASK=4095;
    private final byte[] bits;
    public LyricBatchIndex(){bits=new byte[BYTES];}
    private LyricBatchIndex(byte[] bits){this.bits=bits;}
    public static LyricBatchIndex decode(String text){
        byte[] b=Base64.getUrlDecoder().decode(text);
        if(b.length!=BYTES||!Base64.getUrlEncoder().withoutPadding().encodeToString(b).equals(text))throw new IllegalArgumentException("Invalid lyric index");
        return new LyricBatchIndex(b);
    }
    private static int position(String fp,int i){
        if(fp.length()!=64)throw new IllegalArgumentException("Invalid fingerprint");
        int x=0;
        for(int p=i*4;p<i*4+4;p++){int n=Character.digit(fp.charAt(p),16);if(n<0)throw new IllegalArgumentException("Invalid fingerprint");x=x*16+n;}
        return x&MASK;
    }
    public void add(String fp){for(int i=0;i<5;i++){int p=position(fp,i);bits[p>>>3]|=(byte)(1<<(p&7));}}
    public boolean mightContain(String fp){for(int i=0;i<5;i++){int p=position(fp,i);if((bits[p>>>3]&(1<<(p&7)))==0)return false;}return true;}
    public String encode(){return Base64.getUrlEncoder().withoutPadding().encodeToString(bits);}
}

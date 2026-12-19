package replay.app;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.Arrays;

/** Repair only complete, strictly reversible UTF-8 byte sequences misread as Latin-1/CP1252.
 * Ordinary Unicode (including valid accents, CJK, emoji and literal isolated Ã) is unchanged. */
public final class TextRepair {
    private static final Charset WINDOWS=Charset.forName("windows-1252");
    private TextRepair(){}
    public static String clean(String input){
        if(input==null||input.isEmpty())return input;
        String s=input;
        for(int pass=0;pass<2;pass++){
            StringBuilder out=new StringBuilder();
            for(int i=0;i<s.length();){
                int lead=byteOf(s.charAt(i));
                int n=lead>=0xC2&&lead<=0xDF?2:lead>=0xE0&&lead<=0xEF?3:lead>=0xF0&&lead<=0xF4?4:0;
                String decoded=null;
                if(n>0&&i+n<=s.length()){
                    byte[] b=new byte[n];b[0]=(byte)lead;boolean valid=true;
                    for(int j=1;j<n;j++){int k=byteOf(s.charAt(i+j));if(k<0x80||k>0xBF){valid=false;break;}b[j]=(byte)k;}
                    if(valid)try{
                        String d=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
                        int cp=d.codePointAt(0);
                        if(!Character.isISOControl(cp)&&cp!=0xFFFD&&Arrays.equals(b,d.getBytes(StandardCharsets.UTF_8)))decoded=d;
                    }catch(CharacterCodingException ignored){}
                }
                if(decoded!=null){out.append(decoded);i+=n;}else out.append(s.charAt(i++));
            }
            String next=out.toString();if(next.equals(s))break;s=next;
        }
        return s;
    }
    private static int byteOf(char c){
        if(c<=255)return c;
        try{
            ByteBuffer b=WINDOWS.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(new char[]{c}));
            return b.remaining()==1?b.get()&255:-1;
        }catch(CharacterCodingException e){return -1;}
    }
}

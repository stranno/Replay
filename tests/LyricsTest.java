package replay.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class LyricsTest {
    private static void check(boolean value,String what){if(!value)throw new AssertionError(what);}
    private static byte[] utf(String text){return text.getBytes(StandardCharsets.UTF_8);}
    private static void le(ByteArrayOutputStream o,int v){for(int i=0;i<4;i++)o.write(v >>> (i*8));}
    private static void be(ByteArrayOutputStream o,int v){for(int i=3;i>=0;i--)o.write(v >>> (i*8));}
    private static byte[] comments(String... tags)throws Exception{
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        le(o,4);o.write(utf("test"));le(o,tags.length);
        for(String t:tags){byte[] b=utf(t);le(o,b.length);o.write(b);}return o.toByteArray();
    }
    private static byte[] flac(String... tags)throws Exception{
        ByteArrayOutputStream o=new ByteArrayOutputStream();o.write(utf("fLaC"));o.write(0x84);
        byte[] c=comments(tags);o.write((c.length>>16)&255);o.write((c.length>>8)&255);o.write(c.length&255);o.write(c);
        return o.toByteArray();
    }
    private static byte[] ogg(String... tags)throws Exception{
        ByteArrayOutputStream payload=new ByteArrayOutputStream();payload.write(utf("OpusTags"));payload.write(comments(tags));
        byte[] data=payload.toByteArray();check(data.length<255,"fixture lengths");byte[] page=new byte[27];System.arraycopy(utf("OggS"),0,page,0,4);page[26]=1;
        ByteArrayOutputStream o=new ByteArrayOutputStream();o.write(page);o.write(data.length);o.write(data);return o.toByteArray();
    }
    private static byte[] mp3()throws Exception{
        ByteArrayOutputStream frame=new ByteArrayOutputStream();frame.write(3);frame.write(utf("eng"));frame.write(0);frame.write(utf("A test line"));
        byte[] f=frame.toByteArray();
        ByteArrayOutputStream tag=new ByteArrayOutputStream();tag.write(utf("USLT"));be(tag,f.length);tag.write(new byte[2]);tag.write(f);
        ByteArrayOutputStream o=new ByteArrayOutputStream();o.write(utf("ID3"));o.write(new byte[]{3,0,0,0,0,0,(byte)tag.size()});o.write(tag.toByteArray());
        o.write(new byte[]{(byte)0xff,(byte)0xfb,(byte)0x90,0});return o.toByteArray();
    }
    private static EmbeddedLyrics.Result inspect(File f,byte[] raw)throws Exception{Files.write(f.toPath(),raw);return EmbeddedLyrics.scan(f);}
    public static void main(String[] args)throws Exception{
        LyricText sample = LyricText.parse("[00:01.00]Alpha\n[00:03.00]Beta");
        check(sample.preview(500).isEmpty(), "before first cue");
        check(sample.preview(3000).equals("Beta"), "active cue");
        check(LyricText.parse("Alpha\nBeta").preview(9000).equals("Alpha"), "plain text");
        String longLine = LyricText.parse("X".repeat(46) + "🌟abc").preview(0);
        check(longLine.endsWith("🌟…"), "unicode truncation");
        LyricText doc=LyricText.parse("[offset:100]\n[00:02.00]<00:02.00>One <00:02.40>two\n[00:05.00]Three");
        check(doc.precision==2&&doc.lines.size()==2,"enhanced LRC");
        check(doc.active(2099)==-1&&doc.active(2100)==0&&doc.active(5100)==1,"lookup and offset");
        check(doc.lines.get(0).parts.get(1).start==2500,"word start");
        LyricText xml=LyricText.parse("<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"1s\" end=\"4s\"><span begin=\"1s\" end=\"2s\">One</span> <span begin=\"2s\" end=\"4s\">two</span></p></div></body></tt>");
        check(xml.precision==2&&xml.lines.get(0).parts.get(1).start==2000,"TTML timing");
        check(LyricText.parse("A plain line\nAnother line").precision==0,"plain");
        check(LyricText.parse("<?xml version=\"1.0\"?><!DOCTYPE tt [<!ENTITY x SYSTEM \"file:///dev/null\">]><tt>&x;</tt>").lines.isEmpty(),"reject DTD");
        File f=File.createTempFile("replay-fixture",".bin");
        try{
            check(inspect(f,flac("TITLE=Example")).state.equals("ABSENT"),"FLAC absent");
            EmbeddedLyrics.Result embedded=inspect(f,flac("UNSYNCEDLYRICS=A test line","LYRICS=[00:01.00]Timed"));
            check(embedded.state.equals("PRESENT")&&embedded.text.contains("Timed"),"FLAC prefer synced");
            check(inspect(f,ogg("LYRICS=Test line")).state.equals("PRESENT"),"Ogg Opus lyrics");
            check(inspect(f,ogg("ARTIST=Test")).state.equals("ABSENT"),"Ogg absent");
            check(inspect(f,mp3()).text.equals("A test line"),"ID3 USLT");
            check(inspect(f,new byte[]{'f','L','a','C',(byte)0x84,0,0,100}).state.equals("UNKNOWN"),"truncated metadata");
            check(inspect(f,new byte[]{0,0,0,0}).state.equals("UNKNOWN"),"unsupported");
            String raw="{\"version\":2,\"records\":[{\"value\":\"áéíóú\"}]}";
            PersonalWire.write(f,raw);
            check(PersonalWire.read(f,1024).equals(raw),"gzip roundtrip");
            check(PersonalWire.digest(raw).length()==64&&!PersonalWire.digest(raw).equals(PersonalWire.digest(raw+" ")),"digest");
            boolean bounded=false;try{PersonalWire.read(f,8);}catch(IOException expected){bounded=true;}
            check(bounded,"decompression limit");
        }finally{f.delete();}
    }
}

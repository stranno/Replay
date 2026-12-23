package replay.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class PrefixTagsTest {
    private static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static byte[] utf(String text){return text.getBytes(StandardCharsets.UTF_8);}
    private static void le(ByteArrayOutputStream o,int v){for(int i=0;i<4;i++)o.write(v >>> (i*8));}
    private static byte[] comments(String... tags)throws Exception{
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        le(o,4);o.write(utf("test"));le(o,tags.length);
        for(String t:tags){byte[] b=utf(t);le(o,b.length);o.write(b);}return o.toByteArray();
    }
    private static void block(ByteArrayOutputStream o,int type,byte[] content)throws Exception{
        o.write(type);o.write(content.length>>16);o.write(content.length>>8);o.write(content.length);o.write(content);
    }
    private static byte[] flac(String... tags)throws Exception{
        ByteArrayOutputStream o=new ByteArrayOutputStream();o.write(utf("fLaC"));
        byte[] stream=new byte[34];long bits=(48000L<<44)|(2L*48000);
        for(int i=17;i>=10;i--){stream[i]=(byte)bits;bits>>>=8;}
        block(o,0,stream);block(o,1,new byte[100]);block(o,0x84,comments(tags));return o.toByteArray();
    }
    private static byte[] flacWithPicture()throws Exception{
        byte[] base=flac("TITLE=Song","ARTIST=Artist","ALBUM=Early album");
        base[4+4+34+4+100]=4; // comment block is no longer the last metadata block
        ByteArrayOutputStream o=new ByteArrayOutputStream();o.write(base);
        ByteArrayOutputStream pic=new ByteArrayOutputStream();
        try(DataOutputStream d=new DataOutputStream(pic)){
            d.writeInt(3);d.writeInt(10);d.write(utf("image/jpeg"));d.writeInt(0);
            d.writeInt(100);d.writeInt(100);d.writeInt(24);d.writeInt(0);
            d.writeInt(200000);d.write(new byte[200000]);
        }
        block(o,0x86,pic.toByteArray());return o.toByteArray();
    }
    private static void multiLacePage(ByteArrayOutputStream out,byte[] packet,int seq,int flag)throws Exception{
        int count=packet.length/255+1;
        check(count<256,"fixture packet");
        byte[] h=new byte[27];System.arraycopy(utf("OggS"),0,h,0,4);h[5]=(byte)flag;h[18]=(byte)seq;h[26]=(byte)count;
        out.write(h);for(int i=0;i<count-1;i++)out.write(255);
        out.write(packet.length%255);out.write(packet);
    }
    private static void page(ByteArrayOutputStream out,byte[] packet,int seq,int flag)throws Exception{
        check(packet.length<255,"fixture packet");
        byte[] h=new byte[27];System.arraycopy(utf("OggS"),0,h,0,4);h[5]=(byte)flag;h[18]=(byte)seq;h[26]=1;
        out.write(h);out.write(packet.length);out.write(packet);
    }
    private static byte[] ogg(boolean opus,String... tags)throws Exception{
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        byte[] id=opus?utf("OpusHead"):new byte[]{1,'v','o','r','b','i','s'};
        page(o,id,0,2);
        ByteArrayOutputStream c=new ByteArrayOutputStream();
        if(opus)c.write(utf("OpusTags"));else{c.write(3);c.write(utf("vorbis"));}
        c.write(comments(tags));if(!opus)c.write(1);
        page(o,c.toByteArray(),1,0);return o.toByteArray();
    }
    private static void id3Frame(ByteArrayOutputStream o,String id,byte[] bytes)throws Exception{
        o.write(utf(id));int n=bytes.length;
        o.write(n>>24);o.write(n>>16);o.write(n>>8);o.write(n);o.write(0);o.write(0);o.write(bytes);
    }
    private static byte[] id3()throws Exception{
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        id3Frame(body,"TIT2",new byte[]{0,'E','l',' ','m',(byte)0xE1,'s'});
        id3Frame(body,"TALB",new byte[]{3,'A','l','b','u','m'});
        id3Frame(body,"TPE2",utf("\u0003Various Artists"));
        id3Frame(body,"TXXX",utf("\u0003REPLAYGAIN_TRACK_GAIN\u0000-7.5 dB"));
        id3Frame(body,"APIC",new byte[]{0,'i','m','a','g','e','/','j','p','e','g',0,3,0,1,2,3});
        byte[] b=body.toByteArray();ByteArrayOutputStream o=new ByteArrayOutputStream();
        o.write(new byte[]{'I','D','3',3,0,0,0,0,(byte)(b.length>>7),(byte)(b.length&127)});o.write(b);
        return o.toByteArray();
    }
    public static void main(String[] args)throws Exception{
        File f=File.createTempFile("replay-prefix",".bin");
        try{
            byte[] flac=flac("TITLE=Example","ARTIST=Test","ALBUM=Collection","ALBUMARTIST=Various Artists","GENRE=Electronic","LYRICS=[00:01.00]Test line","REPLAYGAIN_TRACK_GAIN=-6.5 dB","REPLAYGAIN_ALBUM_PEAK=1.02");
            // A sparse file may report a huge length even though only a prefix is trustworthy.
            try(RandomAccessFile r=new RandomAccessFile(f,"rw")){r.write(flac);r.setLength(50L*1024*1024);}
            PrefixTags.Result r=PrefixTags.scan(f,4);
            check(r.state.equals("NEED")&&r.needed==8,"need first metadata header");
            r=PrefixTags.scan(f,flac.length-1);
            check(r.state.equals("NEED")&&r.needed==flac.length,"never read unverified sparse tail");
            r=PrefixTags.scan(f,flac.length);
            check(r.state.equals("READY")&&r.duration==2&&r.genre.equals("Electronic")&&r.title.equals("Example"),"FLAC metadata before audio");
            check(r.albumArtist.equals("Various Artists")&&r.artist.equals("Test"),"Independent FLAC album and track artists");
            check(r.lyrics.state.equals("PRESENT")&&r.lyrics.text.contains("Test line"),"embedded synced lyrics");
            check(r.gain.track==-6.5&&r.gain.albumPeak==1.02,"FLAC ReplayGain");
            byte[] noLyrics=flac("TITLE=Example");Files.write(f.toPath(),noLyrics);
            check(PrefixTags.scan(f,noLyrics.length).lyrics.state.equals("ABSENT"),"verified absent");
            for(boolean opus:new boolean[]{true,false}){
                byte[] ogg=ogg(opus,"TITLE=Ogg",opus?"ALBUM_ARTIST=Various Artists":"ALBUM ARTIST=Various Artists","LYRICS=Test line","REPLAYGAIN_TRACK_GAIN=-4 dB");Files.write(f.toPath(),ogg);
                check(PrefixTags.scan(f,ogg.length-1).state.equals("NEED"),"incomplete comment");
                r=PrefixTags.scan(f,ogg.length);
                check(r.state.equals("READY")&&r.title.equals("Ogg")&&r.lyrics.state.equals("PRESENT"),"Ogg metadata");
                check(r.gain.track==-4,"Ogg ReplayGain");
                check(r.albumArtist.equals("Various Artists"),"Ogg album artist aliases");
            }
            Files.write(f.toPath(),utf("ID3abc"));
            check(PrefixTags.scan(f,6).state.equals("NEED"),"ID3 header needs more");
            byte[] id3=id3();Files.write(f.toPath(),id3);
            r=PrefixTags.scan(f,id3.length-1);
            check(r.state.equals("NEED")&&r.title.equals("El más")&&r.album.equals("Album")&&r.art==null,"ID3 complete early frames before incomplete picture");
            check(r.lyrics.state.equals("UNKNOWN"),"incomplete ID3 lyrics unknown");
            r=PrefixTags.scan(f,id3.length);
            check(r.state.equals("READY")&&r.title.equals("El más")&&r.album.equals("Album"),"ID3v2 metadata");
            check(java.util.Arrays.equals(r.art,new byte[]{1,2,3}),"ID3 artwork");
            check(r.albumArtist.equals("Various Artists"),"ID3 TPE2 album artist");
            check(r.gain.track==-7.5,"ID3 user-defined ReplayGain");
            check(r.lyrics.state.equals("UNKNOWN"),"ID3 trailer not verified");
            check(TextRepair.clean("El mÃ¡s sucio de los nombres").equals("El más sucio de los nombres"),"mojibake repair");
            check(TextRepair.clean("Niño — Αθήνα — 東京 — 😀").equals("Niño — Αθήνα — 東京 — 😀"),"valid Unicode preserved");
            check(TextRepair.clean("Itâ€™s mÃƒÂ¡s").equals("It’s más"),"CP1252 and double misencoding");
            check(TextRepair.clean("SÃO Ã").equals("SÃO Ã"),"isolated legitimate character");
            byte[] largePicture=flacWithPicture();
            try(RandomAccessFile sparse=new RandomAccessFile(f,"rw")){sparse.write(largePicture);sparse.setLength(50L*1024*1024);}
            r=PrefixTags.scan(f,65536);
            check(r.state.equals("NEED")&&r.album.equals("Early album")&&r.art==null,"FLAC album before large cover");
            check(r.lyrics.state.equals("UNKNOWN"),"partial FLAC must not claim lyrics absent");
            r=PrefixTags.scan(f,largePicture.length);
            check(r.state.equals("READY")&&r.art.length==200000&&r.lyrics.state.equals("ABSENT"),"complete FLAC cover and lyric state");
            ByteArrayOutputStream partialOgg=new ByteArrayOutputStream();
            page(partialOgg,utf("OpusHead"),0,2);
            ByteArrayOutputStream packet=new ByteArrayOutputStream();
            packet.write(utf("OpusTags"));packet.write(comments("TITLE=Song","ARTIST=Artist","ALBUM=Early Ogg","COMMENT="+"X".repeat(2000)));
            int start=partialOgg.size();
            multiLacePage(partialOgg,packet.toByteArray(),1,0);
            Files.write(f.toPath(),partialOgg.toByteArray());
            int verified=start+27+packet.size()/255+1+255;
            r=PrefixTags.scan(f,verified);
            check(r.state.equals("NEED")&&r.album.equals("Early Ogg")&&r.lyrics.state.equals("UNKNOWN"),"Ogg complete comments before incomplete packet");
            check(PrefixTags.scan(f,partialOgg.size()).state.equals("READY"),"complete Ogg packet");
            byte[] broken=flac.clone();broken[4]=4;Files.write(f.toPath(),broken);
            check(PrefixTags.scan(f,broken.length).state.equals("FALLBACK"),"invalid STREAMINFO");
        }finally{f.delete();}
    }
}

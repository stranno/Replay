package replay.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/** Read native FLAC, leading ID3v2 and first-stream Vorbis/Opus metadata from a verified contiguous prefix.
 * File length alone is not evidence that bytes have arrived: TDLib can create sparse files.
 * Other containers and malformed/oversized metadata always fall back to complete-file inspection. */
public final class PrefixTags {
    static final long LIMIT = 32L * 1024 * 1024;
    private static final int TAG_LIMIT = 8 * 1024 * 1024, ART_LIMIT = 4 * 1024 * 1024;
    public static final class Result {
        public final String state; // READY, NEED, FALLBACK
        public final long needed;
        public final String title, artist, album, albumArtist, genre;
        public final int duration;
        public final byte[] art;
        public final EmbeddedLyrics.Result lyrics;
        public final AudioDsp.Gain gain;
        Result(String state,long needed,Tags t) {
            this.state=state;this.needed=needed;title=t.title;artist=t.artist;album=t.album;
            albumArtist=t.albumArtist;genre=t.genre;duration=t.duration;art=t.art;lyrics=t.lyrics.result();gain=t.gain.result();
        }
    }
    private static final class Tags {
        String title="",artist="",album="",albumArtist="",genre="";
        int duration;
        byte[] art;
        final EmbeddedLyrics.Found lyrics=new EmbeddedLyrics.Found();
        final AudioDsp.GainTags gain=new AudioDsp.GainTags();
    }
    private static final class Need extends IOException {
        final long bytes;
        Need(long bytes){this.bytes=bytes;}
    }
    private static final class Reader implements Closeable {
        final RandomAccessFile f; final long prefix;
        Reader(File file,long prefix)throws IOException{
            f=new RandomAccessFile(file,"r");this.prefix=Math.min(Math.max(0,prefix),f.length());
        }
        void require(long end)throws IOException {
            if(end<0||end>LIMIT)throw new IOException("Metadata limit");
            if(end>prefix)throw new Need(end);
        }
        byte[] read(int n)throws IOException {
            long end=f.getFilePointer()+n;
            if(n<0||n>TAG_LIMIT)throw new IOException("Block limit");
            require(end);byte[] b=new byte[n];f.readFully(b);return b;
        }
        void skip(long n)throws IOException {
            long end=f.getFilePointer()+n;require(end);f.seek(end);
        }
        public void close()throws IOException{f.close();}
    }
    public static Result scan(File file,long verifiedPrefix) {
        Tags tags=new Tags();
        try(Reader r=new Reader(file,verifiedPrefix)){
            byte[] magic=r.read(4);
            if(eq(magic,0,"fLaC"))flac(r,tags);
            else if(eq(magic,0,"OggS")){r.f.seek(0);ogg(r,tags);}
            else if(eq(magic,0,"ID3")){r.f.seek(0);id3(r,tags);return new Result("READY",0,tags);}
            else return new Result("FALLBACK",0,new Tags());
            if(tags.lyrics.unknown&&!tags.lyrics.present)return new Result("FALLBACK",0,new Tags());
            return new Result("READY",0,tags);
        }catch(Need more){
            // Retain only fields that were fully parsed within the verified prefix.
            // Missing embedded lyrics are still UNKNOWN until all relevant tags arrive.
            tags.lyrics.unknown=true;
            return new Result("NEED",more.bytes,tags);
        }catch(Exception invalid){
            return new Result("FALLBACK",0,new Tags());
        }
    }
    private static int u(byte b){return b&255;}
    private static long little(byte[] b,int at){return u(b[at])|((long)u(b[at+1])<<8)|((long)u(b[at+2])<<16)|((long)u(b[at+3])<<24);}
    private static long big(byte[] b,int at){return ((long)u(b[at])<<24)|((long)u(b[at+1])<<16)|((long)u(b[at+2])<<8)|u(b[at+3]);}
    private static boolean eq(byte[] b,int at,String s){
        byte[] p=s.getBytes(StandardCharsets.US_ASCII);if(at+p.length>b.length)return false;
        for(int i=0;i<p.length;i++)if(b[at+i]!=p[i])return false;return true;
    }
    private static int sync(byte[] b,int at)throws IOException{
        int n=0;
        for(int i=at;i<at+4;i++){if((b[i]&128)!=0)throw new IOException("Invalid ID3 size");n=(n<<7)|u(b[i]);}
        return n;
    }
    private static byte[] unsync(byte[] bytes){
        ByteArrayOutputStream out=new ByteArrayOutputStream(bytes.length);
        for(int i=0;i<bytes.length;i++){out.write(bytes[i]);if(u(bytes[i])==255&&i+1<bytes.length&&bytes[i+1]==0)i++;}
        return out.toByteArray();
    }
    private static java.nio.charset.Charset charset(int e)throws IOException{
        switch(e){case 0:return StandardCharsets.ISO_8859_1;case 1:return StandardCharsets.UTF_16;case 2:return StandardCharsets.UTF_16BE;case 3:return StandardCharsets.UTF_8;default:throw new IOException("Unknown ID3 encoding");}
    }
    private static int endText(byte[] b,int start,int e){
        int stride=e==1||e==2?2:1;
        for(int i=start;i+stride<=b.length;i+=stride)if(b[i]==0&&(stride==1||b[i+1]==0))return i;
        return b.length;
    }
    private static String text(byte[] b)throws IOException{
        if(b.length==0)return "";
        int e=u(b[0]);int end=endText(b,1,e);
        String val=TextRepair.clean(new String(b,1,end-1,charset(e)).replace("\uFEFF","").trim());
        return val.length()>512?val.substring(0,512):val;
    }
    private static void id3(Reader r,Tags t)throws IOException{
        byte[] h=r.read(10);int ver=u(h[3]),flags=u(h[5]),len=sync(h,6);
        if(ver<2||ver>4||(ver==2&&(flags&64)!=0))throw new IOException("Unsupported ID3");
        if(len>TAG_LIMIT)throw new IOException("ID3 tag limit");
        // Ordinary ID3v2 frames can be read independently. Global unsynchronization
        // in older versions changes byte offsets, so retain the complete-tag path.
        int available=(int)Math.min(len,Math.max(0,r.prefix-10));
        boolean full=available==len;
        if(ver<4&&(flags&128)!=0&&!full)throw new Need(10L+len);
        byte[] data=r.read(available);
        if(ver<4&&(flags&128)!=0)data=unsync(data);
        int declared=full?data.length:len;
        int p=0;
        if(ver>=3&&(flags&64)!=0){
            if(declared<4)throw new IOException("ID3 extended header");
            if(data.length<4)throw new Need(14);
            long x=ver==4?sync(data,0):big(data,0)+4;
            if(x<4||x>declared)throw new IOException("ID3 extended header");
            if(x>data.length)throw new Need(10L+x);
            p=(int)x;
        }
        int hdr=ver==2?6:10;
        while(p+hdr<=declared){
            if(p>=data.length)throw new Need(10L+p+hdr);
            if(data[p]==0)break;
            if(p+hdr>data.length)throw new Need(10L+p+hdr);
            String id=new String(data,p,ver==2?3:4,StandardCharsets.US_ASCII);
            if(!id.matches("[A-Z0-9]+"))throw new IOException("Invalid ID3 frame");
            long size=ver==2?((u(data[p+3])<<16)|(u(data[p+4])<<8)|u(data[p+5])):ver==4?sync(data,p+4):big(data,p+4);
            int ff=ver==2?0:u(data[p+9]);p+=hdr;
            if(size>declared-p)throw new IOException("Invalid ID3 frame size");
            if(size>data.length-p)throw new Need(10L+p+size);
            int n=(int)size;
            boolean text=id.equals("TIT2")||id.equals("TT2")||id.equals("TPE1")||id.equals("TP1")||id.equals("TPE2")||id.equals("TP2")||id.equals("TALB")||id.equals("TAL")||id.equals("TCON")||id.equals("TCO");
            boolean art=id.equals("APIC")||id.equals("PIC");
            boolean user=id.equals("TXXX")||id.equals("TXX");
            if((text||art||user)&&n>0){
                if((ver==3&&(ff&224)!=0)||(ver==4&&(ff&77)!=0)){if(user){p+=n;continue;}throw new IOException("Unsupported ID3 frame flags");}
                byte[] frame=java.util.Arrays.copyOfRange(data,p,p+n);
                if(ver==4&&((ff&2)!=0||(flags&128)!=0))frame=unsync(frame);
                if(user){
                    if(frame.length>1){
                        int e=u(frame[0]),end=endText(frame,1,e),valueStart=end+(e==1||e==2?2:1);
                        if(valueStart<frame.length){
                            String key=new String(frame,1,end-1,charset(e)).replace("\uFEFF","").trim();
                            String value=new String(frame,valueStart,frame.length-valueStart,charset(e)).replace("\uFEFF","").replace("\u0000","").trim();
                            if(albumArtistKey(key)&&t.albumArtist.isEmpty())t.albumArtist=TextRepair.clean(value.length()>512?value.substring(0,512):value);
                            t.gain.add(key,value);
                        }
                    }
                }else if(text){
                    String value=text(frame);
                    if(id.equals("TIT2")||id.equals("TT2"))t.title=value;
                    else if(id.equals("TPE1")||id.equals("TP1"))t.artist=value;
                    else if(id.equals("TPE2")||id.equals("TP2"))t.albumArtist=value;
                    else if(id.equals("TALB")||id.equals("TAL"))t.album=value;
                    else t.genre=value;
                }else if(t.art==null&&frame.length>=6){
                    int e=u(frame[0]);charset(e);
                    int mimeEnd=ver==2?4:endText(frame,1,0)+1;
                    if(mimeEnd+1<frame.length){
                        int description=mimeEnd+1;
                        int start=endText(frame,description,e)+(e==1||e==2?2:1);
                        if(start<frame.length&&frame.length-start<=ART_LIMIT)t.art=java.util.Arrays.copyOfRange(frame,start,frame.length);
                    }
                }
            }
            p+=n;
        }
        r.require(10L+len); // exact full tag required before the existing lyrics reader
        r.f.seek(0);EmbeddedLyrics.id3(r.f,t.lyrics);
        // ID3v1/APEv2/Lyrics3 can be at EOF. Never claim lyrics absent from an ID3v2 prefix.
        if(!t.lyrics.present)t.lyrics.unknown=true;
    }
    private static void flac(Reader r,Tags t)throws IOException {
        boolean last=false;int count=0;
        while(!last){
            if(++count>1024)throw new IOException("Too many FLAC blocks");
            byte[] h=r.read(4);int type=u(h[0])&127;last=(u(h[0])&128)!=0;
            int n=(u(h[1])<<16)|(u(h[2])<<8)|u(h[3]);
            if(count==1&&(type!=0||n!=34))throw new IOException("STREAMINFO expected");
            if(type==127)throw new IOException("Invalid block");
            if(type==0){
                if(n!=34||count!=1)throw new IOException("Invalid STREAMINFO");
                byte[] info=r.read(n);long packed=0;
                for(int i=10;i<18;i++)packed=(packed<<8)|u(info[i]);
                long rate=packed>>>44,samples=packed&0xFFFFFFFFFL;
                if(rate>0&&samples/rate<=Integer.MAX_VALUE)t.duration=(int)(samples/rate);
            }else if(type==4){comments(r.read(n),0,t,false);}
            else if(type==6&&n<=ART_LIMIT&&t.art==null){picture(r.read(n),t);}
            else r.skip(n);
        }
    }
    private static void ogg(Reader r,Tags t)throws IOException {
        ByteArrayOutputStream packet=new ByteArrayOutputStream();
        long serial=-1,sequence=-1;int packets=0;boolean opus=false;
        try{
        for(int pages=0;pages<1024;pages++){
            byte[] h=r.read(27);
            if(!eq(h,0,"OggS")||h[4]!=0)throw new IOException("Ogg header");
            long s=little(h,14),seq=little(h,18);
            if(serial<0){if((h[5]&2)==0)throw new IOException("No BOS");serial=s;sequence=seq;}
            else if(s!=serial||seq!=++sequence)throw new IOException("Multiple Ogg streams");
            if(((h[5]&1)!=0)!=(packet.size()>0))throw new IOException("Unexpected continuation");
            byte[] laces=r.read(u(h[26]));
            for(byte l:laces){
                int n=u(l);if(packet.size()+n>TAG_LIMIT)throw new IOException("Ogg packet too large");
                packet.write(r.read(n));
                if(n==255)continue;
                byte[] p=packet.toByteArray();packet.reset();
                if(packets++==0){
                    opus=eq(p,0,"OpusHead");
                    if(!opus&&!(p.length>=7&&p[0]==1&&eq(p,1,"vorbis")))throw new IOException("Unsupported Ogg codec");
                }else {
                    if(opus&&eq(p,0,"OpusTags"))comments(p,8,t,false);
                    else if(!opus&&p.length>=7&&p[0]==3&&eq(p,1,"vorbis"))comments(p,7,t,true);
                    else throw new IOException("Missing comment packet");
                    return;
                }
            }
        }
        throw new IOException("Ogg metadata limit");
        }catch(Need more){
            if(packets==1){
                byte[] p=packet.toByteArray();
                try{
                    if(opus&&eq(p,0,"OpusTags"))comments(p,8,t,false);
                    else if(!opus&&p.length>=7&&p[0]==3&&eq(p,1,"vorbis"))comments(p,7,t,true);
                }catch(Exception incomplete){/* complete earlier comments remain usable */}
            }
            throw more;
        }
    }
    private static boolean albumArtistKey(String key){
        String k=key.trim().toUpperCase(Locale.ROOT);
        return k.equals("ALBUMARTIST")||k.equals("ALBUM ARTIST")||k.equals("ALBUM_ARTIST");
    }
    private static void comments(byte[] b,int at,Tags t,boolean vorbis)throws IOException{
        int pos=at;long vendor=little(b,pos);pos+=4;
        if(vendor>b.length-pos)throw new IOException("Vendor");pos+=(int)vendor;
        long count=little(b,pos);pos+=4;if(count>100000)throw new IOException("Comment count");
        for(int i=0;i<count;i++){
            long n=little(b,pos);pos+=4;if(n>b.length-pos)throw new IOException("Comment length");
            int end=pos+(int)n,eq=pos;
            while(eq<end&&eq-pos<128&&b[eq]!='=')eq++;
            if(eq<end&&b[eq]=='='){
                String key=new String(b,pos,eq-pos,StandardCharsets.US_ASCII).toUpperCase(Locale.ROOT);
                int bytes=end-eq-1;
                if(EmbeddedLyrics.lyricKey(key)){
                    t.lyrics.present=true;
                    if(bytes<=LyricText.MAX_CHARS*4)t.lyrics.add(new String(b,eq+1,bytes,StandardCharsets.UTF_8));
                    else t.lyrics.unknown=true;
                }else if(bytes<=8192){
                    String v=TextRepair.clean(new String(b,eq+1,bytes,StandardCharsets.UTF_8).trim());
                    if(v.length()>512)v=v.substring(0,512);
                    if(key.equals("TITLE")&&t.title.isEmpty())t.title=v;
                    if(key.equals("ARTIST")&&t.artist.isEmpty())t.artist=v;
                    if(key.equals("ALBUM")&&t.album.isEmpty())t.album=v;
                    if(albumArtistKey(key)&&t.albumArtist.isEmpty())t.albumArtist=v;
                    if(key.equals("GENRE")&&t.genre.isEmpty())t.genre=v;
                    t.gain.add(key,v);
                }
                if(key.equals("METADATA_BLOCK_PICTURE")&&t.art==null&&bytes<=ART_LIMIT*4/3){
                    try{picture(Base64.getDecoder().decode(new String(b,eq+1,bytes,StandardCharsets.US_ASCII)),t);}catch(Exception ignored){}
                }
            }
            pos=end;
        }
        if(vorbis&&(pos>=b.length||(b[pos]&1)==0))throw new IOException("Missing framing bit");
    }
    private static void picture(byte[] b,Tags t){
        try{
            int pos=4;
            long mime=big(b,pos);pos+=4;if(mime>b.length-pos)return;pos+=(int)mime;
            long description=big(b,pos);pos+=4;if(description>b.length-pos)return;pos+=(int)description;
            pos+=16;long n=big(b,pos);pos+=4;
            if(n>0&&n<=ART_LIMIT&&n<=b.length-pos)t.art=java.util.Arrays.copyOfRange(b,pos,pos+(int)n);
        }catch(Exception ignored){}
    }
}

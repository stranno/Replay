package replay.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/** Read native FLAC and first-stream Vorbis/Opus metadata from a verified contiguous prefix.
 * File length alone is not evidence that bytes have arrived: TDLib can create sparse files.
 * Other containers and malformed/oversized metadata always fall back to complete-file inspection. */
public final class PrefixTags {
    static final long LIMIT = 32L * 1024 * 1024;
    private static final int TAG_LIMIT = 8 * 1024 * 1024, ART_LIMIT = 4 * 1024 * 1024;
    public static final class Result {
        public final String state; // READY, NEED, FALLBACK
        public final long needed;
        public final String title, artist, album, genre;
        public final int duration;
        public final byte[] art;
        public final EmbeddedLyrics.Result lyrics;
        Result(String state,long needed,Tags t) {
            this.state=state;this.needed=needed;title=t.title;artist=t.artist;album=t.album;
            genre=t.genre;duration=t.duration;art=t.art;lyrics=t.lyrics.result();
        }
    }
    private static final class Tags {
        String title="",artist="",album="",genre="";
        int duration;
        byte[] art;
        final EmbeddedLyrics.Found lyrics=new EmbeddedLyrics.Found();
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
            else return new Result("FALLBACK",0,new Tags());
            if(tags.lyrics.unknown&&!tags.lyrics.present)return new Result("FALLBACK",0,new Tags());
            return new Result("READY",0,tags);
        }catch(Need more){
            return new Result("NEED",more.bytes,new Tags());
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
                    String v=new String(b,eq+1,bytes,StandardCharsets.UTF_8).trim();
                    if(v.length()>512)v=v.substring(0,512);
                    if(key.equals("TITLE")&&t.title.isEmpty())t.title=v;
                    if(key.equals("ARTIST")&&t.artist.isEmpty())t.artist=v;
                    if(key.equals("ALBUM")&&t.album.isEmpty())t.album=v;
                    if(key.equals("GENRE")&&t.genre.isEmpty())t.genre=v;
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

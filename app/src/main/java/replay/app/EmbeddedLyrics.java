package replay.app;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Read metadata only from complete local files; never read the whole audio payload.
 * UNKNOWN is deliberately not equivalent to ABSENT: a broken/unsupported tag must not trigger a provider lookup. */
public final class EmbeddedLyrics {
    private static final int MAX_TAG=8*1024*1024, MAX_TEXT=LyricText.MAX_CHARS;
    public static final class Result {
        public final String state,text;
        Result(String state,String text){this.state=state;this.text=text;}
    }
    private static final class Found {
        boolean present,unknown;
        String text="";
        void add(String s){
            if(s==null)return;
            present=true;s=s.replace("\u0000","").replace("\uFEFF","").trim();
            if(s.length()>MAX_TEXT){unknown=true;return;}
            if(!s.isEmpty()&&(text.isEmpty()||LyricText.parse(s).precision>LyricText.parse(text).precision))text=s;
        }
        Result result(){return new Result(present?"PRESENT":unknown?"UNKNOWN":"ABSENT",text);}
    }
    public static Result scan(File file){
        Found found=new Found();
        try(RandomAccessFile r=new RandomAccessFile(file,"r")){
            if(r.length()<4)return new Result("UNKNOWN","");
            byte[] head=read(r,Math.min(12,(int)Math.min(r.length(),12)));r.seek(0);
            long start=0;
            if(ascii(head,0,3).equals("ID3")){start=id3(r,found);if(start<0)return found.result();r.seek(start);head=read(r,(int)Math.min(12,r.length()-start));r.seek(start);}
            if(head.length>=4&&ascii(head,0,4).equals("fLaC"))flac(r,found);
            else if(head.length>=4&&ascii(head,0,4).equals("OggS"))ogg(r,found);
            else if(head.length>=8&&ascii(head,4,4).equals("ftyp"))atoms(r,r.length(),found,0,false);
            else if(head.length>=4&&(head[0]&255)==255&&((head[1]&224)==224)){
                // Raw MPEG frames or AAC/ADTS, plus a possible APEv2 or Lyrics3 trailer.
                if(!mpegHeader(head)&&start==0)found.unknown=true;
                trailers(r,found);
            }else if(start>0){found.unknown=true;}
            else if(head.length>=12&&ascii(head,0,4).equals("RIFF")&&ascii(head,8,4).equals("WAVE"))riff(r,found);
            else found.unknown=true;
        }catch(Exception e){found.unknown=true;}
        return found.result();
    }
    private static boolean mpegHeader(byte[] b){
        return b.length>=4&&(b[0]&255)==255&&(b[1]&224)==224&&((b[1]>>3)&3)!=1&&((b[1]>>1)&3)!=0&&((b[2]>>4)&15)!=15&&((b[2]>>2)&3)!=3;
    }
    private static byte[] read(RandomAccessFile r,int size)throws IOException{
        if(size<0||size>MAX_TAG||size>r.length()-r.getFilePointer())throw new IOException("Invalid tag length");
        byte[] b=new byte[size];r.readFully(b);return b;
    }
    private static String ascii(byte[] b,int at,int len){if(at<0||len<0||at+len>b.length)return "";return new String(b,at,len,StandardCharsets.ISO_8859_1);}
    private static int u(byte b){return b&255;}
    private static long le(byte[] b,int at){return (long)u(b[at])|((long)u(b[at+1])<<8)|((long)u(b[at+2])<<16)|((long)u(b[at+3])<<24);}
    private static long be(byte[] b,int at,int n){long v=0;for(int i=0;i<n;i++)v=(v<<8)|u(b[at+i]);return v;}
    private static int sync(byte[] b,int at){int v=0;for(int i=0;i<4;i++){if((b[at+i]&128)!=0)throw new IllegalArgumentException("Invalid synchsafe tag");v=(v<<7)|u(b[at+i]);}return v;}
    private static boolean lyricKey(String key){
        String k=key.toUpperCase(Locale.ROOT).replace("_","").replace(" ","").replace("-","");
        return k.equals("LYRICS")||k.equals("LYRIC")||k.equals("UNSYNCEDLYRICS")||k.equals("UNSYNCHRONIZEDLYRICS")||k.equals("SYNCEDLYRICS")||k.equals("SYNCHRONIZEDLYRICS")||k.equals("USLT")||k.equals("SYLT");
    }
    private static void comment(byte[] b,int offset,Found found)throws IOException{
        int pos=offset;long vendor=le(b,pos);pos+=4;if(vendor>b.length-pos)throw new IOException("Vendor");pos+=(int)vendor;
        long count=le(b,pos);pos+=4;if(count>100000)throw new IOException("Too many tags");
        for(int i=0;i<count;i++){
            long n=le(b,pos);pos+=4;if(n>b.length-pos)throw new IOException("Comment length");
            int eq=-1;for(int j=pos;j<pos+(int)n&&j<pos+128;j++)if(b[j]=='='){eq=j;break;}
            if(eq>=0&&lyricKey(ascii(b,pos,eq-pos))){
                found.present=true;if(n<=MAX_TEXT*4)found.add(new String(b,eq+1,pos+(int)n-eq-1,StandardCharsets.UTF_8));else found.unknown=true;
            }
            pos+=(int)n;
        }
    }
    private static void flac(RandomAccessFile r,Found f)throws IOException{
        r.skipBytes(4);boolean last=false;int count=0;
        while(!last&&count++<1024){
            int type=r.readUnsignedByte();last=(type&128)!=0;int len=(r.readUnsignedByte()<<16)|(r.readUnsignedByte()<<8)|r.readUnsignedByte();
            if(len>r.length()-r.getFilePointer())throw new IOException("FLAC metadata");
            if((type&127)==4){if(len>MAX_TAG){f.unknown=true;r.seek(r.getFilePointer()+len);}else comment(read(r,len),0,f);}
            else r.seek(r.getFilePointer()+len);
        }
        if(!last)f.unknown=true;
    }
    private static void ogg(RandomAccessFile r,Found f)throws IOException{
        ByteArrayOutputStream packet=new ByteArrayOutputStream();int packets=0;long serial=-1,bytes=0;
        while(r.getFilePointer()<r.length()&&bytes<MAX_TAG&&packets<4){
            byte[] p=read(r,27);if(!ascii(p,0,4).equals("OggS")||p[4]!=0)throw new IOException("Ogg page");
            long s=le(p,14);if(serial<0)serial=s;byte[] sizes=read(r,u(p[26]));bytes+=27+sizes.length;
            for(byte l:sizes){
                int n=u(l);byte[] chunk=read(r,n);bytes+=n;if(s!=serial)continue;
                if(packet.size()+n>MAX_TAG)throw new IOException("Ogg packet too large");packet.write(chunk);
                if(n<255){
                    byte[] data=packet.toByteArray();packet.reset();packets++;
                    if(ascii(data,0,8).equals("OpusTags")){comment(data,8,f);return;}
                    if(data.length>=7&&data[0]==3&&ascii(data,1,6).equals("vorbis")){comment(data,7,f);return;}
                }
            }
        }
        f.unknown=true;
    }
    private static Charset encoding(int e){
        switch(e){case 0:return StandardCharsets.ISO_8859_1;case 1:return StandardCharsets.UTF_16;case 2:return StandardCharsets.UTF_16BE;case 3:return StandardCharsets.UTF_8;default:throw new IllegalArgumentException("Text encoding");}
    }
    private static int terminator(byte[] b,int pos,int e){
        int stride=e==1||e==2?2:1;
        for(int i=pos;i+stride<=b.length;i+=stride)if(b[i]==0&&(stride==1||b[i+1]==0))return i;
        return b.length;
    }
    private static int afterTerm(byte[] b,int pos,int e){return Math.min(b.length,terminator(b,pos,e)+(e==1||e==2?2:1));}
    private static String decode(byte[] b,int start,int end,int e){
        if(start>end||end>b.length)return "";return new String(b,start,end-start,encoding(e));
    }
    private static byte[] unsync(byte[] bytes){
        ByteArrayOutputStream out=new ByteArrayOutputStream(bytes.length);
        for(int i=0;i<bytes.length;i++){out.write(bytes[i]);if(u(bytes[i])==255&&i+1<bytes.length&&bytes[i+1]==0)i++;}
        return out.toByteArray();
    }
    private static long id3(RandomAccessFile r,Found f)throws IOException{
        byte[] header=read(r,10);int ver=u(header[3]),flags=u(header[5]),len=sync(header,6);
        long end=r.getFilePointer()+len;
        if(ver<2||ver>4||len>MAX_TAG||end>r.length()||(ver==2&&(flags&64)!=0)){f.unknown=true;return -1;}
        byte[] data=read(r,len);if((flags&128)!=0&&ver<4)data=unsync(data);
        int p=0;
        if((flags&64)!=0&&ver>=3){
            if(data.length<4)throw new IOException("ID3 ext");
            p=ver==4?sync(data,0):(int)be(data,0,4)+4;if(p<4||p>data.length)throw new IOException("ID3 extended header");
        }
        int hdr=ver==2?6:10;
        while(p+hdr<=data.length&&data[p]!=0){
            String id=ascii(data,p,ver==2?3:4);if(!id.matches("[A-Z0-9]+")){f.unknown=true;break;}
            int n=ver==2?(int)be(data,p+3,3):ver==4?sync(data,p+4):(int)be(data,p+4,4);
            int ff=ver==2?0:u(data[p+9]);p+=hdr;
            if(n<0||n>data.length-p){f.unknown=true;break;}
            boolean lyric=id.equals("USLT")||id.equals("ULT")||id.equals("SYLT")||id.equals("SLT");
            boolean user=id.equals("TXXX")||id.equals("TXX");
            if(lyric||user){
                if(lyric)f.present=true;
                if((ver==3&&(ff&224)!=0)||(ver==4&&(ff&77)!=0)){f.unknown=true;}
                else{
                    byte[] frame=java.util.Arrays.copyOfRange(data,p,p+n);
                    if(ver==4&&((ff&2)!=0||(flags&128)!=0))frame=unsync(frame);
                    if(frame.length>0){
                        int e=u(frame[0]);
                        if(user){
                            int stop=terminator(frame,1,e);String name=decode(frame,1,stop,e).replace("\uFEFF","");
                            if(lyricKey(name))f.add(decode(frame,afterTerm(frame,1,e),frame.length,e));
                        }else if(id.equals("USLT")||id.equals("ULT")){
                            if(frame.length>=4)f.add(decode(frame,afterTerm(frame,4,e),frame.length,e));else f.unknown=true;
                        }else sylt(frame,e,f);
                    }
                }
            }
            p+=n;
        }
        return end;
    }
    private static String ts(long ms,boolean part){
        return String.format(Locale.ROOT,part?"<%02d:%02d.%03d>":"[%02d:%02d.%03d]",ms/60000,ms/1000%60,ms%1000);
    }
    private static void sylt(byte[] b,int e,Found f){
        if(b.length<6||b[4]!=2){f.unknown=true;return;} // MPEG-frame timestamps cannot be interpreted as milliseconds.
        int p=afterTerm(b,6,e),words=0;StringBuilder out=new StringBuilder();boolean newLine=true;long lineStart=0;
        while(p<b.length&&out.length()<MAX_TEXT){
            int stop=terminator(b,p,e),next=afterTerm(b,p,e);if(next+4>b.length){f.unknown=true;break;}
            String text=decode(b,p,stop,e);long time=be(b,next,4);p=next+4;
            if(time>604800000){f.unknown=true;break;}
            if(text.startsWith("\n")||text.startsWith("\r")||words>=12||time-lineStart>8000)newLine=true;
            if(newLine){if(out.length()>0)out.append('\n');out.append(ts(time,false));lineStart=time;words=0;newLine=false;}
            out.append(ts(time,true)).append(text.replace('\r',' ').replace('\n',' '));words++;
        }
        if(out.length()>0)f.add(out.toString());
    }
    private static void trailers(RandomAccessFile r,Found f)throws IOException{
        // APEv2 and Lyrics3 can coexist with ID3. Do not query providers when an unsupported
        // lyrics container is present. APEv2 text items are supported directly.
        long end=r.length();
        if(end>=128){r.seek(end-128);if(ascii(read(r,3),0,3).equals("TAG"))end-=128;}
        if(end>=9){r.seek(end-9);String marker=ascii(read(r,9),0,9);if(marker.equals("LYRICS200")||marker.equals("LYRICSEND")){f.present=true;f.unknown=true;}}
        if(end<32)return;
        r.seek(end-32);byte[] footer=read(r,32);if(!ascii(footer,0,8).equals("APETAGEX"))return;
        long size=le(footer,12),count=le(footer,16);if(size<32||size>MAX_TAG||size>end||count>100000){f.unknown=true;return;}
        r.seek(end-size);byte[] items=read(r,(int)size-32);int p=0;
        for(int i=0;i<count;i++){
            long len=le(items,p);long flags=le(items,p+4);p+=8;int stop=p;while(stop<items.length&&items[stop]!=0)stop++;
            if(stop==items.length||len>items.length-stop-1)throw new IOException("APE item");
            String key=ascii(items,p,stop-p);p=stop+1;
            if(lyricKey(key)){f.present=true;if((flags&6)==0&&len<=MAX_TEXT*4)f.add(new String(items,p,(int)len,StandardCharsets.UTF_8));}
            p+=(int)len;
        }
    }
    private static void riff(RandomAccessFile r,Found f)throws IOException{
        r.seek(12);int n=0;
        while(r.getFilePointer()+8<=r.length()&&n++<10000){
            byte[] h=read(r,8);long len=le(h,4),start=r.getFilePointer(),end=start+len+(len&1);
            if(end>r.length())throw new IOException("RIFF length");
            String type=ascii(h,0,4);if(type.equalsIgnoreCase("id3 "))id3(r,f);
            if(type.equalsIgnoreCase("ilyr")){f.present=true;if(len<=MAX_TEXT*4)f.add(new String(read(r,(int)len),StandardCharsets.UTF_8));}
            // RIFF LIST/INFO can carry nonstandard lyrics, conservatively don't assume absence.
            if(type.equals("LIST"))f.unknown=true;
            r.seek(end);
        }
        if(n>=10000)f.unknown=true;
    }
    private static void atoms(RandomAccessFile r,long limit,Found f,int depth,boolean lyric)throws IOException{
        if(depth>10){f.unknown=true;return;}
        int count=0;
        while(r.getFilePointer()+8<=limit&&count++<20000){
            long start=r.getFilePointer();long size=Integer.toUnsignedLong(r.readInt());String type=ascii(read(r,4),0,4);int hdr=8;
            if(size==1){size=r.readLong();hdr=16;}else if(size==0)size=limit-start;
            if(size<hdr||size>limit-start)throw new IOException("MP4 atom length");long end=start+size;
            if(type.equals("\u00a9lyr")){f.present=true;atoms(r,end,f,depth+1,true);}
            else if(lyric&&type.equals("data")){
                if(end-r.getFilePointer()>=8&&end-r.getFilePointer()<=MAX_TEXT*4L+8){
                    int kind=r.readInt()&0xffffff;r.readInt();byte[] text=read(r,(int)(end-r.getFilePointer()));
                    if(kind==1||kind==0)f.add(new String(text,StandardCharsets.UTF_8));else if(kind==2)f.add(new String(text,StandardCharsets.UTF_16BE));else f.unknown=true;
                }else f.unknown=true;
            }else if(type.equals("moov")||type.equals("udta")||type.equals("ilst"))atoms(r,end,f,depth+1,false);
            else if(type.equals("meta")){if(end-r.getFilePointer()>=4){r.skipBytes(4);atoms(r,end,f,depth+1,false);}else f.unknown=true;}
            else if(type.equals("----")){
                // A free-form metadata item may hold lyrics; inspect its name and text.
                String name="",data="";while(r.getFilePointer()+8<=end){
                    long child=r.getFilePointer();long n=Integer.toUnsignedLong(r.readInt());String kind=ascii(read(r,4),0,4);
                    if(n<8||n>end-child)throw new IOException("Freeform metadata");
                    if(kind.equals("name")&&n>=12&&n<=512){r.skipBytes(4);name=new String(read(r,(int)n-12),StandardCharsets.UTF_8);}
                    if(kind.equals("data")&&n>=16&&n<=MAX_TEXT*4L+16){int enc=r.readInt()&0xffffff;r.readInt();data=new String(read(r,(int)n-16),enc==2?StandardCharsets.UTF_16BE:StandardCharsets.UTF_8);}
                    r.seek(child+n);
                }
                if(lyricKey(name)){f.present=true;f.add(data);}
            }
            r.seek(end);
        }
        if(count>=20000)f.unknown=true;
    }
}

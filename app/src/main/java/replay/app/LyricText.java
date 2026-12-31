package replay.app;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/** Bounded, platform-independent lyric normalization. Times are real media milliseconds. */
public final class LyricText {
    public static final int MAX_CHARS = 512 * 1024;
    private static final int MAX_LINES = 6000, MAX_PARTS = 30000;
    private static final Pattern LINE = Pattern.compile("\\[(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern WORD = Pattern.compile("<(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?>");
    private static final Pattern OFFSET = Pattern.compile("(?im)^\\s*\\[offset:([+-]?\\d{1,8})\\]\\s*$");
    public static final class Part {
        public final long start, end;
        public final String text;
        Part(long start,long end,String text){this.start=start;this.end=end;this.text=text;}
    }
    public static final class Line {
        public final long start,end;
        public final String text;
        public final List<Part> parts;
        Line(long start,long end,String text,List<Part> p){this.start=start;this.end=end;this.text=text;this.parts=Collections.unmodifiableList(p);}
    }
    public final List<Line> lines;
    /** 0 plain text, 1 line-level, 2 timed words/syllables. */
    public final int precision;
    private LyricText(List<Line> lines,int precision){this.lines=Collections.unmodifiableList(lines);this.precision=precision;}
    public static LyricText parse(String raw){
        if(raw==null||raw.length()>MAX_CHARS||raw.trim().isEmpty())return new LyricText(Collections.emptyList(),0);
        String clean=raw.replace("\uFEFF","").trim();
        if(clean.startsWith("<") && (clean.startsWith("<?xml")||clean.startsWith("<tt")||clean.contains("<tt "))){
            // Do not display malformed XML as lyrics.
            try{return ttml(clean);}catch(Exception e){return new LyricText(Collections.emptyList(),0);}
        }
        LyricText synced=lrc(clean);
        if(synced.precision>0)return synced;
        List<Line> plain=new ArrayList<>();
        for(String row:clean.split("\\r?\\n")){
            if(plain.size()>=MAX_LINES)break;
            if(!row.trim().isEmpty()&&!row.matches("\\s*\\[[A-Za-z]+:.*\\]\\s*"))plain.add(new Line(-1,-1,row.trim(),new ArrayList<>()));
        }
        return new LyricText(plain,0);
    }
    private static long stamp(Matcher m){
        long sec=Long.parseLong(m.group(2));if(sec>=60)return -1;
        String s=m.group(3);long frac=s==null?0:Long.parseLong((s+"000").substring(0,3));
        return Long.parseLong(m.group(1))*60000+sec*1000+frac;
    }
    private static long shift(long t,long offset){return Math.max(0,t+offset);}
    private static LyricText lrc(String raw){
        long offset=0;Matcher off=OFFSET.matcher(raw);
        if(off.find())offset=Math.max(-60000,Math.min(60000,Long.parseLong(off.group(1))));
        List<Line> lines=new ArrayList<>();int precision=0,totalParts=0;
        for(String row:raw.split("\\r?\\n")){
            Matcher m=LINE.matcher(row);List<Long> starts=new ArrayList<>();int end=0;
            while(m.find()&&m.start()==end){long t=stamp(m);if(t>=0)starts.add(t);end=m.end();}
            if(starts.isEmpty())continue;
            String content=row.substring(end);
            Matcher w=WORD.matcher(content);List<Long> times=new ArrayList<>();List<String> words=new ArrayList<>();
            StringBuilder plain=new StringBuilder();int last=0;long prev=-1;
            while(w.find()){
                String piece=content.substring(last,w.start());plain.append(piece);
                if(prev>=0&&!piece.isEmpty()){times.add(prev);words.add(piece);}
                prev=stamp(w);last=w.end();
            }
            String tail=content.substring(last);plain.append(tail);
            if(prev>=0&&!tail.isEmpty()){times.add(prev);words.add(tail);}
            String text=plain.toString();if(text.trim().isEmpty())continue;
            for(long t:starts){
                if(lines.size()>=MAX_LINES||totalParts>=MAX_PARTS)break;
                List<Part> parts=new ArrayList<>();
                // If the text preceding the first word mark is real text, preserve the line but do not
                // fabricate timings for that prefix.
                if(!words.isEmpty()&&String.join("",words).equals(text)){
                    long delta=t-starts.get(0);
                    for(int i=0;i<words.size();i++){
                        long a=shift(times.get(i)+delta,offset);
                        long b=i+1<times.size()?shift(times.get(i+1)+delta,offset):-1;
                        if(i>0&&a<parts.get(i-1).start){parts.clear();break;}
                        parts.add(new Part(a,b,words.get(i)));
                    }
                }
                totalParts+=parts.size();precision=Math.max(precision,parts.size()>1?2:1);
                lines.add(new Line(shift(t,offset),-1,text,parts));
            }
        }
        return normalize(lines,precision);
    }
    public static long time(String v){
        if(v==null||v.trim().isEmpty())return -1;
        v=v.trim().toLowerCase(Locale.ROOT);
        try{
            double ms;
            if(v.endsWith("ms"))ms=Double.parseDouble(v.substring(0,v.length()-2));
            else if(v.endsWith("s"))ms=Double.parseDouble(v.substring(0,v.length()-1))*1000;
            else{
                String[] p=v.split(":");if(p.length!=2&&p.length!=3)return -1;
                double s=Double.parseDouble(p[p.length-1]);
                double m=Double.parseDouble(p[p.length-2]);double h=p.length==3?Double.parseDouble(p[0]):0;
                ms=(h*3600+m*60+s)*1000;
            }
            return Double.isFinite(ms)&&ms>=0&&ms<=604800000?Math.round(ms):-1;
        }catch(NumberFormatException e){return -1;}
    }
    private static LyricText ttml(String raw)throws Exception{
        String low=raw.toLowerCase(Locale.ROOT);
        if(low.contains("<!doctype")||low.contains("<!entity"))throw new IllegalArgumentException("XML declaration not allowed");
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);
        // Reject DTDs before parsing as well, since XML feature support differs on Android.
        try{f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);}catch(Exception ignored){}
        try{f.setFeature("http://xml.org/sax/features/external-general-entities",false);}catch(Exception ignored){}
        try{f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);}catch(Exception ignored){}
        f.setExpandEntityReferences(false);
        javax.xml.parsers.DocumentBuilder b=f.newDocumentBuilder();
        b.setEntityResolver((publicId,systemId)->{throw new org.xml.sax.SAXException("External entity blocked");});
        NodeList ps=b.parse(new InputSource(new StringReader(raw))).getElementsByTagNameNS("*","p");
        List<Line> lines=new ArrayList<>();int precision=0,all=0;
        for(int i=0;i<ps.getLength()&&i<MAX_LINES;i++){
            Element p=(Element)ps.item(i);long start=time(p.getAttribute("begin")),end=time(p.getAttribute("end"));
            String text=p.getTextContent();if(text==null||text.trim().isEmpty())continue;
            List<Part> parts=new ArrayList<>();NodeList spans=p.getElementsByTagNameNS("*","span");
            StringBuilder joined=new StringBuilder();
            for(int j=0;j<spans.getLength()&&all<MAX_PARTS;j++){
                Element s=(Element)spans.item(j);
                // Only leaf timed spans; nested spans must not duplicate text.
                if(s.getElementsByTagNameNS("*","span").getLength()>0)continue;
                long a=time(s.getAttribute("begin")),z=time(s.getAttribute("end"));String word=s.getTextContent();
                if(a<0||word==null||word.isEmpty())continue;
                if(z<0){long dur=time(s.getAttribute("dur"));if(dur>=0)z=a+dur;}
                parts.add(new Part(a,z,word));joined.append(word);all++;
            }
            if(start<0&&!parts.isEmpty())start=parts.get(0).start;
            if(start<0){lines.add(new Line(-1,-1,text,new ArrayList<>()));continue;}
            if(end<0){long d=time(p.getAttribute("dur"));if(d>=0)end=start+d;}
            // Providers often put untimed spaces between timed spans. Preserve those spaces
            // without inventing timestamps for real untimed words or translations.
            if(!joined.toString().equals(text)){
                List<Part> spaced=new ArrayList<>();int cursor=0;boolean valid=true;
                for(Part part:parts){
                    int at=text.indexOf(part.text,cursor);
                    if(at<cursor||!text.substring(cursor,at).trim().isEmpty()){valid=false;break;}
                    spaced.add(new Part(part.start,part.end,text.substring(cursor,at)+part.text));
                    cursor=at+part.text.length();
                }
                if(valid&&!spaced.isEmpty()&&text.substring(cursor).trim().isEmpty()){
                    Part last=spaced.remove(spaced.size()-1);
                    spaced.add(new Part(last.start,last.end,last.text+text.substring(cursor)));
                    parts=spaced;
                }else parts.clear();
            }
            long previous=-1;for(Part part:parts){if(part.start<previous){parts.clear();break;}previous=part.start;}
            precision=Math.max(precision,parts.size()>1?2:1);lines.add(new Line(start,end,text,parts));
        }
        if(precision>0)lines.removeIf(x->x.start<0);
        return normalize(lines,precision);
    }
    private static LyricText normalize(List<Line> rows,int precision){
        rows.sort(Comparator.comparingLong(x->x.start));
        List<Line> out=new ArrayList<>();
        for(int i=0;i<rows.size();i++){
            Line r=rows.get(i);long next=i+1<rows.size()?rows.get(i+1).start:-1;
            long end=r.end>=r.start?r.end:next;List<Part> ps=new ArrayList<>();
            for(int j=0;j<r.parts.size();j++){
                Part w=r.parts.get(j);long z=w.end>=w.start?w.end:(j+1<r.parts.size()?r.parts.get(j+1).start:end);
                ps.add(new Part(w.start,z,w.text));
            }
            out.add(new Line(r.start,end,r.text,ps));
        }
        return new LyricText(out,precision);
    }
    /** Static sample for a single DHU browse request. Never schedule updates. */
    public String preview(long position) {
        int index = precision == 0 ? 0 : active(position);
        if (index < 0 || index >= lines.size()) return "";
        String value = lines.get(index).text.trim().replaceAll("\\s+", " ");
        if (value.codePointCount(0, value.length()) <= 48) return value;
        return value.substring(0, value.offsetByCodePoints(0, 47)) + "…";
    }

    public int active(long position){
        if(precision==0||lines.isEmpty())return -1;
        int lo=0,hi=lines.size()-1,found=-1;
        while(lo<=hi){int m=(lo+hi)>>>1;if(lines.get(m).start<=position){found=m;lo=m+1;}else hi=m-1;}
        return found;
    }
}

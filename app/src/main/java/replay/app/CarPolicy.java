package replay.app;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure protocol helpers; contextual IDs are never used as actual player IDs. */
public final class CarPolicy {
    private CarPolicy() {}
    public static final int MAX_QUEUE = 500;
    public static final int MAX_QUERY = 240;
    private static final Pattern KEY = Pattern.compile("[1-9][0-9]{0,18}/-?[0-9]{1,19}/[1-9][0-9]{0,18}");
    private static final Pattern GROUP = Pattern.compile("[a-z][a-z0-9/_-]{0,110}");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    public static boolean validKey(String s) { return s != null && KEY.matcher(s).matches(); }
    public static String playId(String group, String key) {
        if (!GROUP.matcher(group).matches() || !validKey(key)) throw new IllegalArgumentException("Invalid media ID");
        return "car|"+group+"|"+key;
    }
    public static final class Selection {
        public final String group, key;
        Selection(String group,String key){this.group=group;this.key=key;}
    }
    public static Selection selection(String id) {
        if(id==null || id.length()>190 || !id.startsWith("car|")) return null;
        String[] parts=id.split("\\|",-1);
        if(parts.length!=3 || !GROUP.matcher(parts[1]).matches() || !validKey(parts[2])) return null;
        return new Selection(parts[1],parts[2]);
    }
    public static int queueStart(int count,int index) {
        if(index<0||index>=count) throw new IllegalArgumentException("Invalid selection");
        return Math.max(0, Math.min(index-MAX_QUEUE/2, count-MAX_QUEUE));
    }
    public static long resume(long saved,int seconds) {
        return saved>=5000 && saved<=604800000L && (seconds<=0 || saved<seconds*1000L-5000L)?saved:0;
    }
    public static long seek(long position,long duration,int seconds) {
        long base=Math.max(0,position), delta=seconds*1000L;
        long result=delta>0&&base>Long.MAX_VALUE-delta?Long.MAX_VALUE:Math.max(0,base+delta);
        return duration>0?Math.min(result,duration):result;
    }
    public static String normalize(String s) {
        if(s==null)return "";
        String folded=MARKS.matcher(Normalizer.normalize(s,Normalizer.Form.NFD)).replaceAll("").toLowerCase(Locale.ROOT);
        return SEPARATORS.matcher(folded).replaceAll(" ").trim();
    }
    /** All tokens must occur as substrings, potentially across title/artist/album.
     * Exact matches win; ties are broken by the caller's stable library order. */
    public static int score(String query,String title,String artist,String album,String extra) {
        String q=normalize(query);
        if(q.isEmpty())return 0;
        String t=normalize(title),a=normalize(artist),b=normalize(album),x=normalize(extra);
        String hay=t+" "+a+" "+b+" "+x;
        for(String word:q.split(" "))if(!hay.contains(word))return -1;
        if(t.equals(q))return 100;
        if(a.equals(q))return 90;
        if(b.equals(q))return 85;
        if(t.startsWith(q))return 75;
        if(a.startsWith(q)||b.startsWith(q))return 65;
        if(t.contains(q))return 55;
        if(a.contains(q)||b.contains(q))return 45;
        return 20;
    }
}

package replay.app;
import java.util.*;

public final class SmartShuffle {
    private SmartShuffle(){}
    public static final class Entry {
        public final String key,artist;
        public final long lastPlayed;
        public Entry(String key,String artist,long lastPlayed){
            this.key=key;this.artist=artist.trim().toLowerCase(Locale.ROOT);this.lastPlayed=lastPlayed;
        }
    }
    public static List<String> order(List<Entry> items,String first,Random random,long now){
        ArrayList<Entry> pending=new ArrayList<>(items);
        Collections.shuffle(pending,random);
        List<String> result=new ArrayList<>(pending.size());
        String previous="";
        for(int i=0;i<pending.size();i++)if(pending.get(i).key.equals(first)){
            Entry e=pending.remove(i);result.add(e.key);previous=e.artist;break;
        }
        while(!pending.isEmpty()){
            int chosen=0;double best=Double.MAX_VALUE;
            // Each remaining item has a chance; no repeated songs and no fixed album sort.
            int limit=Math.min(pending.size(),24);
            for(int i=0;i<limit;i++){
                Entry e=pending.get(i);
                double same=!previous.isEmpty()&&previous.equals(e.artist)?3:0;
                long age=e.lastPlayed==0?Long.MAX_VALUE:Math.max(0,now-e.lastPlayed);
                double recent=age<86400000L?2*(1-age/86400000.0):0;
                double score=same+recent+random.nextDouble();
                if(score<best){best=score;chosen=i;}
            }
            Entry e=pending.get(chosen);
            pending.set(chosen,pending.get(pending.size()-1));pending.remove(pending.size()-1);
            result.add(e.key);previous=e.artist;
        }
        return result;
    }
}

package replay.app;

/** Reuse only fresh, compatible file updates; uncertain range/path changes need GetFile. */
public final class AudioEventPolicy {
    private AudioEventPolicy() {}
    public static final class Snapshot {
        public final int id;
        public final String unique,path;
        public final long size,offset,prefix,downloaded;
        public final boolean active,complete;
        public Snapshot(int id,String unique,String path,long size,long offset,long prefix,long downloaded,boolean active,boolean complete){
            this.id=id;this.unique=unique;this.path=path;this.size=size;this.offset=offset;this.prefix=prefix;this.downloaded=downloaded;this.active=active;this.complete=complete;
        }
    }
    public static boolean compatible(Snapshot old,Snapshot next) {
        if(old==null||next==null||old.id!=next.id||old.unique==null||old.unique.isEmpty()||!old.unique.equals(next.unique))return false;
        if(next.path==null||next.path.isEmpty()||old.path!=null&&!old.path.isEmpty()&&!old.path.equals(next.path))return false;
        if(old.size<=0||next.size!=old.size||next.offset<0||next.offset!=old.offset||next.offset>next.size)return false;
        if(next.prefix<0||next.prefix<old.prefix||next.prefix>next.size-next.offset||next.downloaded<old.downloaded||next.downloaded<next.prefix||next.downloaded>next.size)return false;
        if(old.complete&&!next.complete||next.complete&&next.downloaded!=next.size)return false;
        return next.active||next.complete;
    }
}

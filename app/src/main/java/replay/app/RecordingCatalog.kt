package replay.app

/** Reversible projection over physical Telegram tracks, not a destructive database merge.
 * Scope is a Telegram topic (or the chat if it has no topics). */
internal class RecordingCatalog(rows:List<Track>, val saver:Boolean){
    private val byKey=rows.associateBy{it.key}
    private val groups=QualityVariants.groups(rows.map{t->
        QualityVariants.Entry(t.key,"${t.account}/${t.chat}/${t.topic}",t.title,t.artist,t.album,t.name,t.formatLabel,t.duration,t.size,t.recordingId,t.recordingDuration,t.catalogBitrate)
    })
    private val selected=HashMap<String,String>()
    private val anchors=HashMap<String,String>()
    private val members=HashMap<String,List<String>>()
    init {
        for(g in groups){
            val keys=g.map{it.key}.sorted()
            val anchor=keys.first()
            val chosen=QualityVariants.choose(g,saver).key
            for(k in keys){selected[k]=chosen;anchors[k]=anchor}
            members[anchor]=keys
        }
    }
    val tracks=rows.mapNotNull{t->byKey[representative(t.key)]}.distinctBy{it.key}
    val variantCounts=tracks.associate{it.key to aliases(it.key).size}
    fun representative(key:String)=selected[key]?:key
    fun canonical(key:String)=anchors[key]?:key
    fun aliases(key:String)=members[canonical(key)]?:listOf(key)
    fun canonicalKeys(keys:List<String>)=keys.map(::canonical).distinct()
    fun project(view:PersonalView):PersonalView{
        if(tracks.size==byKey.size)return view
        val stats=mutableMapOf<String,PlayStat>()
        for((key,s) in view.stats){
            val k=representative(key);val prev=stats[k]?:PlayStat(0,0,0)
            stats[k]=PlayStat(prev.count+s.count,prev.listenedMs+s.listenedMs,maxOf(prev.lastPlayed,s.lastPlayed))
        }
        val podcasts=mutableMapOf<String,Boolean>();val positions=mutableMapOf<String,Long>()
        for(key in (view.podcastOverrides.keys+view.positions.keys).map(::representative).distinct()){
            val keys=aliases(key)
            // Prefer an explicit record for the anchor, then the most recently listened variant.
            val order=listOf(canonical(key))+keys.sortedByDescending{view.stats[it]?.lastPlayed?:0}
            order.firstNotNullOfOrNull{view.podcastOverrides[it]}?.let{podcasts[key]=it}
            val recent=keys.sortedByDescending{view.stats[it]?.lastPlayed?:0}
            recent.firstNotNullOfOrNull{view.positions[it]}?.let{positions[key]=it}
        }
        // Keep unavailable personal references intact, including a removed Telegram source.
        for((k,v) in view.podcastOverrides)if(k !in selected)podcasts[k]=v
        for((k,v) in view.positions)if(k !in selected)positions[k]=v
        return view.copy(favorites=view.favorites.map(::representative).toSet(),
            playlists=view.playlists.map{it.copy(keys=it.keys.map(::representative).distinct())},
            stats=stats,podcastOverrides=podcasts,positions=positions,
            history=view.history.map{event->val chosen=representative(event.track);if(chosen==event.track)event else event.copy(track=chosen)})
    }
    fun summary()="${tracks.size} recordings / ${byKey.size} files | alternate recordings: ${groups.count{it.size>1}}"
    companion object {
        fun saver()=Library.prefs().getInt("qualityMode",0)==1
        fun label()=if(saver())"Data saver" else "High quality"
    }
}

package replay.app

import java.security.MessageDigest
import java.util.Locale

internal class CarLibrary(val account:Long,val catalog:RecordingCatalog,val sources:List<Source>,val titleOnly:Boolean){
    internal data class Group(val id:String,val title:String,val rows:List<Track>,val subtitle:String="",val artwork:Track?=null)
    val tracks=catalog.tracks
    val byKey=tracks.associateBy{it.key}
    private fun norm(s:String)=s.trim().lowercase(Locale.ROOT)
    private fun hash(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString(""){ "%02x".format(it.toInt() and 255) }
    private fun group(kind:String,key:String,title:String,rows:List<Track>,sub:String="",art:Boolean=false)=
        Group("$kind/"+hash(key),title,rows,sub,if(art)rows.firstOrNull() else null)
    private val artistGroups by lazy { tracks.filter{it.artist.isNotBlank()}.groupBy{norm(it.artist)}.map{(k,r)->group("artist",k,r.first().artist,r)}.sortedBy{norm(it.title)} }
    private val albumGroups by lazy {
        tracks.filter{it.album.isNotBlank()}.groupBy{if(titleOnly)it.albumTitleKey else it.albumKey}
            .map{(k,r)->group("album",k,r.first().album,r,r.map{it.albumCredit}.distinct().singleOrNull().orEmpty(),true)}
            .sortedBy{norm(it.title)}
    }
    private val genreGroups by lazy {
        tracks.flatMap{t->t.genre.split(';').map{it.trim()}.filter{it.isNotBlank()}.map{it to t}}
            .groupBy{norm(it.first)}.map{(k,r)->group("genre",k,r.first().first,r.map{it.second}.distinctBy{it.key})}.sortedBy{norm(it.title)}
    }
    private val topicGroups by lazy {
        tracks.groupBy{"${it.chat}/${it.topic}"}.map{(k,r)->group("topic",k,r.first().playlist.ifBlank{"Music"},r.sortedBy{it.message})}.sortedBy{norm(it.title)}
    }
    private val sourceGroups by lazy {
        sources.map{s->group("source","${s.chat}/${s.topic}",s.name,tracks.filter{s.key.includes(it)}.sortedBy{it.message})}
    }
    private var rawView:PersonalView?=null
    private var projected=PersonalView()
    fun view():PersonalView{
        val raw=PersonalStore.ensure(account)
        if(raw!==rawView){rawView=raw;projected=catalog.project(raw)}
        return projected
    }
    private fun recent(v:PersonalView)=v.stats.entries.sortedByDescending{it.value.lastPlayed}.mapNotNull{byKey[it.key]}
    fun groups(id:String,v:PersonalView):List<Group>?=when(id){
        "albums"->albumGroups
        "artists"->artistGroups
        "genres"->genreGroups
        "topics"->topicGroups
        "sources"->sourceGroups
        "saved"->v.playlists.map{group("playlist",it.id,it.name,it.keys.mapNotNull(byKey::get))}
        "recent-albums"-> {
            val rec=recent(v).mapIndexed{i,t->(if(titleOnly)t.albumTitleKey else t.albumKey) to i}.groupBy{it.first}
            albumGroups.filter{g->g.rows.first().let{(if(titleOnly)it.albumTitleKey else it.albumKey) in rec}}
                .sortedBy{g->g.rows.first().let{rec[if(titleOnly)it.albumTitleKey else it.albumKey]?.minOf{p->p.second}?:Int.MAX_VALUE}}.take(50)
        }
        else->null
    }
    fun find(id:String,v:PersonalView):Group?{
        val type=when(id.substringBefore('/')){"album"->"albums";"artist"->"artists";"genre"->"genres";"topic"->"topics";"source"->"sources";"playlist"->"saved";else->return null}
        return groups(type,v)?.firstOrNull{it.id==id}
    }
    fun rows(id:String,v:PersonalView):List<Track>?=when(id){
        "all"->tracks
        "favorites"->tracks.filter{it.key in v.favorites}
        "recent"->recent(v)
        "music","smart"->tracks.filterNot(v::podcast)
        "episodes"->tracks.filter(v::podcast)
        "podcast-recent"->recent(v).filter(v::podcast).filter{CarPolicy.resume(v.positions[it.key]?:0,it.duration)>0}
        "podcast-favorites"->tracks.filter{v.podcast(it)&&it.key in v.favorites}
        else->find(id,v)?.rows
    }
    internal data class Match(val group:Group?,val track:Track?,val score:Int)
    fun search(query:String,v:PersonalView):List<Match>{
        if(CarPolicy.normalize(query).isEmpty())return emptyList()
        val groupMatches=(albumGroups+artistGroups+genreGroups+topicGroups+groups("saved",v).orEmpty()).mapNotNull{g->
            val rank=CarPolicy.score(query,g.title,g.subtitle,"","")
            if(rank<0)null else Match(g,null,rank)
        }.sortedByDescending{it.score}.take(24)
        val songMatches=tracks.mapNotNull{t->
            val rank=CarPolicy.score(query,t.title,t.artist,t.album,t.name+" "+t.albumArtist+" "+t.genre)
            if(rank<0)null else Match(null,t,rank)
        }.sortedByDescending{it.score}.take(76)
        return (groupMatches+songMatches).sortedByDescending{it.score}
    }
}

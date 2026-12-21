package replay.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import org.drinkless.tdlib.TdApi
import java.util.concurrent.Executors

/** Media browsing is deliberately independent of the phone Activity and the download planner. */
internal class CarBrowser(private val context:Context) {
    companion object {
        const val AUTO="com.google.android.projection.gearhead"
        fun trace(message:String){
            Log.i("ReplayAuto",message)
            Diagnostics.event("Media browser: $message")
        }
    }
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var closed=false
    @Volatile private var restorePending=true

    private fun system(info:ApplicationInfo)=
        info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0

    // Preserve existing trusted controllers. Accept the official Auto companion even
    // if this Android build does not mark its browser as trusted. Verify the UID and
    // either preinstalled-system provenance or a system Google Play services signer.
    fun verifiedAuto(controller:MediaSession.ControllerInfo):Boolean {
        if(controller.packageName!=AUTO)return false
        return runCatching {
            val pm=context.packageManager
            val app=pm.getApplicationInfo(AUTO,0)
            if(app.uid!=controller.uid)false
            else if(system(app))true
            else {
                val gms=pm.getApplicationInfo("com.google.android.gms",0)
                system(gms)&&pm.checkSignatures(AUTO,"com.google.android.gms")==PackageManager.SIGNATURE_MATCH
            }
        }.getOrDefault(false)
    }

    fun allowed(controller:MediaSession.ControllerInfo)=
        (controller.packageName==context.packageName&&controller.uid==Process.myUid())||
            controller.isTrusted||verifiedAuto(controller)

    fun restore(){
        // Do not queue native initialization ahead of browsing: even a stalled
        // native startup must not prevent the browser from reporting a timeout.
        val startup=Executors.newSingleThreadExecutor()
        startup.execute {
            try {
                val restored=Telegram.restoreStored(context)
                trace(if(restored)"Telegram session requested" else "No saved Telegram session; open Replay on phone")
            }catch(e:Throwable){trace("Telegram restore failed: ${e.javaClass.simpleName}")}
            finally{restorePending=false}
        }
        startup.shutdown()
    }

    private fun folder(id:String,title:String)=MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).build()).build()
    fun root()=folder("root","Replay")
    private fun roots()=listOf(folder("all","All songs"),folder("playlists","Playlists"))
    private fun topic(p:Library.Playlist)=folder("topic/${p.chat}/${p.topic}",p.name.ifBlank{"Playlist"})
    private fun rangeTitle(start:Int,end:Int)="${start+1}–$end"
    private data class Node(val base:String,val start:Int=0,val end:Int?=null)
    private fun node(id:String):Node? {
        if(!id.startsWith("range/"))return Node(id)
        val parts=id.split('/',limit=4)
        val start=parts.getOrNull(1)?.toIntOrNull()?:return null
        val end=parts.getOrNull(2)?.toIntOrNull()?:return null
        val base=parts.getOrNull(3)?:return null
        return if(start>=0&&end>start&&!base.startsWith("range/"))Node(base,start,end) else null
    }
    private fun playlist(base:String):Pair<Long,Long>? {
        val parts=base.split('/')
        if(parts.size!=3||parts[0]!="topic")return null
        val chat=parts[1].toLongOrNull()?:return null
        val topic=parts[2].toLongOrNull()?:return null
        return chat to topic
    }

    // Wait only on the browser worker, not on Media3's application thread or TDLib.
    // Do not wait for server synchronization: the existing local index is enough.
    private fun account():Long {
        val until=SystemClock.elapsedRealtime()+4000
        while(!closed){
            val account=Telegram.accountId
            if(account!=0L&&Telegram.isReady())return account
            val auth=Telegram.auth
            if((!Telegram.hasClient()&&!restorePending)||Telegram.authError!=null||
                (auth!=null&&auth !is TdApi.AuthorizationStateWaitTdlibParameters&&auth !is TdApi.AuthorizationStateReady))return 0
            if(SystemClock.elapsedRealtime()>=until)return 0
            Thread.sleep(50)
        }
        return 0
    }

    private fun accountError():Int {
        val auth=Telegram.auth
        return if((!Telegram.hasClient()&&!restorePending)||
            (auth!=null&&auth !is TdApi.AuthorizationStateWaitTdlibParameters&&auth !is TdApi.AuthorizationStateReady))
            SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED
        else SessionError.ERROR_INVALID_STATE
    }

    private fun <T:Any> query(action:()->LibraryResult<T>):ListenableFuture<LibraryResult<T>> {
        val result=SettableFuture.create<LibraryResult<T>>()
        try {
            worker.execute {
                if(result.isCancelled)return@execute
                try {result.set(if(closed)LibraryResult.ofError(SessionError.ERROR_IO) else action())}
                catch(e:Exception){trace("Browse error: ${e.javaClass.simpleName}");result.set(LibraryResult.ofError(SessionError.ERROR_IO))}
            }
        }catch(e:java.util.concurrent.RejectedExecutionException){result.set(LibraryResult.ofError(SessionError.ERROR_IO))}
        return result
    }

    private fun children(account:Long,id:String):List<MediaItem>? {
        val n=node(id)?:return null
        val groups=if(n.base=="playlists")Library.playlists(account) else null
        val pl=playlist(n.base)
        if(groups==null&&n.base!="all"&&(pl==null||!Library.isSelected(account,pl.first,pl.second)))return null
        val rows=if(groups==null)RecordingCatalog(Library.tracks(account,playlist=pl),RecordingCatalog.saver()).tracks else emptyList()
        val count=groups?.size?:rows.size
        val end=minOf(n.end?:count,count)
        if(n.start>=end)return emptyList()
        val ranges=BrowseRanges.children(n.start,end)
        if(ranges.isNotEmpty())return ranges.map{folder("range/${it.start}/${it.end}/${n.base}",rangeTitle(it.start,it.end))}
        return if(groups!=null)groups.subList(n.start,end).map{topic(it)}
        else rows.subList(n.start,end).map{it.item(false)}
    }

    fun getChildren(parent:String,params:LibraryParams?):ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        if(parent=="root"){
            trace("Root children: 2")
            return Futures.immediateFuture(LibraryResult.ofItemList(roots(),params))
        }
        return query {
            val a=account()
            if(a==0L){trace("Children unavailable: Telegram account not ready");LibraryResult.ofError(accountError())}
            else {
                val items=children(a,parent)
                if(items==null||a!=Telegram.accountId)LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                else {trace("Children returned: ${items.size}");LibraryResult.ofItemList(items,params)}
            }
        }
    }

    fun getItem(id:String):ListenableFuture<LibraryResult<MediaItem>> {
        if(id=="root")return Futures.immediateFuture(LibraryResult.ofItem(root(),null))
        roots().find{it.mediaId==id}?.let{return Futures.immediateFuture(LibraryResult.ofItem(it,null))}
        return query {
            val a=account()
            if(a==0L)LibraryResult.ofError(accountError())
            else {
                val n=node(id)
                val pl=n?.let{playlist(it.base)}
                val item=when {
                    n?.end!=null&&(n.base=="all"||n.base=="playlists"||(pl!=null&&Library.isSelected(a,pl.first,pl.second))) ->
                        folder(id,rangeTitle(n.start,n.end))
                    pl!=null -> Library.playlists(a).find{it.chat==pl.first&&it.topic==pl.second}?.let{topic(it)}
                    else -> Library.track(id)?.item(false)
                }
                if(item==null||a!=Telegram.accountId)LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                else LibraryResult.ofItem(item,null)
            }
        }
    }
    fun close(){closed=true;worker.shutdown()}
}

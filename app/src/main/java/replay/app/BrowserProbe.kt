package replay.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.media.browse.MediaBrowser
import android.os.Handler
import android.os.Looper

/** Deliberately use the platform MediaBrowser rather than the phone's Media3 controller.
 * This reproduces the legacy browse handshake without the car, not Auto's app identity. */
internal object BrowserProbe {
    fun run(activity:Activity){
        val handler=Handler(Looper.getMainLooper())
        val progress=AlertDialog.Builder(activity).setTitle("Media browser test")
            .setMessage("Connecting to the platform browser…").setCancelable(false).create()
        progress.show()
        var browser:MediaBrowser?=null
        var finished=false
        var stage="connection"
        var rootCount=0
        var timeout:Runnable?=null
        fun finish(ok:Boolean,detail:String){
            if(finished)return
            finished=true
            timeout?.let{handler.removeCallbacks(it)}
            runCatching{browser?.disconnect()}
            CarBrowser.trace("Platform browser test: ${if(ok)"PASS" else "FAIL"} — $detail")
            if(!activity.isDestroyed&&!activity.isFinishing){
                progress.dismiss()
                AlertDialog.Builder(activity).setTitle(if(ok)"Browser test passed" else "Browser test failed")
                    .setMessage(detail+"\n\nThis tests Replay's local platform browser, not the Android Auto connection or its permissions.")
                    .setPositiveButton("OK",null).show()
            }
        }
        timeout=Runnable{finish(false,"Timed out during $stage")}
        handler.postDelayed(timeout!!,8000)
        try{
            val callback=object:MediaBrowser.ConnectionCallback(){
                override fun onConnected(){
                    if(finished)return
                    CarBrowser.trace("Platform browser test: connected")
                    stage="root children"
                    val client=browser?:return finish(false,"Missing browser")
                    client.subscribe(client.root,object:MediaBrowser.SubscriptionCallback(){
                        override fun onChildrenLoaded(parentId:String,children:List<MediaBrowser.MediaItem>){
                            if(finished)return
                            rootCount=children.size
                            if(children.none{it.mediaId=="library"&&it.isBrowsable})return finish(false,"Library tab missing ($rootCount root entries)")
                            stage="library"
                            client.subscribe("library",object:MediaBrowser.SubscriptionCallback(){
                                override fun onChildrenLoaded(parentId:String,children:List<MediaBrowser.MediaItem>){
                                    if(children.none{it.mediaId=="all"&&it.isBrowsable})return finish(false,"All songs folder missing")
                                    stage="all songs"
                                    client.subscribe("all",object:MediaBrowser.SubscriptionCallback(){
                                        override fun onChildrenLoaded(parentId:String,children:List<MediaBrowser.MediaItem>){
                                            finish(true,"Root: $rootCount tabs. All songs: ${children.size} entries (tracks or folders).")
                                        }
                                        override fun onError(parentId:String){finish(false,"All songs request failed")}
                                    })
                                }
                                override fun onError(parentId:String){finish(false,"Library request failed")}
                            })
                        }
                        override fun onError(parentId:String){finish(false,"Root children request failed")}
                    })
                }
                override fun onConnectionFailed(){finish(false,"Platform connection rejected")}
                override fun onConnectionSuspended(){finish(false,"Platform connection suspended during $stage")}
            }
            browser=MediaBrowser(activity,ComponentName(activity,PlaybackService::class.java),callback,null)
            browser!!.connect()
        }catch(e:Exception){finish(false,"$stage: ${e.javaClass.simpleName}")}
    }
}

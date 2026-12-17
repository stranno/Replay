package replay.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.drinkless.tdlib.TdApi
import java.util.concurrent.Executors

@UnstableApi
class MainActivity:Activity(){
    private val updater by lazy{Updater(this)}
    private val worker=Executors.newSingleThreadExecutor();private val handler=Handler(Looper.getMainLooper())
    private lateinit var root:LinearLayout;private lateinit var body:LinearLayout;private lateinit var status:TextView
    private lateinit var now:TextView;private lateinit var controls:LinearLayout
    private var controller:MediaController?=null;private var future:com.google.common.util.concurrent.ListenableFuture<MediaController>?=null
    private var readyAccount=0L;private var chatLimit=100;private var filter="";private var playlist:Pair<Long,Long>?=null;private var sortMode=0
    private var screen="auth";private var rows=emptyList<Track>();private var searchJob=0L;private var qrRequested=false
    private val prefs by lazy{getSharedPreferences("session",Context.MODE_PRIVATE)}
    private var foreground=false;private var connected=false;private var pendingSync=false;private var pendingVerify=false;private var retryMs=5000L
    private val retrySync=Runnable{if(foreground&&pendingSync)sync()}
    private var refreshScheduled=false
    private val refreshRows=Runnable{refreshScheduled=false;if(!isDestroyed&&foreground&&screen=="library")loadRows()}
    private val indexListener:()->Unit={runOnUiThread{if(!isDestroyed){if(!refreshScheduled){refreshScheduled=true;handler.postDelayed(refreshRows,350)}}}}
    private val gapListener:(Long)->Unit={chat->if(!isDestroyed)runCatching{worker.execute{if(Library.isSelected(Telegram.accountId,chat))runOnUiThread{if(!isDestroyed){pendingSync=true;handler.removeCallbacks(retrySync);handler.postDelayed(retrySync,1000)}}}};Unit}
    private val listener:()->Unit={runOnUiThread{if(!isDestroyed){val oldAccount=readyAccount;auth();val ready=Telegram.isConnected();if(ready&&!connected&&oldAccount==readyAccount&&readyAccount!=0L){pendingSync=true;if(foreground)sync()};connected=ready}}}
    private fun dp(v:Int)=(v*resources.displayMetrics.density+0.5f).toInt()
    private fun text(s:String,size:Float=16f)=TextView(this).apply{text=s;textSize=size;setTextColor(Color.WHITE);setPadding(dp(8),dp(6),dp(8),dp(6))}
    private fun button(s:String,action:()->Unit)=Button(this).apply{text=s;isAllCaps=false;setOnClickListener{action()}}
    private fun line()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    override fun onCreate(state:Bundle?){super.onCreate(state);root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(10),dp(8),dp(10),dp(8))};setContentView(root)
        val header=line();root.addView(header);header.addView(text("Replay",28f).apply{setTextColor(Color.rgb(64,219,129));setTypeface(null,1)},LinearLayout.LayoutParams(0,-2,1f));header.addView(button("DBG"){Diagnostics.menu(this){controller}});header.addView(button("Updates"){updater.menu()})
        status=text("",12f);root.addView(status);body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};root.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        now=text("Nothing playing",14f);root.addView(now);controls=line();root.addView(controls)
        for((label,action) in listOf<Pair<String,()->Unit>>("Previous" to {controller?.seekToPreviousMediaItem();Unit},"Play / pause" to {controller?.let{if(it.isPlaying)it.pause() else it.play()};Unit},"Next" to {controller?.seekToNextMediaItem();Unit}))controls.addView(button(label,action),LinearLayout.LayoutParams(0,-2,1f))
        now.setOnClickListener{playerDialog()};Telegram.observe(listener);Telegram.observeGap(gapListener);Indexer.observe(indexListener)
        val f=MediaController.Builder(this,SessionToken(this,ComponentName(this,PlaybackService::class.java))).buildAsync();future=f
        f.addListener({if(!isDestroyed)runCatching{controller=f.get();controller?.addListener(object:Player.Listener{override fun onEvents(player:Player,events:Player.Events){refreshNow()}});refreshNow()}},mainExecutor)
        if(Telegram.hasClient())auth() else {val id=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_ID else prefs.getInt("apiId",0);val hash=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_HASH else prefs.getString("apiHash","").orEmpty();if(id>0&&hash.isNotBlank())start(id,hash) else credentials()}
        updater.autoCheck()
    }
    private fun refreshNow(){val p=controller?:return;val m=p.mediaMetadata;now.text=if(p.currentMediaItem==null)"Nothing playing" else "${if(p.isPlaying)"Playing" else if(p.playbackState==Player.STATE_BUFFERING)"Buffering" else "Paused"} · ${m.title?.toString().orEmpty()}\n${m.artist?.toString().orEmpty()}";p.playerError?.let{status.text="Playback: ${it.message}"}}
    private fun playerDialog(){val p=controller?:return;val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),0,dp(12),0)};box.addView(text("${p.mediaMetadata.title?.toString().orEmpty()}\n${p.mediaMetadata.artist?.toString().orEmpty()}",20f));val seek=SeekBar(this);seek.max=(p.duration.takeIf{it>0}?:0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt();seek.progress=p.currentPosition.coerceAtMost(Int.MAX_VALUE.toLong()).toInt();seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(s:SeekBar,v:Int,user:Boolean){};override fun onStartTrackingTouch(s:SeekBar){};override fun onStopTrackingTouch(s:SeekBar){p.seekTo(s.progress.toLong())}});box.addView(seek)
        box.addView(button("Shuffle: ${if(p.shuffleModeEnabled)"on" else "off"}"){p.shuffleModeEnabled=!p.shuffleModeEnabled});box.addView(button("Cycle repeat mode"){p.repeatMode=(p.repeatMode+1)%3});AlertDialog.Builder(this).setView(box).setPositiveButton("Close",null).show()}
    private fun start(id:Int,hash:String){try{prefs.edit().putInt("apiId",id).putString("apiHash",hash).apply();Telegram.start(this,id,hash);auth()}catch(e:Throwable){status.text=e.message;credentials()}}
    private fun credentials(){screen="auth";body.removeAllViews();body.addView(text("Telegram API credentials (my.telegram.org). Stored privately on this device."));val id=EditText(this).apply{hint="API ID";inputType=2};val hash=EditText(this).apply{hint="API hash"};body.addView(id);body.addView(hash);body.addView(button("Connect"){val n=id.text.toString().toIntOrNull();if(n!=null)start(n,hash.text.toString().trim())})}
    private fun prompt(label:String,secret:Boolean=false,action:(String)->Unit){val e=EditText(this).apply{if(secret)inputType=129};AlertDialog.Builder(this).setTitle(label).setView(e).setPositiveButton("Continue"){_,_->action(e.text.toString().trim())}.setNegativeButton("Cancel",null).show()}
    private fun auth(){val s=Telegram.auth
        if(s is TdApi.AuthorizationStateReady){if(Telegram.accountId==0L){status.text="Connecting account…";return};if(readyAccount!=Telegram.accountId){readyAccount=Telegram.accountId;playlist=null;library();sync()};return}
        readyAccount=0;screen="auth";body.removeAllViews();status.text=Telegram.authError?:"Connect to Telegram"
        when(s){
            is TdApi.AuthorizationStateWaitPhoneNumber->{body.addView(button("Log in with phone"){prompt("Phone (+country code)"){Telegram.authorize(TdApi.SetAuthenticationPhoneNumber(it,null))}});body.addView(button("Log in with QR"){if(!qrRequested||Telegram.authError!=null){qrRequested=true;Telegram.authorize(TdApi.RequestQrCodeAuthentication(longArrayOf()))}})}
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation->{val size=dp(250);val qr=QRCodeWriter().encode(s.link,BarcodeFormat.QR_CODE,size,size);val pixels=IntArray(size*size){i->if(qr[i%size,i/size])Color.BLACK else Color.WHITE};body.addView(ImageView(this).apply{setImageBitmap(Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888))},LinearLayout.LayoutParams(size,size));body.addView(text("Telegram > Settings > Devices > Link Desktop Device"))}
            is TdApi.AuthorizationStateWaitCode->body.addView(button("Enter code"){prompt("Telegram login code"){Telegram.authorize(TdApi.CheckAuthenticationCode(it))}})
            is TdApi.AuthorizationStateWaitPassword->body.addView(button("Enter password"){prompt("Two-step verification",true){Telegram.authorize(TdApi.CheckAuthenticationPassword(it))}})
            is TdApi.AuthorizationStateWaitEmailAddress->body.addView(button("Email address"){prompt("Email address"){Telegram.authorize(TdApi.SetAuthenticationEmailAddress(it))}})
            is TdApi.AuthorizationStateWaitEmailCode->body.addView(button("Email code"){prompt("Email verification code"){Telegram.authorize(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(it)))}})
            else->body.addView(text(s?.javaClass?.simpleName?:"Starting TDLib…"))
        }
    }
    private fun sync(verify:Boolean=false){
        pendingSync=true;pendingVerify=pendingVerify||verify
        if(readyAccount==0L||!foreground||!Telegram.isConnected()){if(readyAccount!=0L)status.text="Waiting for Telegram…";return}
        if(Indexer.busy){handler.removeCallbacks(retrySync);handler.postDelayed(retrySync,1000);return}
        val requestedVerify=pendingVerify
        val started=Indexer.sync(requestedVerify,{msg->runOnUiThread{if(!isDestroyed)status.text=msg}},{ok->runOnUiThread{
            if(!isDestroyed){if(screen=="library")loadRows();if(!ok)pendingSync=true
                if(ok)retryMs=5000L
                if(foreground&&pendingSync){handler.removeCallbacks(retrySync);handler.postDelayed(retrySync,if(ok)500L else retryMs);if(!ok)retryMs=(retryMs*2).coerceAtMost(60000L)}
            }
        }})
        if(started){pendingSync=false;pendingVerify=false;handler.removeCallbacks(retrySync)}
    }
    private lateinit var list:ListView
    private fun library(){screen="library";body.removeAllViews();val menu=line();body.addView(menu);for((label,action) in listOf<Pair<String,()->Unit>>("Sources" to {sources()},"Playlists" to {playlists()},"Sync" to {AlertDialog.Builder(this).setTitle("Library synchronization").setItems(arrayOf("Sync now","Verify full history (keep cached files)")){_,i->sync(i==1)}.show()},"Settings" to {settings()}))menu.addView(button(label,action),LinearLayout.LayoutParams(0,-2,1f))
        val search=EditText(this).apply{hint="Search songs, artists, albums";setSingleLine(true);setText(filter)};body.addView(search);search.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){filter=s.toString();loadRows()};override fun afterTextChanged(s:Editable?){}})
        body.addView(button("Sort / all songs"){AlertDialog.Builder(this).setItems(arrayOf("All songs · title","Artist","Album","Original order")){_,i->playlist=null;sortMode=i;loadRows()}.show()})
        list=ListView(this);body.addView(list,LinearLayout.LayoutParams(-1,0,1f));list.setOnItemClickListener{_,_,i,_->play(i)};loadRows()
    }
    private fun loadRows(){if(screen!="library"||readyAccount==0L)return;val generation=++searchJob;val a=readyAccount;val q=filter;val pl=playlist;val sort=sortMode
        worker.execute{val queryAt=if(Diagnostics.enabled)Diagnostics.now() else 0L;val result=Library.tracks(a,q,pl).let{r->if(pl!=null)r else when(sort){1->r.sortedBy{it.artist.lowercase()+"\u0000"+it.title.lowercase()};2->r.sortedBy{it.album.lowercase()+"\u0000"+it.title.lowercase()};3->r.sortedWith(compareBy<Track>{it.chat}.thenBy{it.message});else->r}};if(queryAt!=0L)Diagnostics.search(Diagnostics.now()-queryAt,result.size);runOnUiThread{if(!isDestroyed&&generation==searchJob&&screen=="library"){val first=rows.getOrNull(list.firstVisiblePosition)?.key;val top=list.getChildAt(0)?.top?:0;rows=result;list.adapter=object:BaseAdapter(){override fun getCount()=rows.size;override fun getItem(i:Int)=rows[i];override fun getItemId(i:Int)=i.toLong();override fun getView(i:Int,old:View?,parent:ViewGroup?):View{val t=rows[i];val row=(old as? LinearLayout)?:LinearLayout(this@MainActivity).apply{orientation=LinearLayout.VERTICAL;addView(text("",17f));addView(text("",13f).apply{setTextColor(0xffaaaaaa.toInt())})};(row.getChildAt(0) as TextView).text="${t.title}  [${t.formatLabel}]";(row.getChildAt(1) as TextView).text="${t.artist.ifBlank{"Unknown artist"}} · ${if(t.duration>0)"%d:%02d".format(t.duration/60,t.duration%60)else "—"} · ${t.playlist}";return row}};if(first!=null){val at=rows.indexOfFirst{it.key==first};if(at>=0)list.setSelectionFromTop(at,top)};if(!Indexer.busy)status.text=if(Indexer.lastStatus.startsWith("Index paused"))Indexer.lastStatus else "${rows.size} tracks"}}}
    }
    private fun play(index:Int){val p=controller?:return;if(index !in rows.indices)return
        // Bound each Binder transaction; append chunks so large libraries do not exceed transaction limits.
        val snapshot=rows;val start=(index-50).coerceAtLeast(0);val end=(index+50).coerceAtMost(snapshot.size)
        p.setMediaItems(snapshot.subList(start,end).map{it.item()},index-start,0L);p.prepare();p.play()
        for(chunk in snapshot.take(start).chunked(100).asReversed())p.addMediaItems(0,chunk.map{it.item()})
        for(chunk in snapshot.drop(end).chunked(100))p.addMediaItems(chunk.map{it.item()})
    }
    private fun sources(){status.text="Loading chats…";val a=readyAccount;worker.execute{try{val chats=Telegram.chats(chatLimit);val selected=Library.sources(a).associate{it.chat to it.name}.toMutableMap();val all=(chats.associate{it.id to it.title}+selected).toList().sortedBy{it.second.lowercase()};runOnUiThread{if(isDestroyed)return@runOnUiThread;AlertDialog.Builder(this).setTitle("Select music sources").setMultiChoiceItems(all.map{it.second}.toTypedArray(),BooleanArray(all.size){all[it].first in selected}){_,i,on->val(id,name)=all[i];if(on)selected[id]=name else selected.remove(id)}.setPositiveButton("Save"){_,_->if(a==readyAccount){Library.select(a,selected);playlist=null;library();sync()}}.setNeutralButton("Load more"){_,_->chatLimit+=100;sources()}.setNegativeButton("Cancel",null).show()}}catch(e:Exception){runOnUiThread{status.text=e.message}}}}
    private fun playlists(){val a=readyAccount;worker.execute{val groups=Library.playlists(a);runOnUiThread{if(isDestroyed)return@runOnUiThread;val labels=listOf("All songs")+groups.map{"${it.name} (${it.count})"};AlertDialog.Builder(this).setTitle("Playlists").setItems(labels.toTypedArray()){_,i->playlist=groups.getOrNull(i-1)?.let{it.chat to it.topic};loadRows()}.show()}}}
    private fun settings(){val p=Library.prefs();val view=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))};val complete=CheckBox(this).apply{text="Wait for full download before playing";isChecked=p.getBoolean("complete",false)};view.addView(complete);val mins=EditText(this).apply{inputType=2;setText((p.getInt("prefetch",900)/60).toString())};val cache=EditText(this).apply{inputType=2;setText(p.getInt("cacheMiB",512).toString())};view.addView(text("Prefetch minutes (0–60)"));view.addView(mins);view.addView(text("Audio cache target (MiB, 64–8192)"));view.addView(cache);AlertDialog.Builder(this).setTitle("Playback & storage").setView(view).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->p.edit().putBoolean("complete",complete.isChecked).putInt("prefetch",(mins.text.toString().toIntOrNull()?:15).coerceIn(0,60)*60).putInt("cacheMiB",(cache.text.toString().toIntOrNull()?:512).coerceIn(64,8192)).apply()}.show()}
    override fun onResume(){super.onResume();foreground=true;Telegram.activityResumed();if(readyAccount!=0L){loadRows();sync()}}
    override fun onPause(){foreground=false;handler.removeCallbacks(retrySync);Telegram.activityPaused();super.onPause()}
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){super.onActivityResult(requestCode,resultCode,data);if(requestCode==718)updater.permissionResult()}
    override fun onDestroy(){updater.close();Telegram.remove(listener);Telegram.removeGap(gapListener);Indexer.remove(indexListener);future?.let{MediaController.releaseFuture(it)};worker.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy()}
}

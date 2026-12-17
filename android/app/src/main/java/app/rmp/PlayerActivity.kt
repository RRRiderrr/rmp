package app.rmp

import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TrackSelectionDialogBuilder
import kotlinx.coroutines.*
import org.json.JSONObject

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity:ComponentActivity() {
    private lateinit var item:Media
    private lateinit var view:PlayerView
    private lateinit var tools:LinearLayout
    private lateinit var label:TextView
    private var player:ExoPlayer?=null
    private var queue=listOf<Media>()
    private var external:Uri?=null
    private var saved=0L
    private var autoplay=true
    private var digits=""
    private val handler=Handler(Looper.getMainLooper())
    private val tune=Runnable {
        val index=(digits.toIntOrNull()?:0)-1
        digits=""
        label.text=item.title
        if(index in queue.indices) select(queue[index])
    }
    private val subtitles=registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if(it!=null) { external=it; release(); start() }
    }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        item=Media.read(JSONObject(intent.getStringExtra("item")!!))
        queue=rmp.queue
        saved=rmp.position(item)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window,window.decorView).apply {
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val frame=FrameLayout(this)
        view=PlayerView(this).apply {
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            setShowSubtitleButton(true)
            setShowNextButton(false)
            setShowPreviousButton(false)
            setShowFastForwardButton(true)
            setShowRewindButton(true)
            setKeepContentOnPlayerReset(false)
            isFocusable=true
        }
        frame.addView(view)
        tools=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL; setBackgroundColor(0xa0000000.toInt()) }
        fun button(name:String,action:()->Unit) {
            tools.addView(Button(this).apply {
                text=name; textSize=13f; isAllCaps=false; minWidth=0; minimumWidth=0
                setOnClickListener { action() }
            })
        }
        button("‹ Назад"){ finish() }
        label=TextView(this).apply { text=item.title; setTextColor(Color.WHITE); textSize=16f; setPadding(12,0,24,0) }
        tools.addView(label)
        if(queue.size>1) { button("←"){ step(-1) }; button("→"){ step(1) } }
        button("Качество"){ tracks(C.TRACK_TYPE_VIDEO,"Качество") }
        button("Звук"){ tracks(C.TRACK_TYPE_AUDIO,"Аудиодорожка") }
        button("Субтитры"){ tracks(C.TRACK_TYPE_TEXT,"Субтитры") }
        if(item.kind!="torrent") button("Файл SRT"){ subtitles.launch(arrayOf("*/*")) }
        button("Скорость"){
            val speeds=floatArrayOf(.5f,.75f,1f,1.25f,1.5f,2f)
            AlertDialog.Builder(this).setItems(speeds.map { "$it ×" }.toTypedArray()){_,i->
                player?.setPlaybackSpeed(speeds[i])
            }.show()
        }
        button("Масштаб") {
            view.resizeMode=if(view.resizeMode==AspectRatioFrameLayout.RESIZE_MODE_FIT)
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        if(Build.VERSION.SDK_INT>=26 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
            button("В окне") { runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().build()) } }
        val bar=HorizontalScrollView(this).apply { addView(tools) }
        frame.addView(bar,FrameLayout.LayoutParams(-1,-2,Gravity.TOP))
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visible->bar.visibility=visible })
        setContentView(frame)
        view.requestFocus()
        lifecycleScope.launch { while(isActive) { delay(5000); persist() } }
    }

    private fun tracks(type:Int,title:String) {
        val p=player?:return
        if(p.currentTracks.groups.none { it.type==type }) {
            Toast.makeText(this,"Нет доступных дорожек",Toast.LENGTH_SHORT).show()
            return
        }
        TrackSelectionDialogBuilder(this,title,p,type).setShowDisableOption(type==C.TRACK_TYPE_TEXT).build().show()
    }
    private fun start() {
        if(player!=null || isFinishing) return
        val started=SystemClock.elapsedRealtime()
        val torrent=if(item.kind=="torrent") rmp.torrents.active?.takeIf { it.media.url==item.url } else null
        if(item.kind=="torrent" && torrent==null) {
            val complete=rmp.list("offline").find { it.title==item.title }
            if(complete==null) { error("Запустите загрузку повторно"); return }
            item=complete
        }
        val client=if(item.kind=="dav") runCatching { WebDav.client(rmp) }.getOrElse {
            error("Подключите сервер WebDAV заново"); return
        } else rmp.net.media
        val uri=if(torrent!=null && torrent.closed) Uri.fromFile(torrent.file) else Uri.parse(item.url)
        val local=uri.takeIf { item.kind in setOf("file","offline","torrent") && it.scheme in setOf("content","file") }
        val allowedLocal=setOfNotNull(local,external).map { it.toString() }.toSet()
        val mediaFactory=DataSource.Factory {
            if(torrent!=null && uri.scheme=="torrent") TorrentDataSource(torrent)
            else ScopedDataSource(DefaultDataSource(this,OkHttpDataSource.Factory(client).createDataSource()),allowedLocal)
        }
        val maxHeight=rmp.value("height").toIntOrNull()?:rmp.profile.height
        val load=DefaultLoadControl.Builder().setBufferDurationsMs(9000,
            if(rmp.profile.ordinal<2) 18000 else 40000,1500,3000).build()
        val p=ExoPlayer.Builder(this).setLoadControl(load).setMediaSourceFactory(DefaultMediaSourceFactory(mediaFactory))
            .setRenderersFactory(DefaultRenderersFactory(this).setEnableDecoderFallback(true)).build()
        player=p
        view.player=p
        view.subtitleView?.setFractionalTextSize((rmp.value("subsize","5").toIntOrNull()?:5)/100f)
        p.setAudioAttributes(AudioAttributes.DEFAULT,true)
        p.setHandleAudioBecomingNoisy(true)
        p.trackSelectionParameters=p.trackSelectionParameters.buildUpon().setMaxVideoSize(Int.MAX_VALUE,maxHeight)
            .setPreferredAudioLanguage(rmp.value("lang","ru")).setPreferredTextLanguage("ru").build()
        val media=MediaItem.Builder().setUri(uri).setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
        val sub=external?:item.subtitle.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if(sub!=null) media.setSubtitleConfigurations(listOf(MediaItem.SubtitleConfiguration.Builder(sub)
            .setMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage("ru")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()))
        p.addListener(object:Player.Listener {
            var ready=false
            override fun onPlaybackStateChanged(playbackState:Int) {
                if(playbackState==Player.STATE_READY && !ready) {
                    ready=true
                    rmp.set("startup",(SystemClock.elapsedRealtime()-started).toString())
                    lifecycleScope.launch(Dispatchers.IO) { rmp.remember("history",item) }
                }
                if(playbackState==Player.STATE_ENDED) {
                    saved=0
                    rmp.prefs.edit().remove("pos."+item.key).apply()
                    val index=queue.indexOfFirst { it.url==item.url }
                    if(!item.live && index>=0 && index<queue.lastIndex) view.post { step(1) }
                }
            }
            override fun onPlayerError(failure:PlaybackException) {
                rmp.set("playError",failure.errorCodeName)
                error("Не удалось воспроизвести. Проверьте формат или выберите другой источник.")
            }
        })
        p.setMediaItem(media.build())
        if(!item.live && saved>0) p.seekTo(saved)
        p.prepare()
        p.playWhenReady=autoplay
    }
    private fun error(message:String) {
        if(isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage(message).setPositiveButton("Повторить"){_,_-> release(); start() }
            .setNegativeButton("Назад"){_,_->finish()}.setOnCancelListener { finish() }.show()
    }
    private fun persist() {
        val p=player?:return
        if(!item.live && p.playbackState==Player.STATE_READY) {
            saved=p.currentPosition
            rmp.prefs.edit().putLong("pos."+item.key,saved).apply()
        }
    }
    private fun select(next:Media) {
        release()
        item=next
        external=null
        label.text=item.title
        saved=rmp.position(item)
        autoplay=true
        start()
    }
    private fun step(direction:Int) {
        if(queue.size<2) return
        val index=queue.indexOfFirst { it.url==item.url }
        select(queue[(index+direction+queue.size)%queue.size])
    }
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean {
        if(event.action==KeyEvent.ACTION_DOWN) when(val key=event.keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if(queue.isNotEmpty()) {
                digits=(digits+(key-KeyEvent.KEYCODE_0)).takeLast(4)
                view.showController()
                label.text=digits
                handler.removeCallbacks(tune)
                handler.postDelayed(tune,1100)
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_UP,KeyEvent.KEYCODE_MEDIA_NEXT -> { step(1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN,KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { step(-1); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { player?.let { it.playWhenReady=!it.playWhenReady }; return true }
        }
        return super.onKeyDown(keyCode,event)
    }
    private fun release() {
        val p=player?:return
        persist()
        autoplay=p.playWhenReady
        rmp.set("dropped",(p.videoDecoderCounters?.droppedBufferCount?:0).toString())
        view.player=null
        p.release()
        player=null
    }
    override fun onStart() { super.onStart(); start() }
    override fun onStop() { handler.removeCallbacks(tune); release(); super.onStop() }
}

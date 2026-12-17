package app.rmp

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.media3.ui.PlayerView
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File

// Only explicit local runs may use live services or public BitTorrent.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OpenMediaTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.rmp
    private fun enabled()=assumeTrue(InstrumentationRegistry.getArguments().getString("live")=="yes")
    @Test @androidx.test.filters.SdkSuppress(minSdkVersion=28)
    fun openTorrent() {
        enabled()
        runBlocking(Dispatchers.IO) {
            val m=Premiere.films.first()
            val bytes=app.net.bytes(m.torrent)
            val (hash,files)=app.torrents.inspect(bytes)
            val file=files.single()
            try {
                val stream=app.torrents.open(Media(file.title,"torrent://$hash/${file.index}",kind="torrent",id=file.index.toString(),torrent=hash))
                val input=TorrentDataSource(stream)
                val buf=ByteArray(64)
                try {
                    input.open(DataSpec(android.net.Uri.fromFile(stream.file)))
                    assertEquals(64,input.read(buf,0,64))
                    assertEquals("ftyp",String(buf,4,4))
                    val progress=stream.stats().first
                    assertTrue(progress<100)
                    android.util.Log.i("RmpQA","torrent head confirmed at $progress%")
                    input.close()
                    input.open(DataSpec.Builder().setUri(android.net.Uri.fromFile(stream.file)).setPosition(file.bytes-64).build())
                    assertEquals(64,input.read(buf,0,64))
                    android.util.Log.i("RmpQA","torrent seek confirmed")
                } finally { input.close() }
            } finally { app.torrents.close() }
        }
    }
    @Test fun studio() {
        enabled()
        val item=runBlocking(Dispatchers.IO) {
            val b=Blender(app)
            val films=b.list()
            assertTrue(films.size>=4)
            b.find(films.first { it.title.contains("HERO") }).first().media
        }
        verify(item)
    }
    @Test @androidx.test.filters.SdkSuppress(minSdkVersion=28)
    fun torrentPlayback() {
        enabled()
        try {
            val item=runBlocking(Dispatchers.IO) {
                val (hash,files)=app.torrents.inspect(app.net.bytes(Premiere.films.first().torrent))
                val file=files.single()
                val m=Media(file.title,"torrent://$hash/${file.index}",kind="torrent",id=file.index.toString(),torrent=hash)
                app.torrents.open(m)
                m
            }
            verify(item)
            assertTrue(app.torrents.active!!.stats().first<100)
        } finally { app.torrents.close() }
    }
    @Test fun mp4()=verify(Premiere.films.first())
    @Test fun webm()=verify(Premiere.films[2])
    @Test fun audio()=verify(Premiere.channels[1])
    @Test fun hls()=verify(Premiere.channels.first())
    @Test fun dash()=verify(Media("Sintel","https://storage.googleapis.com/shaka-demo-assets/sintel/dash.mpd"))
    private fun verify(m:Media) {
        enabled()
        val intent=Intent(app,PlayerActivity::class.java).putExtra("item",m.json().toString())
        val start=SystemClock.elapsedRealtime()
        ActivityScenario.launch<PlayerActivity>(intent).use { scenario->
            var position=0L
            var ready=false
            var p:Player?=null
            while(SystemClock.elapsedRealtime()-start<28000) {
                scenario.onActivity {
                    val v=it.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
                    p=(v.getChildAt(0) as PlayerView).player
                    if(p?.isPlaying==true) {
                        if(!ready) android.util.Log.i("RmpQA","ready ${m.title} ${SystemClock.elapsedRealtime()-start} ms")
                        ready=true
                        position=p!!.currentPosition
                    }
                }
                if(ready && position>1500) break
                Thread.sleep(250)
            }
            assertTrue(m.title+" playback",ready && position>1500)
            scenario.onActivity {
                p!!.pause()
                if(!m.live && p!!.isCurrentMediaItemSeekable) p!!.seekTo(42000L)
                p!!.play()
            }
            Thread.sleep(3500)
            scenario.onActivity {
                assertTrue(p!!.playerError==null)
                if(!m.live) assertTrue(p!!.currentPosition>=42000)
            }
        }
    }
}

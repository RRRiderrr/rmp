package app.rmp

import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.libtorrent4j.TorrentInfo
import java.io.ByteArrayOutputStream

// BEP 19 range fetch for the four known CC releases. Never follow a seed from untrusted metadata.
// Parts crossing a file boundary include the adjacent bytes required by the torrent hash.
internal object WebSeed {
    private val allowed=setOf(
        "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c",
        "c9e15763f722f23e98a29decdfae341b98d53056",
        "08ada5a7a6183aae1e09d831df6748d566095a10",
        "209c8226b299b308beaf2b9cd3fb49212dbd13ec"
    )
    fun start(app:Rmp,ti:TorrentInfo,stream:TorrentStream):Job? {
        if(ti.infoHash().toString() !in allowed) return null
        val max=app.value("down","0").toIntOrNull()?:0
        val first=stream.piece(0)
        val last=stream.piece(stream.length-1)
        return CoroutineScope(Dispatchers.IO).launch {
            delay(3500)
            var cursor=first
            while(isActive && !stream.closed && !stream.finished) {
                try {
                    val next=stream.needed(first,last,cursor)
                    if(next<0) { delay(900); continue }
                    val n=minOf(8,1_048_576/ti.pieceLength(),last-next+1)
                    val start=android.os.SystemClock.elapsedRealtime()
                    val bytes=range(app,ti,next,next+n-1)
                    var i=0
                    for(piece in next until next+n) {
                        val length=ti.pieceSize(piece)
                        stream.submit(piece,bytes.copyOfRange(i,i+length))
                        i+=length
                    }
                    cursor=if(next+n>last) first else next+n
                    val elapsed=android.os.SystemClock.elapsedRealtime()-start
                    if(max>0) delay(maxOf(0L,bytes.size*1000L/(1024L*max)-elapsed))
                    delay(120)
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) { delay(10000) }
            }
        }
    }
    private suspend fun range(app:Rmp,ti:TorrentInfo,start:Int,end:Int):ByteArray=coroutineScope {
        val storage=ti.files()
        val lo=start.toLong()*ti.pieceLength()
        val hi=end.toLong()*ti.pieceLength()+ti.pieceSize(end)
        val chunks=(0 until ti.numFiles()).mapNotNull { index->
            val base=storage.fileOffset(index)
            val size=storage.fileSize(index)
            val from=maxOf(lo-base,0)
            val to=minOf(hi-base,size)
            if(to<=from) return@mapNotNull null
            val path=storage.filePath(index)
            val request=Request.Builder().url("https://webtorrent.io/torrents/".toHttpUrl()
                .newBuilder().addPathSegments(path).build()).header("Range","bytes=$from-${to-1}")
                .header("Accept-Encoding","identity").build()
            async {
                app.net.media.newCall(request).read { response->
                    require(response.code==206 && response.header("Content-Range")=="bytes $from-${to-1}/$size")
                    response.body!!.byteStream().limited((to-from).toInt())
                }
            }
        }
        val result=ByteArrayOutputStream()
        chunks.awaitAll().forEach { result.write(it) }
        require(result.size().toLong()==hi-lo)
        result.toByteArray()
    }
}

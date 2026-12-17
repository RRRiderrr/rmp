package app.rmp

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.*
import org.libtorrent4j.*
import org.libtorrent4j.swig.settings_pack.bool_types
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

fun childFile(root:File,name:String):File {
    require(name.length in 1..768 && !File(name).isAbsolute && ':' !in name &&
        name.split('/','\\').none { it==".." || it=="." || it.isEmpty() })
    return File(root,name).canonicalFile.also { require(it.path.startsWith(root.canonicalPath+File.separator)) }
}
data class Selection(val title:String,val index:Int,val bytes:Long)
class TorrentEngine(private val app:Rmp) {
    private val root=File(app.filesDir,"torrents")
    private val session by lazy { SessionManager() }
    @Volatile var active:TorrentStream?=null
    @Volatile var status="Не запущен"
    @Synchronized private fun start() {
        if(!session.isRunning) {
            val settings=SettingsPack()
            settings.setBoolean(bool_types.ssrf_mitigation.swigValue(),true)
            for(flag in listOf(bool_types.enable_upnp,bool_types.enable_natpmp)) settings.setBoolean(flag.swigValue(),false)
            session.start(SessionParams(settings))
        }
        session.maxConnections(app.profile.connections)
        session.uploadRateLimit((app.value("up","64").toIntOrNull()?:64).coerceIn(1,4096)*1024)
        session.downloadRateLimit((app.value("down","0").toIntOrNull()?:0).coerceIn(0,65536)*1024)
    }
    fun metadata(magnet:String):ByteArray {
        require(magnet.startsWith("magnet:?xt=urn:btih:",true) && magnet.length<=4096)
        start()
        return try { session.fetchMagnet(magnet,40,app.cacheDir)?:throw IOException() }
        finally { stopIdle() }
    }
    @Synchronized fun stopIdle() {
        if(active==null && session.isRunning) session.stop()
    }
    fun inspect(data:ByteArray):kotlin.Pair<String,List<Selection>> {
        require(data.size in 1..4_000_000)
        val ti=TorrentInfo(data)
        require(ti.isValid && ti.numFiles() in 1..2000 && ti.numPieces() in 1..200000 && ti.pieceLength() in 1..16_777_216)
        val hash=ti.infoHash().toString()
        require(hash.matches(Regex("[a-fA-F0-9]{40}")))
        val folder=File(root,hash)
        val files=ti.files()
        val choices=(0 until ti.numFiles()).map { i ->
            require(files.fileFlags(i).and_(FileStorage.FLAG_SYMLINK).to_int()==0)
            val file=childFile(folder,files.filePath(i))
            Selection(file.name,i,files.fileSize(i))
        }.filter { it.bytes>0 && it.title.substringAfterLast('.').lowercase() in
            setOf("mp4","mkv","m4v","ts","webm","mov","mp3","flac","ogg","aac","wav") }
        require(choices.isNotEmpty())
        root.mkdirs()
        File(root,"$hash.torrent").writeBytes(data)
        return hash to choices
    }

    suspend fun open(media:Media):TorrentStream {
        val hash=media.torrent
        require(hash.matches(Regex("[a-fA-F0-9]{40}")))
        val data=File(root,"$hash.torrent").readBytes()
        val checked=inspect(data)
        require(checked.first==hash && checked.second.any { it.index==media.id.toInt() })
        val ti=TorrentInfo(data)
        val index=media.id.toInt()
        val folder=File(root,hash).apply { mkdirs() }
        val files=ti.files()
        val path=childFile(folder,files.filePath(index))
        require(folder.usableSpace>64L*1024*1024 && files.fileSize(index)-path.length()<folder.usableSpace)
        start()
        val priorities=Array(ti.numFiles()) { if(it==index) Priority.DEFAULT else Priority.IGNORE }
        session.download(ti,folder,null,priorities,null,TorrentFlags.SEQUENTIAL_DOWNLOAD)
        var handle=session.find(ti.infoHash())
        repeat(100) {
            if(handle==null || !handle.isValid) {
                delay(75)
                handle=session.find(ti.infoHash())
            }
        }
        val h=requireNotNull(handle)
        require(h.isValid)
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.resume()
        return TorrentStream(h,path,media,files.fileOffset(index),files.fileSize(index),ti.pieceLength()).also {
            active=it
            it.prioritize(0)
            it.seed=WebSeed.start(app,ti,it)
        }
    }

    @Synchronized fun close() {
        val stream=active
        active=null
        stream?.close()
        if(session.isRunning) session.stop()
        status="Остановлен"
    }
}

// Media3 reads only hash-verified pieces. A seek moves the deadline window, including the container tail.
class TorrentStream(private val handle:TorrentHandle,val file:File,val media:Media,
                    private val offset:Long,val length:Long,private val size:Int) {
    @Volatile var finished=false
    @Volatile var closed=false
    @Volatile var seed:Job?=null
    private var last=-1
    @Synchronized fun needed(first:Int,end:Int,cursor:Int):Int {
        if(closed || !handle.isValid) return -1
        if(last in first..end && !handle.havePiece(last)) return last
        if(!handle.havePiece(end)) return end
        for(i in cursor..end) if(!handle.havePiece(i)) return i
        for(i in first until cursor) if(!handle.havePiece(i)) return i
        return -1
    }
    @Synchronized fun submit(index:Int,bytes:ByteArray) {
        // libtorrent verifies the piece against the torrent's hash before declaring havePiece.
        if(!closed && handle.isValid && !handle.havePiece(index)) handle.addPiece(index,bytes)
    }
    fun piece(pos:Long)=((pos+offset)/size).toInt()
    @Synchronized fun prioritize(pos:Long) {
        if(finished) return
        if(closed || !handle.isValid) throw IOException()
        val current=piece(pos)
        if(current==last) return
        if(current<last || current>last+8) handle.clearPieceDeadlines()
        last=current
        val end=piece(length-1)
        for(i in current..minOf(current+10,end)) if(!handle.havePiece(i)) handle.setPieceDeadline(i,(i-current)*150)
        if(!handle.havePiece(end)) handle.setPieceDeadline(end,350)
    }
    @Synchronized fun stats():kotlin.Pair<Int,String> {
        if(closed) throw IOException()
        val state=handle.status()
        val percent=(handle.fileProgress(TorrentHandle.PIECE_GRANULARITY)[media.id.toInt()]*100/length).toInt()
        if(percent==100 && file.length()==length) finished=true
        return percent to "${state.numSeeds()} сидов · ${state.numPeers()} пиров · ${state.downloadRate()/1024} КБ/с"
    }
    @Synchronized fun available(pos:Long)=finished || (!closed && handle.isValid && handle.havePiece(piece(pos)))
    fun block(pos:Long)=minOf(size-((offset+pos)%size),length-pos).toInt()
    @Synchronized fun close() { closed=true; seed?.cancel(); if(handle.isValid) handle.pause() }
}
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class TorrentDataSource(private val stream:TorrentStream):BaseDataSource(false) {
    private var file:RandomAccessFile?=null
    private var pos=0L
    private var left=0L
    private var address:Uri?=null
    override fun getUri()=address
    override fun open(dataSpec:DataSpec):Long {
        transferInitializing(dataSpec)
        pos=dataSpec.position
        if(pos>stream.length) throw IOException()
        left=if(dataSpec.length==C.LENGTH_UNSET.toLong()) stream.length-pos else minOf(dataSpec.length,stream.length-pos)
        address=dataSpec.uri
        transferStarted(dataSpec)
        return left
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
        if(length==0) return 0
        if(left==0L) return C.RESULT_END_OF_INPUT
        stream.prioritize(pos)
        val deadline=android.os.SystemClock.elapsedRealtime()+60_000
        while(!stream.available(pos) || !stream.file.exists() || stream.file.length()<=pos) {
            if(stream.closed || android.os.SystemClock.elapsedRealtime()>deadline) throw IOException()
            try { Thread.sleep(120) } catch(_:InterruptedException){ throw java.io.InterruptedIOException() }
        }
        val input=file?:RandomAccessFile(stream.file,"r").also { file=it }
        input.seek(pos)
        val n=input.read(buffer,offset,minOf(left,length.toLong(),stream.block(pos).toLong()).toInt())
        if(n<1) throw IOException()
        pos+=n
        left-=n
        bytesTransferred(n)
        return n
    }
    override fun close() {
        file?.close()
        file=null
        if(address!=null) transferEnded()
        address=null
    }
}

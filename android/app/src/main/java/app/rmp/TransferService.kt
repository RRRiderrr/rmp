package app.rmp

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

fun Context.downloadFile(media:Media)=File(filesDir,"downloads/${media.key}.media")
class TransferService:Service() {
    companion object {
        @Volatile var current:Media?=null
        @Volatile var progress="Нет активных загрузок"
        fun enqueue(context:Context,item:Media) {
            val intent=Intent(context,TransferService::class.java).putExtra("item",item.json().toString())
            ContextCompat.startForegroundService(context,intent)
        }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var task:Job?=null
    override fun onBind(intent:Intent?)=null
    override fun onCreate() {
        super.onCreate()
        if(Build.VERSION.SDK_INT>=26) manager.createNotificationChannel(
            NotificationChannel("downloads","Загрузки",NotificationManager.IMPORTANCE_LOW))
    }
    private fun notification(line:String,percent:Int)=NotificationCompat.Builder(this,"downloads")
        .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(current?.title?:"RMP")
        .setContentText(line).setOnlyAlertOnce(true).setOngoing(true)
        .setProgress(100,percent,percent<0)
        .setContentIntent(PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE))
        .addAction(android.R.drawable.ic_media_pause,"Пауза",PendingIntent.getService(this,1,
            Intent(this,TransferService::class.java).setAction("pause"),PendingIntent.FLAG_IMMUTABLE)).build()
    private fun report(line:String,percent:Int) {
        progress=line
        manager.notify(17,notification(line,percent))
    }
    private fun allowed():Boolean {
        val network=getSystemService(ConnectivityManager::class.java)
        return (!rmp.prefs.getBoolean("wifi",false) ||
            network.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true) &&
            (!rmp.prefs.getBoolean("charge",false) || getSystemService(BatteryManager::class.java).isCharging)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action=="pause") {
            task?.cancel()
            if(task==null) stopSelf()
            return START_NOT_STICKY
        }
        if(task!=null) return START_NOT_STICKY
        val media=Media.read(JSONObject(requireNotNull(intent?.getStringExtra("item"))))
        current=media
        progress="Подготовка…"
        startForeground(17,notification(progress,-1))
        task=scope.launch {
            try {
                rmp.remember("jobs",media)
                if(!allowed()) { progress="Пауза по условиям сети или зарядки"; return@launch }
                val result=if(media.kind=="torrent") torrent(media) else download(media)
                rmp.remember("offline",result)
                rmp.remember("jobs",media,true)
                progress="Скачано · ${media.title}"
            } catch(e:CancellationException){ progress="Пауза" }
            catch(e:LinkageError){ progress="Движок несовместим с устройством" }
            catch(e:Exception){ progress=e.explain() }
            finally {
                if(media.kind=="torrent") runCatching { rmp.torrents.close() }
                current=null
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }
    private suspend fun torrent(media:Media):Media {
        val stream=rmp.torrents.open(media)
        while(true) {
            if(!allowed() || stream.file.parentFile?.usableSpace?.let { it in 1..20_000_000 }==true)
                throw CancellationException()
            val (percent,stats)=stream.stats()
            rmp.torrents.status=stats
            report("$percent% · $stats",percent)
            if(stream.finished) break
            delay(1200)
        }
        return media.copy(url=localUri(stream.file),kind="offline",id="",torrent="")
    }
    private suspend fun download(media:Media):Media {
        val target=downloadFile(media)
        target.parentFile!!.mkdirs()
        val partial=File(target.path+".part")
        val offset=partial.length()
        val request=Request.Builder().url(requireNotNull(RouteManager.publicUrl(media.url)))
            .header("Accept-Encoding","identity").apply { if(offset>0) header("Range","bytes=$offset-") }.build()
        rmp.net.media.newCall(request).read { response ->
            if(!response.isSuccessful) throw HttpFailure(response.code)
            val append=response.code==206 && offset>0
            if(append) require(response.header("Content-Range")?.startsWith("bytes $offset-")==true)
            val body=response.body!!
            val size=body.contentLength()
            require(size>0 && size<filesDir.usableSpace-32_000_000 && !body.contentType().toString().contains("text"))
            var written=0L
            var next=0L
            val total=size+if(append) offset else 0
            java.io.FileOutputStream(partial,append).use { out ->
                val input=body.byteStream()
                val b=ByteArray(65536)
                while(true) {
                    val n=input.read(b)
                    if(n<0) break
                    out.write(b,0,n)
                    written+=n
                    if(System.currentTimeMillis()>=next) {
                        if(!allowed()) throw CancellationException()
                        val percent=((total-size+written)*100/total).toInt()
                        report("$percent% · ${total/1048576} МБ",percent)
                        next=System.currentTimeMillis()+1200
                    }
                }
                require(written==size)
            }
        }
        if(!partial.renameTo(target)) throw IOException()
        return media.copy(url=localUri(target),kind="offline",subtitle="",torrent="")
    }
    private fun localUri(f:File)=android.net.Uri.fromFile(f).toString()
    override fun onTimeout(startId:Int,fgsType:Int) { stopSelf() }
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

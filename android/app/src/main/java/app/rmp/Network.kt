package app.rmp

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

enum class Route { OFF, AUTO, ON }
enum class Kind { CATALOG, AI, RESOLVER, IMAGE, HEALTH, MEDIA, IPTV, TORRENT, PORTAL, UPDATE, METADATA }
const val WORKER = "rmp-vpn-proxy.kakuchiy034.workers.dev"

object RouteManager {
    fun url(kind:Kind, path:String, worker:Boolean):String {
        require(!path.contains("..") && !path.contains('\\'))
        return when(kind) {
            Kind.CATALOG -> (if(worker) "https://$WORKER/tmdb/3/" else "https://api.themoviedb.org/3/") + path
            Kind.IMAGE -> (if(worker) "https://$WORKER/image/t/p/" else "https://image.tmdb.org/t/p/") + path
            Kind.AI -> if(worker) "https://$WORKER/openrouter" else "https://openrouter.ai/api/v1/chat/completions"
            Kind.HEALTH -> "https://$WORKER/health"
            Kind.RESOLVER -> { require(worker); "https://$WORKER/title-resolver" }
            else -> requireNotNull(publicUrl(path))
        }
    }

    fun publicUrl(value:String):String? {
        if (value.length !in 9..4096 || value.any { it <= ' ' || it == '\\' }) return null
        val u=value.toHttpUrlOrNull() ?: return null
        val host=u.host.trimEnd('.')
        if (!u.isHttps || u.username.isNotEmpty() || u.password.isNotEmpty() || host==WORKER ||
            host.endsWith(".local") || host.endsWith(".localhost") || host=="localhost" || !host.contains('.') ||
            host.all { it.isDigit() || it=='.' } || ':' in host) return null
        return u.toString()
    }
    fun external(a:InetAddress):Boolean {
        if(a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress ||
            a.isAnyLocalAddress || a.isMulticastAddress) return false
        val b=a.address
        return if(b.size==16) (b.first().toInt() and 0xe0)==0x20 else
            !(b[0].toInt()==100 && (b[1].toInt() and 0xc0)==64 || b[0].toInt()==0)
    }
    fun canRead(value:String,selected:Set<String>)=value in selected || value.startsWith("https://",true)
    fun fallback(mode:Route, code:Int)=mode==Route.AUTO && (code==0 || code==408 || code in 500..599)
}

class HttpFailure(val status:Int):IOException("HTTP $status")
fun Throwable.explain():String = when(this) {
    is HttpFailure -> when(status) {
        401,403 -> "Нет доступа. Проверьте ключ или разрешение источника (HTTP $status)."
        429,1027 -> "Лимит запросов исчерпан. Повторите позже."
        404 -> "Источник не найден."
        else -> "Сервис недоступен (HTTP $status)."
    }
    is UnknownHostException -> "Не удалось найти сервер. Проверьте подключение."
    is java.net.SocketTimeoutException, is TimeoutCancellationException -> "Сервер не ответил вовремя."
    is IllegalArgumentException -> "Проверьте адрес и формат данных."
    is javax.net.ssl.SSLException -> "Не удалось установить защищённое соединение."
    else -> "Не удалось открыть источник. Проверьте сеть и формат."
}

fun InputStream.limited(limit:Int):ByteArray {
    val out=java.io.ByteArrayOutputStream()
    val buf=ByteArray(16384)
    while(true) {
        val n=read(buf)
        if(n<0) break
        require(out.size()+n<=limit)
        out.write(buf,0,n)
    }
    return out.toByteArray()
}

// Cancellation of a page also cancels the socket, including reads in progress.
suspend fun <T> Call.read(block:(Response)->T):T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object:Callback {
        override fun onFailure(call:Call,e:IOException) { continuation.resumeWithException(e) }
        override fun onResponse(call:Call,response:Response) {
            continuation.resumeWith(runCatching { response.use { block(it) } })
        }
    })
}

class NetworkManager(context:android.content.Context) {
    private val cacheDir=context.cacheDir
    val media = OkHttpClient.Builder().apply {
        // Android 6 and 7.0 predate ISRG Root X1. Keep hostname and certificate-chain validation.
        if(android.os.Build.VERSION.SDK_INT<25) {
            val ca=context.assets.open("isrgrootx1.pem").use {
                java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(it)
                    as java.security.cert.X509Certificate
            }
            check(ca.encoded.sha256()=="96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6")
            val roots=okhttp3.tls.HandshakeCertificates.Builder().addPlatformTrustedCertificates()
                .addTrustedCertificate(ca).build()
            sslSocketFactory(roots.sslSocketFactory(),roots.trustManager)
        }
    }.dns(object:Dns {
        override fun lookup(hostname:String)=Dns.SYSTEM.lookup(hostname).filter(RouteManager::external).ifEmpty { throw UnknownHostException() }
    }).addNetworkInterceptor { chain ->
        if(RouteManager.publicUrl(chain.request().url.toString())==null) throw IOException("Unsafe media target")
        chain.proceed(chain.request())
    }.followSslRedirects(false).connectTimeout(7,TimeUnit.SECONDS)
        .readTimeout(16,TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val direct = media.newBuilder().callTimeout(22,TimeUnit.SECONDS).build()
    // Only these two clients know the fixed Worker URL. Credentials never follow redirects.
    private val api=direct.newBuilder().apply { networkInterceptors().clear() }
        .followRedirects(false).build()
    val images = media.newBuilder().apply { networkInterceptors().clear() }.addNetworkInterceptor { chain ->
        val u=chain.request().url
        if(RouteManager.publicUrl(u.toString())==null &&
            !(u.isHttps && u.host==WORKER && u.encodedPath.startsWith("/image/t/p/"))) throw IOException("Unsafe image target")
        chain.proceed(chain.request())
    }.cache(Cache(File(cacheDir,"posters"),24L*1024*1024)).build()
    @Volatile var state="Нет запросов"
    @Volatile var workerStatus="Не проверен"
    @Volatile var catalogProxy=false
    private val blocked=mutableMapOf<String,Long>()
    private val cache=linkedMapOf<String,Pair<Long,String>>()
    private val rejected=mutableMapOf<String,Long>()
    private val locks=Array(12) { kotlinx.coroutines.sync.Mutex() }
    private val lastRequest=java.util.concurrent.atomic.AtomicLong()

    suspend fun bytes(url:String,limit:Int=2_000_000):ByteArray {
        val request=Request.Builder().url(requireNotNull(RouteManager.publicUrl(url))).build()
        return direct.newCall(request).read {
            if(!it.isSuccessful) throw HttpFailure(it.code)
            it.body!!.byteStream().limited(limit)
        }
    }

    suspend fun text(kind:Kind, path:String="", mode:Route=Route.OFF, key:String="", body:String?=null,
                     refresh:Boolean=false):String {
        val id="$kind|$path|$mode|$key|$body".toByteArray().sha256()
        val mutex=locks[(id.hashCode() and Int.MAX_VALUE)%locks.size]
        mutex.lock()
        try {
            val now=System.currentTimeMillis()
            if(!refresh) synchronized(cache) { cache[id]?.takeIf { it.first>now }?.let { return it.second } }
            if(!refresh && synchronized(rejected){ (rejected[id]?:0)>now }) throw HttpFailure(401)
            val controlled=kind==Kind.CATALOG || kind==Kind.AI
            val via=kind==Kind.HEALTH || kind==Kind.RESOLVER || controlled &&
                (mode==Route.ON || (mode==Route.AUTO && key.isBlank()))
            suspend fun fetch(proxy:Boolean):String {
                val target=RouteManager.url(kind,path,proxy)
                val request=Request.Builder().url(target)
                val host=request.build().url.host
                if (synchronized(blocked){(blocked[host]?:0)>System.currentTimeMillis()}) throw HttpFailure(429)
                if(key.isNotBlank()) {
                    when {
                        proxy && kind in setOf(Kind.CATALOG,Kind.RESOLVER) -> request.header("X-TMDB-Key",key)
                        kind==Kind.CATALOG -> request.url(request.build().url.newBuilder().addQueryParameter("api_key",key).build())
                        kind==Kind.AI -> request.header("Authorization","Bearer $key")
                        else -> throw IllegalArgumentException()
                    }
                }
                if(body!=null) request.post(body.toRequestBody("application/json".toMediaType()))
                if(proxy) {
                    val t=System.currentTimeMillis()
                    val wait=synchronized(lastRequest) {
                        val next=maxOf(t,lastRequest.get()+350)
                        lastRequest.set(next)
                        next-t
                    }
                    if(wait>0) delay(wait)
                }
                val route=if(proxy) "Worker" else "Напрямую"
                try {
                    val result=(if(controlled || proxy) api else direct).newCall(request.build()).read { response ->
                        val data=response.body!!.byteStream().limited(4_000_000).decodeToString()
                        if(!response.isSuccessful) {
                            if(response.code==401 && proxy && key.isBlank()) synchronized(rejected) {
                                if(rejected.size>=64) rejected.clear()
                                rejected[id]=System.currentTimeMillis()+180000
                            }
                            val code=if(response.code==429 || response.code==1015 ||
                                data.contains("error 1027",true) || data.contains("error code: 1027",true)) 429 else response.code
                            if(code==429) synchronized(blocked) {
                                val seconds=response.header("Retry-After")?.toLongOrNull()?.coerceIn(1,86400)?:60
                                blocked[host]=System.currentTimeMillis()+seconds*1000
                            }
                            throw HttpFailure(code)
                        }
                        data
                    }
                    if(kind==Kind.CATALOG) catalogProxy=proxy
                    if(proxy) workerStatus="Доступен"
                    if(controlled) state="$kind · $route · OK"
                    return result
                } catch(e:IOException) {
                    if(proxy) workerStatus=e.explain()
                    if(controlled) state="$kind · $route · ${e.explain()}"
                    throw e
                }
            }
            val data=try { fetch(via) } catch(e:IOException) {
                currentCoroutineContext().ensureActive()
                if(!controlled || via || !RouteManager.fallback(mode,(e as? HttpFailure)?.status?:0)) throw e
                fetch(true)
            }
            if(data.length<400_000 && kind!=Kind.HEALTH) synchronized(cache) {
                if(cache.size>=20) cache.remove(cache.keys.first())
                cache[id]=now+180_000 to data
            }
            return data
        } finally { mutex.unlock() }
    }
}

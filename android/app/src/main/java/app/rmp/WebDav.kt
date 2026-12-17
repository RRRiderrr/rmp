package app.rmp

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader

// Only a user-entered HTTPS server may address a LAN. Never accept DAV actions from a portal.
object WebDav {
    private val types=setOf("mp4","mov","mkv","webm","m4v","aac","mp3","flac","m4a","ogg","wav","ts")
    fun root(value:String):HttpUrl {
        val url=requireNotNull(value.toHttpUrlOrNull())
        require(value.length<=2048 && url.isHttps && url.host.trimEnd('.')!=WORKER &&
            url.username.isEmpty() && url.password.isEmpty() && url.query==null && url.fragment==null)
        return if(url.encodedPath.endsWith("/")) url else url.newBuilder().addPathSegment("").build()
    }
    fun inside(base:HttpUrl,url:HttpUrl)=url.isHttps && url.host==base.host && url.port==base.port &&
        url.username.isEmpty() && url.password.isEmpty() && url.query==null && url.fragment==null &&
        url.encodedPath.startsWith(base.encodedPath) && url.pathSegments.none {
            it==".." || it=="." || '/' in it || '\\' in it || '%' in it
        }

    fun parse(folder:HttpUrl,xml:String):List<Media> {
        require(xml.length<=2000000 && !xml.contains("<!DOCTYPE",true) && !xml.contains("<!ENTITY",true))
        val p=XmlPullParserFactory.newInstance().newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
        p.setInput(StringReader(xml))
        val entries=mutableListOf<Media>()
        var href=""
        var directory=false
        var response=false
        while(p.next()!=XmlPullParser.END_DOCUMENT) {
            require(p.depth<32 && entries.size<=3000)
            if(p.eventType==XmlPullParser.START_TAG) when(p.name) {
                "response"->{ href=""; directory=false; response=true }
                "href"->if(response && href.isEmpty()) href=p.nextText()
                "collection"->if(response) directory=true
            }
            if(p.eventType==XmlPullParser.END_TAG && p.name=="response") {
                response=false
                val u=folder.resolve(href)?:continue
                if(!inside(folder,u) || u==folder) continue
                val title=u.pathSegments.lastOrNull { it.isNotEmpty() }?:continue
                if(directory) entries.add(Media(title,root(u.toString()).toString(),kind="davFolder"))
                else if(title.substringAfterLast('.').lowercase() in types)
                    entries.add(Media(title,u.toString(),kind="dav"))
            }
        }
        return entries.distinctBy { it.url }.sortedBy { it.title }
    }
    fun client(app:Rmp):OkHttpClient {
        val server=root(app.secret("dav"))
        val token=app.secret("davAuth")
        return app.net.media.newBuilder().dns(Dns.SYSTEM).followRedirects(false)
            .apply { networkInterceptors().clear() }.addInterceptor { chain->
                val request=chain.request()
                if(!inside(server,request.url)) throw IOException("Invalid origin")
                val b=request.newBuilder()
                if(token.isNotEmpty()) b.header("Authorization",token)
                chain.proceed(b.build())
            }.build()
    }
    suspend fun list(app:Rmp,url:String):List<Media> {
        val path=root(url)
        val body="""<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""
        val req=Request.Builder().url(path).header("Depth","1").method("PROPFIND",
            body.toRequestBody("application/xml".toMediaType())).build()
        return client(app).newCall(req).read {
            if(!it.isSuccessful) throw HttpFailure(it.code)
            parse(path,it.body!!.byteStream().limited(2_000_000).decodeToString())
        }
    }
}
fun MainActivity.configureDav() {
    ask("Папка WebDAV","https://server/path/") { input->
        val url=runCatching { WebDav.root(input) }.getOrNull()
        if(url==null) { toast("Проверьте адрес HTTPS"); return@ask }
        fun connect(auth:String) {
            load({
                rmp.protect("davAuth","")
                rmp.protect("dav",url.toString())
                rmp.protect("davAuth",auth)
            }) { dav(url.toString()) }
        }
        ask("Логин · пусто для гостя") { name->
            if(name.isBlank()) connect("") else ask("Пароль",secure=true) { pass->connect(Credentials.basic(name,pass)) }
        }
    }
}
fun MainActivity.dav(url:String):Unit=page("WebDAV") {
    load({ WebDav.list(rmp,url) }) { items->
        if(items.isEmpty()) feed.note("Нет доступных медиафайлов")
        val queue=items.filter { it.kind=="dav" }
        items.forEach { item->
            if(item.kind=="davFolder") feed.row("▸  "+item.title){ dav(item.url) }
            else feed.row(item.title){ play(item,queue) }
        }
    }
}

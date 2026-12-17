package app.rmp

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress

class CoreTest {
    private val sample="https://example.org/live/movie.m3u8"
    @Test fun onlySelectedApisUseWorker() {
        for(k in listOf(Kind.MEDIA,Kind.IPTV,Kind.PORTAL,Kind.TORRENT,Kind.UPDATE,Kind.METADATA)) {
            assertEquals(sample,RouteManager.url(k,sample,true))
            assertTrue(runCatching { RouteManager.url(k,"https://$WORKER/tmdb/file",true) }.isFailure)
        }
        assertEquals("https://$WORKER/tmdb/3/movie/12",RouteManager.url(Kind.CATALOG,"movie/12",true))
        assertEquals("https://$WORKER/image/t/p/w185/a.jpg",RouteManager.url(Kind.IMAGE,"w185/a.jpg",true))
        assertEquals("https://$WORKER/openrouter",RouteManager.url(Kind.AI,"",true))
        assertFalse(RouteManager.url(Kind.AI,"",false).contains(WORKER))
        assertFalse(RouteManager.url(Kind.CATALOG,"discover/movie",false).contains(WORKER))
    }
    @Test fun nestedMediaCannotReadLocalFiles() {
        val selection=setOf("content://picker/subtitle/2")
        for(bad in listOf("file:///data/local","content://picker/subtitle/3","asset:///isrgrootx1.pem",
            "http://localhost/","data:text/plain;base64,AAA","udp://127.0.0.1")) {
            assertFalse(RouteManager.canRead(bad,selection))
        }
        assertTrue(RouteManager.canRead(selection.first(),selection))
        assertTrue(RouteManager.canRead(sample,selection))
    }
    @Test fun retryPolicy() {
        for(code in listOf(0,408,500,503)) assertTrue(RouteManager.fallback(Route.AUTO,code))
        for(code in listOf(400,401,403,404,429,1027)) assertFalse(RouteManager.fallback(Route.AUTO,code))
        for(mode in listOf(Route.OFF,Route.ON)) assertFalse(RouteManager.fallback(mode,503))
    }
    @Test fun maliciousInput() {
        for(bad in listOf("file:///etc/passwd","javascript:alert(1)","https://a:b@host.test/",
            "https://localhost./","https://127.1","https://[::1]/","https://169.254.169.254/",
            "http://example.org","content://x","https://foo.local/a","https://$WORKER./abc"))
            assertNull(bad,RouteManager.publicUrl(bad))
        for(ip in listOf("10.0.0.1","127.0.0.1","192.168.0.1","169.254.1.1","100.66.1.1","::1","fd00::2"))
            assertFalse(RouteManager.external(InetAddress.getByName(ip)))
        assertTrue(RouteManager.external(InetAddress.getByName("8.8.8.8")))
    }
    @Test fun directAndDuplicatePlaylists() {
        val data="#EXTM3U\n#EXTINF:-1 tvg-id=\"tv1\" group-title=\"EN\",Channel\n$sample\nfile:///abc\n$sample\n"
        assertEquals(1,Iptv.channels(data).size)
        assertEquals("Channel",Iptv.channels(data.substringBefore("file:")).single().title)
        assertEquals("tv1",Iptv.channels(data.substringBefore("file:")).single().id)
        assertTrue(Iptv.channels("#EXTINF:-1,Test\nhttps://localhost/a").isEmpty())
        assertTrue(runCatching { Iptv.channels("#EXTM3U\n#EXT-X-STREAM-INF:CODECS=abc") }.isFailure)
        assertTrue(runCatching { ByteArray(65537).inputStream().limited(65536) }.isFailure)
    }
    @Test fun davStaysInFolder() {
        val root=WebDav.root("https://example.org/my/")
        fun link(value:String)="<d:response><d:href>$value</d:href></d:response>"
        val body="""<d:multistatus xmlns:d="DAV:">"""+
            listOf("/my/movie.mp4","/other/movie.mp4","https://example.org.evil/my/wrong.mp4",
                "/my/%2e%2e/bad.mp4","/my/test.xml","/my/test%2Fbad.mp4").joinToString("") { link(it) }+"</d:multistatus>"
        assertEquals("movie.mp4",WebDav.parse(root,body).single().title)
        assertTrue(runCatching { WebDav.root("https://user:pass@host/") }.isFailure)
    }
    @Test fun epg() {
        val data="""<tv><programme channel="tv1" start="20240101120000 +0100" stop="20240101130000 +0100"><title>News</title></programme></tv>"""
        assertEquals("News",Iptv.guide(data,0)["tv1"]!!.single().title)
        assertEquals(1704106800000L,Iptv.guide(data,0)["tv1"]!!.single().from)
        assertTrue(Iptv.guide(data,1800000000000L).isEmpty())
        assertTrue(runCatching { Iptv.guide("<!DOCTYPE root><tv/>",0) }.isFailure)
    }
    @Test fun portals() {
        val json="""{"menu":[{"label":"Live","content":"https://example.org/list.json"}],"pages":[{"items":[{"action":"video:$sample"},{"action":"video:file:///tmp"},{"action":"script:evil"},{"action":"audio:https://example.org/a.mp3"}]}]}"""
        assertEquals(listOf("portal","video","audio"),PortalEngine.parse(json).map { it.kind })
        assertEquals(4,PortalEngine.parse(File("src/main/assets/cinema.json").readText()).size)
        assertTrue(runCatching { PortalEngine.parse("[".repeat(42)) }.isFailure)
    }
    @Test fun noPathTraversal() {
        val root=File("build/folder")
        for(path in listOf("/file","a/../../b","..","a\\..\\b","D:movie","a//b"))
            assertTrue(runCatching { childFile(root,path) }.isFailure)
        assertEquals("s01.mkv",childFile(root,"show/s01.mkv").name)
    }
    @Test fun rmpApiContract() {
        val url=RmpPlayers.request("Два слова","12","tt789","45")
        assertTrue(url.contains("imdb=tt789&tmdb=12&kinopoisk=45&title="))
        assertEquals("https://api.kinobox.tv/api/players?kinopoisk=37",RmpPlayers.request("",kinopoisk="37"))
        val json="""{"data":[{"type":"Turbo","iframeUrl":"https://example.org/b"},{"type":"bad","iframeUrl":"file:///x"},{"type":"Kinomega","iframeUrl":"https://example.org/a"},{}]}"""
        assertEquals(listOf("Kinomega","Turbo"),RmpPlayers.parse(json).map { it.first })
        assertEquals("Turbo",RmpPlayers.parse(json,"Turbo").first().first)
        assertTrue(runCatching { RmpPlayers.parse("{}") }.isFailure)
    }
    @Test fun adaptersAreIndependent()=runBlocking {
        val a=Adapter { listOf(Source("ok",it)) }
        val result=SourceManager(listOf(a,Adapter { error("offline") },a)).find(Media("A",sample))
        assertEquals("ok",result.single().label)
    }
    @Test fun callCancellation()=runBlocking {
        MockWebServer().use { server->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val call=OkHttpClient().newCall(Request.Builder().url(server.url("/")).build())
            assertNull(withTimeoutOrNull(240) { call.read { it.code } })
            assertTrue(call.isCanceled())
        }
    }
    @Test fun stableKeysAndConfig() {
        val m=Premiere.films.first()
        assertEquals(m,Media.read(JSONObject(m.json().toString())))
        assertEquals(m.key,m.copy(title="Другой перевод").key)
        assertTrue(newer("1.10.1","1.9.9"))
        assertFalse(newer("1.0.0","1.0.0"))
        assertFalse(newer("1.0.0-beta","0.1.0"))
        assertTrue(Filter(year="2010",rating="7").query(false).contains("primary_release_year=2010"))
    }
}

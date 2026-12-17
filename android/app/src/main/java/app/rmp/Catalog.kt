package app.rmp

import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

fun String.encoded()=URLEncoder.encode(this,"UTF-8")
data class Filter(val year:String="",val genre:String="",val country:String="",val exclude:String="",
                  val rating:String="",val sort:String="popularity.desc") {
    fun query(tv:Boolean):String {
        val date=if(tv) "first_air_date" else "primary_release_date"
        val args=linkedMapOf("sort_by" to sort.replace("release_date",date))
        if(year.matches(Regex("[0-9]{4}"))) args[if(tv) "first_air_date_year" else "primary_release_year"]=year
        if(genre.matches(Regex("[0-9]+"))) args["with_genres"]=genre
        if(country.matches(Regex("[A-Z]{2}"))) args["with_origin_country"]=country
        if(rating.toDoubleOrNull()?.let { it in 0.0..10.0 }==true) args["vote_average.gte"]=rating
        return args.entries.joinToString("&") { it.key+"="+it.value.encoded() }
    }
}
class Catalog(private val app:Rmp) {
    private val net=app.net
    suspend fun tmdb(path:String,mode:Route=app.mode, refresh:Boolean=false):JSONObject {
        val key=app.secret("tmdb")
        return JSONObject(net.text(Kind.CATALOG,path,mode,key,refresh=refresh))
    }
    private fun parse(j:JSONObject,tv:Boolean):Media {
        val path=j.str("poster_path")
        val size=if(app.profile.ordinal<2) "w185" else "w342"
        val poster=if(path.matches(Regex("/[a-zA-Z0-9._-]+"))) RouteManager.url(Kind.IMAGE,"$size$path",net.catalogProxy) else ""
        val year=j.str(if(tv)"first_air_date" else "release_date").take(4)
        val rating=j.optDouble("vote_average",0.0)
        return Media(j.str("title").ifBlank { j.str("name") },image=poster,desc=j.str("overview"),
            info="$year  ·  ★ %.1f  ·  TMDb".format(rating),kind=if(tv)"series" else "movie",id=j.str("id"))
    }
    suspend fun discover(tv:Boolean,filter:Filter,page:Int=1,search:String=""):List<Media> {
        val type=if(tv) "tv" else "movie"
        val prefix=if(search.isBlank()) "discover/$type?"+filter.query(tv) else "search/$type?query="+search.encoded()
        val result=tmdb("$prefix&language=ru-RU&include_adult=false&page=$page")
        return result.optJSONArray("results").objects().filter { row ->
            val countries=row.optJSONArray("origin_country")
            countries==null || (0 until countries.length()).none { countries.optString(it) in filter.exclude.split(",") }
        }.map { parse(it,tv) }
    }
    suspend fun details(item:Media):Media {
        val tv=item.kind=="series"
        val type=if(tv) "tv" else "movie"
        val j=tmdb("$type/${item.id}?language=ru-RU&append_to_response=credits,videos,external_ids")
        val actors=j.optJSONObject("credits")?.optJSONArray("cast").objects().take(9).joinToString(", ") { it.str("name") }
        val genres=j.optJSONArray("genres").objects().joinToString("  ·  ") { it.str("name") }
        val video=j.optJSONObject("videos")?.optJSONArray("results").objects().firstOrNull {
            it.str("site")=="YouTube" && it.optBoolean("official") && it.str("key").matches(Regex("[a-zA-Z0-9_-]{11}"))
        }?.str("key")
        return item.copy(desc=listOf(genres,item.desc,actors).filter(String::isNotBlank).joinToString("\n\n"),
            trailer=if(video==null) "" else "https://www.youtube.com/watch?v=$video")
    }
    suspend fun maze(query:String="",page:Int=0):List<Media> {
        val path=if(query.isBlank()) "shows?page=$page" else "search/shows?q="+query.encoded()
        return JSONArray(net.text(Kind.METADATA,"https://api.tvmaze.com/$path")).objects().mapNotNull {
            val j=it.optJSONObject("show")?:it
            if(j.str("name").isBlank() || j.optJSONArray("genres")?.toString().orEmpty().contains("Adult")) return@mapNotNull null
            val poster=j.optJSONObject("image")?.str("medium").orEmpty()
            Media(j.str("name"),image=RouteManager.publicUrl(poster).orEmpty(),
                desc=j.str("summary").replace(Regex("<[^>]*>"),"")+"\n\nTVmaze · CC BY-SA\n"+j.str("url"),
                info=j.str("premiered").take(4)+"  ·  TVmaze",kind="maze",id=j.str("id"))
        }
    }
    suspend fun ai(query:String):String {
        val key=app.secret("router")
        val messages=JSONArray().put(JSONObject().put("role","system").put("content",
            "По описанию сюжета или настроения подбери один фильм или сериал. Верни только русское название без года."))
            .put(JSONObject().put("role","user").put("content",query.take(450)))
        val body=JSONObject().put("model","openrouter/free").put("messages",messages).put("max_tokens",96).toString()
        val response=JSONObject(net.text(Kind.AI,"",app.mode,key,body))
        return response.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            .getString("content").trim().trim('"','«','»').take(140).also { require(it.isNotEmpty()) }
    }
}

data class Source(val label:String,val media:Media)
fun interface Adapter { suspend fun find(item:Media):List<Source> }

class SourceManager(private val adapters:List<Adapter>) {
    suspend fun find(item:Media):List<Source> = supervisorScope {
        adapters.map { adapter -> async {
            try { withTimeoutOrNull(9000) { adapter.find(item) }.orEmpty() }
            catch(e:CancellationException){ throw e }
            catch(_:Exception) { emptyList() }
        } }.awaitAll().flatten().distinctBy { it.media.url.ifBlank { it.media.torrent } }
    }
}

// RMP V3 fetchKinoboxSources. A player document must never be handed to ExoPlayer as a stream.
object RmpPlayers {
    fun request(title:String,tmdb:String="",imdb:String="",kinopoisk:String=""):String {
        val b="https://api.kinobox.tv/api/players".toHttpUrl().newBuilder()
        for((k,v) in listOf("imdb" to imdb,"tmdb" to tmdb,"kinopoisk" to kinopoisk,"title" to title)) {
            if(v.isNotBlank()) b.addQueryParameter(k,v.trim())
        }
        return b.build().also { require(it.querySize>0) }.toString()
    }
    fun parse(json:String,preferred:String="")=JSONObject(json).getJSONArray("data").objects().mapNotNull {
        val url=RouteManager.publicUrl(it.str("iframeUrl"))?:return@mapNotNull null
        val label=it.str("type").trim().take(60).ifBlank { return@mapNotNull null }
        label to url
    }.distinct().sortedBy { when { it.first==preferred -> -1; it.first.equals("turbo",true)->1; else->0 } }
}

package app.rmp

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this).hex()
fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)

data class Media(
    val title: String,
    val url: String = "",
    val image: String = "",
    val desc: String = "",
    val info: String = "",
    val kind: String = "video",
    val id: String = "",
    val torrent: String = "",
    val subtitle: String = "",
    val trailer: String = ""
) {
    val key get() = (if (id.isNotBlank() && !live && kind!="torrent") "$kind/$id" else url.ifEmpty { title }).toByteArray().sha256()
    val live get() = kind == "tv" || kind == "radio"
    fun json() = JSONObject().put("title",title).put("url",url).put("image",image)
        .put("desc",desc).put("info",info).put("kind",kind).put("id",id)
        .put("torrent",torrent).put("subtitle",subtitle).put("trailer",trailer)
    companion object {
        fun read(j: JSONObject) = Media(j.str("title"),j.str("url"),j.str("image"),j.str("desc"),
            j.str("info"),j.str("kind"),j.str("id"),j.str("torrent"),j.str("subtitle"),j.str("trailer"))
    }
}

object Premiere {
    private const val root = "https://webtorrent.io/torrents/"
    private fun film(name:String, title:String, year:Int, info:String, desc:String): Media {
        val stem = name.replace(" ", "%20")
        val folder = "$root$stem/"
        val ext = if (year==2012) "webm" else "mp4"
        val subtitle = if (year==2012 || year==2010) "$folder$stem.ru.srt" else ""
        return Media(title, "$folder$stem.$ext", folder+"poster.jpg",
            "$desc\n\n$name  ·  © Blender Foundation  ·  CC BY\nblender.org / WebTorrent",
            "$year  ·  $info", torrent = root + name.lowercase().replace(" ","-") + ".torrent",
            subtitle = subtitle, trailer = if(year==2010) "https://download.blender.org/durian/trailer/sintel_trailer-720p.mp4" else "")
    }
    val films = listOf(
        film("Sintel","Синтел",2010,"Фэнтези  ·  15 мин","Девушка отправляется через горы на поиски дракончика, которого она однажды спасла."),
        film("Big Buck Bunny","Большой Бак",2008,"Комедия  ·  10 мин","Добродушный кролик решает проучить троих лесных хулиганов."),
        film("Tears of Steel","Слёзы стали",2012,"Фантастика  ·  12 мин","В Амстердаме будущего учёные воссоздают встречу двух влюблённых, чтобы остановить роботов."),
        film("Cosmos Laundromat","Космическая прачечная",2015,"Приключения  ·  12 мин","Загадочный незнакомец предлагает овечке Франку прожить множество жизней.")
    )
    val channels = listOf(
        Media("Al Jazeera English","https://live-hls-apps-aje-fa.getaj.net/AJE/index.m3u8",info="Новости  ·  EN  ·  HLS",kind="tv"),
        Media("FIP","https://icecast.radiofrance.fr/fip-midfi.mp3",info="Radio France  ·  FR  ·  MP3",kind="radio")
    )
}

package app.rmp

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Only public videos on the studio's own channel, no federation or arbitrary remote file hosts. */
class Blender(private val app:Rmp):Adapter {
    private val base="https://video.blender.org"
    private val channel="blender_open_movies"
    private val uuid=Regex("[a-f0-9-]{36}")
    private fun allowed(url:String)=RouteManager.publicUrl(url)?.takeIf { it.toHttpUrl().host=="video.blender.org" }
    private fun public(item:JSONObject)=!item.optBoolean("nsfw") && item.str("uuid").matches(uuid) &&
        item.optJSONObject("channel")?.str("name")==channel && item.optJSONObject("privacy")?.optInt("id")==1
    suspend fun list():List<Media> {
        val response=app.net.text(Kind.METADATA,"$base/api/v1/video-channels/$channel/videos?count=50&sort=-publishedAt")
        return JSONObject(response).optJSONArray("data").objects().filter(::public).map { j->
            val id=j.str("uuid")
            val label=j.str("name").substringBefore(" - Blender").take(98)
            val licence=j.optJSONObject("licence")?.takeIf { it.optInt("id")>0 }?.str("label")
            val author="© Blender Studio" + if(licence.isNullOrBlank()) "" else " · CC $licence"
            Media(label,image=allowed(base+j.str("previewPath")).orEmpty(),kind="blender",id=id,
                info="${j.optInt("duration")/60} мин  ·  Blender Studio",
                desc="$author\n$base/w/$id")
        }
    }
    override suspend fun find(item:Media):List<Source> {
        require(item.id.matches(uuid))
        val data=JSONObject(app.net.text(Kind.METADATA,"$base/api/v1/videos/${item.id}"))
        require(public(data) && data.str("uuid")==item.id)
        val result=mutableListOf<Source>()
        data.optJSONArray("streamingPlaylists").objects().forEach { p->
            allowed(p.str("playlistUrl"))?.let { url->
                result.add(Source("Автоматически · HLS",item.copy(url=url)))
            }
        }
        val cap=app.value("height").toIntOrNull()?:app.profile.height
        data.optJSONArray("files").objects()
            .map { (it.optJSONObject("resolution")?.optInt("id")?:0) to it }
            .filter { it.first>0 }.sortedBy { if(it.first<=cap) cap-it.first else it.first+cap }
            .forEach { (height,f)->
                allowed(f.str("fileUrl"))?.let { url->
                    val kind=if(data.optBoolean("downloadEnabled") && url.endsWith(".mp4")) "blenderFile" else item.kind
                    result.add(Source("$height p  ·  ${f.optLong("size")/1048576} МБ",item.copy(url=url,kind=kind)))
                }
            }
        return result
    }
}

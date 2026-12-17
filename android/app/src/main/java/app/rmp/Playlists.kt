package app.rmp

import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale

object Iptv {
    private val attr=Regex("""([\w-]+)="([^"]*)"""")
    fun channels(text:String,radio:Boolean=false):List<Media> {
        require(text.length<=4_000_000)
        val rows=linkedMapOf<String,Media>()
        var meta=""
        for(raw in text.lineSequence()) {
            val line=raw.trim()
            if(line.length>4096) { meta=""; continue }
            if(line.startsWith("#EXT-X-")) throw IllegalArgumentException("HLS")
            if(line.startsWith("#EXTINF:")) { meta=line; continue }
            if(line.startsWith("#") || line.isEmpty()) continue
            val saved=meta
            meta=""
            val url=RouteManager.publicUrl(line)?:continue
            val fields=attr.findAll(saved).associate { it.groupValues[1] to it.groupValues[2] }
            val kind=if(radio || fields["radio"]=="true") "radio" else "tv"
            val name=saved.substringAfterLast(',',"").trim().ifBlank { fields["tvg-name"]?:"Канал "+(rows.size+1) }
            val group=listOfNotNull(fields["group-title"],fields["tvg-country"],fields["tvg-language"]).joinToString(" · ")
            if(url in rows) continue
            rows[url]=Media(name.take(140),url,RouteManager.publicUrl(fields["tvg-logo"].orEmpty()).orEmpty(),
                info=group,kind=kind,id=fields["tvg-id"].orEmpty())
            if(rows.size>=4000) break
        }
        return rows.values.toList()
    }

    data class Show(val from:Long,val to:Long,val title:String)
    fun guide(data:String,now:Long):Map<String,List<Show>> {
        require(data.length<=8_000_000 && !data.contains("<!DOCTYPE",true) && !data.contains("<!ENTITY",true))
        val parser=XmlPullParserFactory.newInstance().newPullParser()
        if(parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        parser.setInput(StringReader(data))
        val fmt=SimpleDateFormat("yyyyMMddHHmmss Z",Locale.US).apply { isLenient=false }
        fun time(key:String)=runCatching {
            val value=parser.getAttributeValue(null,key)
            fmt.parse(if(value.length==14) "$value +0000" else value)!!.time
        }.getOrDefault(0L)
        val guide=mutableMapOf<String,MutableList<Show>>()
        var id=""
        var from=0L
        var to=0L
        var count=0
        while(parser.next()!=XmlPullParser.END_DOCUMENT) {
            require(parser.depth<32 && count++<400000)
            if(parser.eventType==XmlPullParser.END_TAG && parser.name=="programme") id=""
            if(parser.eventType!=XmlPullParser.START_TAG) continue
            if(parser.name=="programme") {
                id=parser.getAttributeValue(null,"channel").orEmpty()
                from=time("start")
                to=time("stop")
            } else if(parser.name=="title" && id.isNotBlank() && from>0 && to>now && to>from) {
                val title=parser.nextText().take(180)
                guide.getOrPut(id){ mutableListOf() }.add(Show(from,to,title))
                id=""
            }
        }
        return guide.mapValues { (_,shows)->shows.sortedBy { it.from }.take(2) }
    }
}

object PortalEngine {
    fun parse(data:String):List<Media> {
        require(data.length<=1_500_000)
        var depth=0
        var quoted=false
        var escaped=false
        for(c in data) {
            if(escaped) { escaped=false; continue }
            if(quoted && c=='\\') escaped=true
            if(c=='"') quoted=!quoted
            if(!quoted && c in "{[") require(++depth<40)
            if(!quoted && c in "]}") require(--depth>=0)
        }
        val result=mutableListOf<Media>()
        fun visit(node:JSONObject,group:String) {
            require(result.size<1500)
            val title=listOf("label","title","name","headline").firstNotNullOfOrNull { node.str(it).ifBlank { null } }.orEmpty()
            val action=node.str("action")
            val command=action.substringBefore(':')
            val kind=when(command) {
                "audio" -> "audio"
                "video" -> "video"
                "content","menu","panel","playlist" -> "portal"
                else -> if(node.has("content") && node.opt("content") is String) "portal" else ""
            }
            val raw=if(action.isBlank()) node.str("content") else action.substringAfter(':',"")
            val url=RouteManager.publicUrl(raw)
            if(kind.isNotEmpty() && url!=null) result.add(Media(title.ifBlank { command }.take(140),url,
                RouteManager.publicUrl(node.str("image")).orEmpty(),node.str("description").take(500),group,kind))
            for(k in listOf("menu","pages","items","panels","content","start","data")) {
                val label=title.ifBlank { group }
                node.optJSONObject(k)?.let { visit(it,label) }
                node.optJSONArray(k).objects().forEach { visit(it,label) }
            }
        }
        visit(JSONObject(data),"")
        return result.distinctBy { it.url }
    }
}

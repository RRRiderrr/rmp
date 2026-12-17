package app.rmp

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import androidx.core.net.toFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

fun MainActivity.library(tree:Uri,doc:String=DocumentsContract.getTreeDocumentId(tree)):Unit=page("Медиатека") {
    load({
        val uri=DocumentsContract.buildChildDocumentsUriUsingTree(tree,doc)
        val list=mutableListOf<Media>()
        contentResolver.query(uri,arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE),
            null,null,null)?.use { cursor->
            while(cursor.moveToNext() && list.size<3000) {
                val id=cursor.getString(0)
                val title=cursor.getString(1)?:continue
                val mime=cursor.getString(2).orEmpty()
                val url=DocumentsContract.buildDocumentUriUsingTree(tree,id).toString()
                if(mime==Document.MIME_TYPE_DIR) list.add(Media(title,url,kind="dir",id=id))
                else if(mime.startsWith("audio/") || mime.startsWith("video/")) list.add(Media(title,url,kind="file"))
            }
        }
        list.sortedBy { it.title }
    }) { files->
        if(files.isEmpty()) feed.note("Нет доступных файлов")
        val queue=files.filter { it.kind=="file" }
        files.forEach { m->
            if(m.kind=="dir") feed.row("▸  "+m.title){ library(tree,m.id) }
            else feed.row(m.title){ play(m,queue) }
        }
    }
}

fun MainActivity.importFile(uri:Uri,kind:String) {
    runCatching { contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    load({
        val name=contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if(it.moveToFirst()) it.getString(0) else null
        }?:"Медиа"
        val bytes=if(kind=="video") null else requireNotNull(contentResolver.openInputStream(uri)).use { it.limited(4_000_000) }
        name to bytes
    }) { (name,bytes)->
        when(kind) {
            "video" -> play(Media(name,uri.toString(),kind="file"))
            "torrent" -> torrentConsent("",bytes)
            "xml" -> load({ Iptv.guide(bytes!!.decodeToString(),System.currentTimeMillis()); File(filesDir,"guide.xml").writeBytes(bytes) }) {
                rmp.protect("epg",""); redraw()
            }
            else->load({ Iptv.channels(bytes!!.decodeToString(),kind=="radio").also { require(it.isNotEmpty()) }
                File(filesDir,"$kind.m3u").writeBytes(bytes) }) { redraw() }
        }
    }
}

fun MainActivity.playlist(radio:Boolean) {
    val name=if(radio)"radio" else "tv"
    choose("Плейлисты и программа",listOf("Добавить M3U по HTTPS","Открыть M3U с устройства","URL программы XMLTV","Файл XMLTV","Очистить мои списки")) {
        when(it) {
            0->ask("Плейлист","https://…") { value->
                val url=RouteManager.publicUrl(value)
                if(url==null) toast("Проверьте URL") else {
                    rmp.remember(name,Media(Uri.parse(url).host.orEmpty(),url))
                    redraw()
                }
            }
            1->pick(name)
            2->ask("XMLTV","https://…") { url->
                if(url.isNotBlank() && RouteManager.publicUrl(url)==null) toast("Проверьте URL")
                else { rmp.protect("epg",url); redraw() }
            }
            3->pick("xml")
            else-> {
                rmp.clear(name); rmp.protect("epg","")
                File(filesDir,"$name.m3u").delete()
                File(filesDir,"guide.xml").delete()
                redraw()
            }
        }
    }
}

fun MainActivity.channels(radio:Boolean) {
    val name=if(radio)"radio" else "tv"
    val queue=Premiere.channels.filter { it.kind==name }.toMutableList()
    fun add(items:List<Media>,guide:Map<String,List<Iptv.Show>> = emptyMap(),start:Int=0) {
        val time=SimpleDateFormat("HH:mm",Locale.getDefault())
        feed.append(items.mapIndexed { i,ch->
            val epg=guide[ch.id].orEmpty().joinToString("\n"){ time.format(Date(it.from))+"   "+it.title }
            Row("${i+1+start}   ${ch.title}",epg.ifEmpty { ch.info },Tile.ROW,ch.image) {
                play(ch,queue.toList())
            }
        })
    }
    add(queue)
    feed.row("Плейлисты и телепрограмма","M3U  ·  XMLTV"){ playlist(radio) }
    feed.row("Поиск и избранное","Название, страна, язык или группа") {
        ask("Поиск по списку"){ query->
            val found=queue.filter { (it.title+" "+it.info).contains(query,true) }
            page("Каналы") {
                if(found.isEmpty()) feed.note("Нет совпадений")
                found.forEach { ch->feed.row(ch.title,ch.info){ detail(ch) } }
            }
        }
    }
    load({
        val file=File(filesDir,"$name.m3u")
        val xml=File(filesDir,"guide.xml")
        val urls=rmp.list(name)
        val items=mutableListOf<Media>()
        var failures=0
        if(file.isFile) items.addAll(Iptv.channels(file.readText(),radio))
        for(entry in urls.take(10)) {
            try {
                val data=rmp.net.text(Kind.IPTV,entry.url)
                items.addAll(Iptv.channels(data,radio))
            } catch(e:kotlinx.coroutines.CancellationException){ throw e }
            catch(_:Exception){ failures++ }
        }
        val guide=try {
            val u=rmp.secret("epg")
            val data=if(u.isNotBlank()) rmp.net.bytes(u,8_000_000).decodeToString() else if(xml.exists()) xml.readText() else ""
            if(data.isNotBlank()) Iptv.guide(data,System.currentTimeMillis()) else emptyMap()
        } catch(e:kotlinx.coroutines.CancellationException){ throw e }
        catch(_:Exception){ failures++; emptyMap() }
        Triple(items.distinctBy { it.url }.take(4000),guide,failures)
    }) { (items,guide,failures)->
        val offset=queue.size
        queue.addAll(items)
        add(items,guide,offset)
        if(failures>0) feed.note("Недоступно списков или программ · $failures")
    }
}

fun MainActivity.portals() {
    feed.row("Кинозал Blender","Открытый портал RMP · MSX JSON") { portal("",0) }
    feed.row("Добавить портал","HTTPS · JSON") {
        ask("Адрес портала","https://…") { raw->
            val url=RouteManager.publicUrl(raw)
            if(url==null) toast("Проверьте URL")
            else { rmp.remember("portals",Media(Uri.parse(url).host.orEmpty(),url)); redraw() }
        }
    }
    rmp.list("portals").forEach { p->
        feed.row(p.title) { choose(p.title,listOf("Открыть","Удалить из списка")) {
            if(it==0) portal(p.url,0) else { rmp.remember("portals",p,true); redraw() }
        } }
    }
}
fun MainActivity.portal(url:String,depth:Int):Unit=page("Портал") {
    if(depth>12) { feed.note("Слишком много вложенных страниц"); return@page }
    load({
        val data=if(url.isBlank()) assets.open("cinema.json").bufferedReader().use { it.readText() }
            else rmp.net.text(Kind.PORTAL,url)
        PortalEngine.parse(data)
    }) { items->
        if(items.isEmpty()) feed.note("В этом документе нет поддерживаемых действий")
        items.forEach { m->feed.row(m.title,m.info,Tile.ROW,m.image) {
            if(m.kind=="portal") portal(m.url,depth+1) else detail(m)
        } }
    }
}

fun MainActivity.torrentMenu() {
    if(android.os.Build.VERSION.SDK_INT<28) {
        feed.note("На этом устройстве BitTorrent недоступен. Для встроенного движка требуется Android 9. Фильмы ниже доступны напрямую.")
        posters(Premiere.films)
        return
    }
    feed.note("BitTorrent передаёт части файлов другим участникам и раскрывает ваш IP. Используйте разрешённые раздачи.")
    feed.row("Ввести magnet-ссылку"){ ask("Magnet","magnet:?xt=urn:btih:…") { torrentConsent(it) } }
    feed.row("Открыть .torrent"){ pick("torrent") }
    feed.row("Загрузки",TransferService.progress){ go(Section.DOWNLOADS) }
    feed.heading("Открытые фильмы")
    Premiere.films.forEach { m->feed.row(m.title,m.info,Tile.ROW,m.image){ torrentConsent(m.torrent) } }
}

fun MainActivity.torrentConsent(url:String,local:ByteArray?=null) {
    if(android.os.Build.VERSION.SDK_INT<28) {
        toast("Для BitTorrent нужен Android 9 или новее. Доступно прямое воспроизведение.")
        return
    }
    AlertDialog.Builder(this).setTitle("Подключиться к BitTorrent?")
        .setMessage("Участники увидят ваш IP. Во время загрузки RMP раздаёт полученные части. VPN каталога на это не влияет.")
        .setPositiveButton("Продолжить"){_,_->page("Выбор файла") {
            feed.note("Загрузка начнётся после выбора файла. Для просмотра откройте активную загрузку.")
            load({
                val data=local?:if(url.startsWith("magnet:")) rmp.torrents.metadata(url) else rmp.net.bytes(url,4_000_000)
                rmp.torrents.inspect(data)
            }) { (hash,choices)->
                choices.forEach { file->
                    feed.row(file.title,"${file.bytes/1048576} МБ · Скачать") {
                        enqueue(Media(file.title,"torrent://$hash/${file.index}",kind="torrent",id=file.index.toString(),torrent=hash))
                    }
                }
            }
        } }.setNegativeButton("Отмена",null).show()
}
fun MainActivity.enqueue(item:Media) {
    if(item.kind=="torrent" && android.os.Build.VERSION.SDK_INT<28) { toast("Для BitTorrent нужен Android 9"); return }
    if(TransferService.current!=null) { toast("Сначала приостановите текущую загрузку"); return }
    notifications()
    TransferService.enqueue(this,item)
    go(Section.DOWNLOADS)
}
fun MainActivity.downloads() {
    val current=TransferService.current
    val stream=rmp.torrents.active
    val screen=feed
    feed.row("Обновить",TransferService.progress){ redraw() }
    fun refresh() {
        screen.view.postDelayed({
            if(feed===screen && !isDestroyed && !isFinishing) {
                if(current!=TransferService.current || stream!==rmp.torrents.active) redraw()
                else {
                    if(screen.data.first().hint!=TransferService.progress) {
                        screen.data[0]=screen.data.first().copy(hint=TransferService.progress)
                        screen.notifyItemChanged(0)
                    }
                    refresh()
                }
            }
        },1400)
    }
    refresh()
    if(current!=null) {
        if(stream!=null && stream.media==current)
            feed.row("Смотреть во время загрузки",current.title,Tile.PRIMARY){ play(current) }
        feed.row("Приостановить",current.title){ stopService(Intent(this,TransferService::class.java)); toast("Загрузка приостановлена") }
    }
    rmp.list("jobs").filter { it!=current }.forEach { m->
        feed.row(m.title,"На паузе") {
            choose(m.title,listOf("Возобновить","Отменить и удалить частичный файл")) {
                if(it==0) enqueue(m) else {
                    if(m.kind!="torrent") File(downloadFile(m).path+".part").delete()
                    else {
                        val hash=m.torrent
                        if(hash.matches(Regex("[a-fA-F0-9]{40}"))) {
                            val root=File(filesDir,"torrents/$hash")
                            runCatching {
                                val ti=org.libtorrent4j.TorrentInfo(File(filesDir,"torrents/$hash.torrent"))
                                childFile(root,ti.files().filePath(m.id.toInt())).delete()
                            }
                        }
                    }
                    rmp.remember("jobs",m,true); redraw()
                }
            }
        }
    }
    feed.heading("На устройстве")
    val saved=rmp.list("offline")
    if(saved.isEmpty()) feed.note("Завершённых загрузок пока нет")
    saved.forEach { m-> feed.row(m.title,"Доступно офлайн",Tile.ROW,m.image) {
        choose(m.title,listOf("Смотреть","Удалить с устройства")) {
            if(it==0) play(m) else {
                val file=Uri.parse(m.url).toFile().canonicalFile
                if(file.path.startsWith(filesDir.canonicalPath+File.separator) && (!file.exists() || file.delete())) {
                    listOf("offline","history","fav").forEach { name->rmp.remember(name,m,true) }
                    redraw()
                } else toast("Удаление не удалось")
            }
        }
    } }
}

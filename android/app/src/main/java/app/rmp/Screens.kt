package app.rmp

import android.content.Intent
import android.net.Uri
import app.rmp.Section.*
import kotlinx.coroutines.*
import java.io.File

fun MainActivity.section(s:Section) {
    when(s) {
        HOME-> {
            val films=Premiere.films
            val resume=rmp.list("history").filter { rmp.position(it)>0 }
            val hero=resume.firstOrNull { it.image.isNotEmpty() }?:films[0]
            feed.row(hero.title,if(hero in resume) "▶   Продолжить просмотр" else "▶   Смотреть   ·   ${hero.info}",Tile.HERO,hero.image) { detail(hero) }
            feed.heading("Кино от Blender")
            posters(films)
            feed.row("Канал Blender Studio","Фильмы и съёмки · оригинальная версия"){ studio() }
            feed.heading("Обзор")
            listOf(MOVIES,SERIES,CARTOONS,ANIME,TV,RADIO,LOCAL,DOWNLOADS,RANDOM).forEach { dest->
                feed.row(dest.label){ go(dest) }
            }
            load({ rmp.catalog.discover(false,Filter()) },{ e->
                feed.row("VPN  ·  Каталог TMDb",e.explain()){ vpn() }
            }) { movies -> feed.heading("Популярное"); posters(movies) }
            checkUpdate(false)
        }
        MOVIES,SERIES,ANIME,CARTOONS->browse(s)
        SEARCH,AI-> {
            val ai=s==AI
            feed.row(if(ai) "Описать сюжет или настроение" else "Найти фильм или сериал",
                if(ai) "Запрос получит OpenRouter · бесплатные модели" else "RMP  ·  TMDb  ·  TVmaze",Tile.PRIMARY) {
                ask(s.label,if(ai) "Лёгкая комедия о космосе" else "Название") { if(it.isNotBlank()) search(it,ai) }
            }
            if(!ai) feed.row("Голосовой поиск"){ voice() }
            if(ai) feed.row("Подключение ИИ","Ключ OpenRouter и маршрутизация") { vpn() }
            else feed.row("ИИ-поиск","Подбор по описанию") { go(AI) }
            feed.heading("В кинозале")
            posters(Premiere.films)
        }
        TV,RADIO->channels(s==RADIO)
        TORRENTS->torrentMenu()
        DOWNLOADS->downloads()
        LOCAL-> {
            feed.row("Открыть видео или аудио","Внутренняя память, SD или USB"){ pick("video") }
            feed.row("Выбрать папку"){ pick("folder") }
            rmp.secret("folder").takeIf { it.isNotEmpty() }?.let { feed.row("Последняя медиатека"){ library(Uri.parse(it)) } }
        }
        NETWORK-> {
            if(rmp.value("dav").isNotEmpty()) {
                feed.row("Медиатека WebDAV"){ dav(rmp.secret("dav")) }
                feed.row("Забыть сервер"){ rmp.protect("davAuth",""); rmp.protect("dav",""); redraw() }
            }
            feed.row("Подключить WebDAV","HTTPS · локальная сеть или интернет"){ configureDav() }
            feed.row("Воспроизвести по ссылке","HTTPS · HLS, DASH, MP4, MKV, аудио"){ enterStream() }
            feed.row("Добавить сетевой плейлист"){ playlist(false) }
            feed.row("Медиапорталы"){ go(PORTALS) }
        }
        PORTALS->portals()
        FAV,HISTORY,CONTINUE-> {
            val list=if(s==FAV) rmp.list("fav") else rmp.list("history").filter { s==HISTORY || rmp.position(it)>0 }
            if(list.isEmpty()) feed.note("Здесь пока пусто")
            else list.forEach { m->feed.row(m.title,m.info,Tile.ROW,m.image){ detail(m) } }
        }
        RANDOM-> {
            val list=(Premiere.films+rmp.list("fav")+rmp.list("offline")).distinctBy { it.key }
            val movie=list.random()
            feed.row(movie.title,movie.info,Tile.HERO,movie.image){ detail(movie) }
            feed.row("Выбрать ещё раз"){ redraw() }
        }
        WALL-> {
            val fav=rmp.list("fav")
            val history=rmp.list("history")
            feed.heading("${fav.size} в избранном   ·   ${history.size} в истории")
            feed.row("Продолжить просмотр"){ go(CONTINUE) }
            feed.heading("Моя коллекция")
            posters((fav+history).distinctBy { it.key })
        }
        SETTINGS->settings()
        MENU->menu(false)
    }
}

fun MainActivity.studio()=page("Blender Studio") {
    load({ Blender(rmp).list() }) { films->
        if(films.isEmpty()) feed.note("Нет доступных выпусков")
        posters(films)
    }
}

fun MainActivity.menu(edit:Boolean) {
    val hidden=rmp.value("hidden").split(',').toMutableSet()
    val order=rmp.value("order").split(',')
    val sections=Section.entries.filter { it!=MENU }.sortedBy { order.indexOf(it.name).let { i->if(i<0) 100 else i } }.toMutableList()
    sections.forEachIndexed { index,s->
        val show=s.name !in hidden
        if(edit) feed.row(s.label,if(show)"Показан" else "Скрыт"){
            choose(s.label,listOf("Выше","Ниже",if(show)"Скрыть" else "Показать")) { action->
                if(action<2) {
                    sections.removeAt(index)
                    sections.add((index+if(action==0)-1 else 1).coerceIn(0,sections.size),s)
                    rmp.set("order",sections.joinToString(","){ it.name })
                } else {
                    if(show) hidden.add(s.name) else hidden.remove(s.name)
                    rmp.set("hidden",hidden.joinToString(","))
                }
                redraw()
            }
        } else if(show) feed.row(s.label){ go(s) }
    }
    if(!edit) feed.row("Изменить меню",style=Tile.PRIMARY){ page("Порядок и видимость"){ menu(true) } }
}

fun MainActivity.posters(items:List<Media>) {
    feed.append(items.map { m->Row(m.title,m.info,Tile.POSTER,m.image) { detail(m) } })
}

fun MainActivity.browse(section:Section,p:Int=1) {
    val tv=section==SERIES || section==ANIME
    val filters=when(section) {
        ANIME->filter.copy(genre="16",country="JP")
        CARTOONS->filter.copy(genre="16")
        else->filter
    }
    feed.row("Фильтры и сортировка","Жанр, страна, год, рейтинг"){ filterMenu() }
    if(p==1 && !tv && filter==Filter()) feed.row("Blender Studio","Все открытые фильмы"){ studio() }
    if(p==1 && !tv && filter==Filter()) posters(Premiere.films.filter { section!=CARTOONS || it.title!="Слёзы стали" })
    fun next()=feed.row("Дальше  ·  ${p+1}"){ page(section.label){ browse(section,p+1) } }
    load({ rmp.catalog.discover(tv,filters,p) },{ error->
        feed.row("Каталог TMDb  ·  VPN",error.explain()){ vpn() }
        if(section==SERIES && filter==Filter()) load({ rmp.catalog.maze(page=p-1) }) {
            feed.heading("TVmaze   ·   Сериалы")
            posters(it)
            if(it.isNotEmpty()) next()
        }
    }) {
        if(it.isEmpty()) feed.note("Нет совпадений")
        posters(it)
        if(it.isNotEmpty()) next()
    }
}

fun MainActivity.filterMenu() {
    choose("Фильтры",listOf("Жанр","Страна · ${filter.country}","Исключить · ${filter.exclude}",
        "Год · ${filter.year}","Рейтинг от ${filter.rating}","Сортировка","Сбросить")) { choice->
        fun set(f:Filter){ filter=f; redraw() }
        when(choice) {
            0->choose("Жанр",listOf("Все","Боевик","Мультфильм","Комедия","Драма","Ужасы","Фантастика","Документальный")){
                set(filter.copy(genre=listOf("","28","16","35","18","27","878","99")[it]))
            }
            1->ask("Страна","UA, US или JP",filter.country){ set(filter.copy(country=it.uppercase())) }
            2->ask("Исключить страны","US,GB",filter.exclude){ set(filter.copy(exclude=it.replace(" ","").uppercase())) }
            3->ask("Год","2024",filter.year){ set(filter.copy(year=it)) }
            4->ask("Рейтинг","0–10",filter.rating){ set(filter.copy(rating=it)) }
            5->choose("Сортировка",listOf("Популярное","Рейтинг","Сначала новые","Сначала старые")){
                set(filter.copy(sort=listOf("popularity.desc","vote_average.desc","release_date.desc","release_date.asc")[it]))
            }
            else->set(Filter())
        }
    }
}

fun MainActivity.search(q:String,ai:Boolean=false):Unit=page(q) {
    if(ai) {
        feed.note("Подбираем фильм…")
        load({ rmp.catalog.ai(q) },{ feed.row("Настроить ИИ",it.explain()){ vpn() } }) { search(it) }
    } else {
        val local=(Premiere.films+rmp.list("history")+rmp.list("fav")).filter {
            (it.title+" "+it.desc).contains(q,true)
        }.distinctBy { it.key }
        posters(local)
        load({ Blender(rmp).list().filter { it.title.contains(q,true) } },{}) { posters(it) }
        load({ coroutineScope {
            listOf(false,true).map { tv->async { rmp.catalog.discover(tv,filter,search=q) } }.awaitAll().flatten()
        } },{ feed.row("TMDb  ·  VPN",it.explain()){ vpn() } }) { results->
            feed.heading("TMDb  ·  ${results.size}")
            posters(results)
        }
        load({ rmp.catalog.maze(q) }) { feed.heading("Сериалы TVmaze  ·  ${it.size}"); posters(it) }
    }
}

fun MainActivity.detail(m:Media)=page(m.title) {
    if(m.image.isNotBlank()) feed.row(m.title,m.info,Tile.HERO,m.image)
    if(m.kind=="blender" || m.kind=="blenderFile") {
        val placeholder=feed.itemCount
        feed.note("Проверяем версии фильма…")
        load({ SourceManager(listOf(Blender(rmp))).find(m) }) { options->
            feed.data.removeAt(placeholder)
            feed.notifyItemRemoved(placeholder)
            if(options.isEmpty()) feed.note("У студии нет доступных потоков. Повторите позже.")
            else {
                val primary=options.first()
                val actions=mutableListOf(Row("▶   Смотреть",primary.label,Tile.PRIMARY){ play(primary.media) })
                if(options.size>1) actions.add(Row("Выбрать качество") {
                    choose(m.title,options.map { it.label }){ index->play(options[index].media) }
                })
                val downloads=options.filter { it.media.kind=="blenderFile" }
                if(downloads.isNotEmpty()) actions.add(Row("Скачать") {
                    choose("Качество",downloads.map { it.label }) { index->enqueue(downloads[index].media) }
                })
                feed.data.addAll(placeholder,actions)
                feed.notifyItemRangeInserted(placeholder,actions.size)
            }
        }
    } else if(m.url.isNotBlank()) {
        val pos=rmp.position(m)
        feed.row(if(pos>0) "▶   Продолжить с ${pos/60000} мин" else "▶   Смотреть",m.info,Tile.PRIMARY) { play(m) }
        if(pos>0) feed.row("С начала") { rmp.prefs.edit().remove("pos."+m.key).apply(); play(m) }
        if(m in Premiere.films) {
            if(android.os.Build.VERSION.SDK_INT>=28) feed.row("Выбрать источник","Онлайн или BitTorrent") {
                load({ SourceManager(listOf(
                    Adapter { listOf(Source("Онлайн · "+it.url.substringAfterLast('.').uppercase(),it)) },
                    Adapter { listOf(Source("BitTorrent · выбор файла",it.copy(url=""))) }
                )).find(m) }) { options->
                    choose("Источники",options.map { it.label }) {
                        if(options[it].media.url.isBlank()) torrentConsent(m.torrent) else play(m)
                    }
                }
            }
            feed.row("Скачать","Смотреть без интернета"){ enqueue(m) }
        }
    } else {
        feed.row("Найти в медиатеке","Локальные файлы и загрузки"){ go(LOCAL) }
        feed.row("Открыть свою ссылку","Поток HTTPS для этого названия"){ enterStream(m) }
        if(m.kind=="series" || m.kind=="movie") feed.row("Проверить источники RMP","Получить список плееров по ID без запуска видео") {
            load({
                val type=if(m.kind=="series") "tv" else "movie"
                val ids=rmp.catalog.tmdb("$type/${m.id}/external_ids")
                val url=RmpPlayers.request(m.title,m.id,ids.str("imdb_id"))
                RmpPlayers.parse(rmp.net.text(Kind.METADATA,url),rmp.value("preferred"))
            },{ toast(it.explain()) }) { players->
                if(players.isEmpty()) toast("Плееры не найдены")
                else choose("Приоритет веб-плееров · совместимость не проверена",players.map { it.first }) {
                    rmp.set("preferred",players[it].first)
                }
            }
        }
    }
    val favorite=rmp.list("fav").any { it.key==m.key }
    feed.row(if(favorite) "★   Убрать из избранного" else "☆   В избранное") {
        rmp.remember("fav",m,favorite)
        redraw()
    }
    fun description(movie:Media) {
        if(movie.trailer.isNotBlank()) feed.row("Трейлер") {
            if(movie.trailer.startsWith("https://www.youtube.com/"))
                runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(movie.trailer))) }.onFailure { toast("Нет обработчика YouTube") }
            else play(Media("Трейлер · "+movie.title,movie.trailer))
        }
        if(movie.desc.isNotBlank()) feed.note(movie.desc)
    }
    if(m.kind in listOf("series","movie")) load({ rmp.catalog.details(m) },{ description(m) }) { description(it) }
    else description(m)
}

fun MainActivity.enterStream(m:Media?=null)=ask("Ссылка на видео или аудио","https://…") { raw->
    val url=RouteManager.publicUrl(raw)
    if(url==null) toast("Нужна публичная HTTPS-ссылка")
    else play(m?.copy(url=url,kind="video")?:Media(Uri.parse(url).lastPathSegment?:"Поток",url))
}

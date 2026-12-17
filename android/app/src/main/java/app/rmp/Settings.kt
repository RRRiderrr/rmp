package app.rmp

import android.app.AlertDialog
import android.content.*
import android.graphics.Color
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.os.Build
import android.widget.*
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

fun MainActivity.settings() {
    val app=rmp
    fun toggle(label:String,key:String) {
        val value=app.prefs.getBoolean(key,false)
        feed.row(label,if(value)"Да" else "Нет"){ app.prefs.edit().putBoolean(key,!value).apply(); redraw() }
    }
    fun option(label:String,key:String,values:List<String>,default:String) {
        feed.row(label,app.value(key,default)){
            choose(label,values){ app.set(key,values[it]); redraw() }
        }
    }
    feed.heading("Интерфейс")
    feed.row("Устройство",if(d.tv)"Телевизор" else "Смартфон / планшет") {
        choose("Режим",listOf("Смартфон / планшет","Телевизор")) {
            app.prefs.edit().putBoolean("tv",it==1).apply()
            go(Section.HOME)
        }
    }
    toggle("Светлая тема","light")
    feed.row("Палитра","Цвет акцента") {
        ask("Цвет акцента","#74AEFF",app.value("accent")) {
            if(it.isBlank()) app.prefs.edit().remove("accent").apply()
            else if(it.matches(Regex("#[0-9a-fA-F]{6}"))) app.set("accent",it)
            else toast("Введите # и шесть цифр HEX")
            redraw()
        }
    }
    feed.row("Порядок разделов"){ page("Разделы"){ menu(true) } }
    feed.row("Производительность",app.profile.label) {
        choose("Профиль",listOf("Автоматически")+Profile.entries.map { it.label }) { n->
            if(n==0) app.prefs.edit().remove("profile").apply() else app.set("profile",Profile.entries[n-1].name)
            redraw()
        }
    }
    feed.heading("Сеть и плеер")
    feed.row("VPN",app.mode.label()){ vpn() }
    option("Высота видео, до", "height",listOf("Авто","480","720","1080","2160"),"Авто")
    option("Язык аудио","lang",listOf("ru","uk","en","de","fr","ja"),"ru")
    option("Размер субтитров, %","subsize",listOf("3","4","5","6","7","8"),"5")
    feed.heading("Загрузки")
    toggle("Только через Wi-Fi","wifi")
    toggle("Только при зарядке","charge")
    option("BitTorrent · отдача, КБ/с","up",listOf("8","32","64","256","1024"),"64")
    option("BitTorrent · приём, КБ/с · 0 без лимита","down",listOf("0","128","512","1024","4096"),"0")
    feed.heading("Приложение")
    feed.row("Обновления","RMP ${BuildConfig.VERSION_NAME}  ·  GitHub Releases"){ checkUpdate(true) }
    feed.row("Диагностика"){ diagnostics() }
    feed.row("Удалить историю и позиции просмотра") {
        choose("Подтвердите удаление",listOf("Очистить историю")) {
            app.clear("history")
            val edit=app.prefs.edit()
            app.prefs.all.keys.filter { key->key.startsWith("pos.") }.forEach { key->edit.remove(key) }
            edit.apply(); toast("История очищена")
        }
    }
    feed.note("Blender Foundation · CC BY · WebTorrent\nTVmaze · CC BY-SA\nThis product uses the TMDB API but is not endorsed or certified by TMDB.")
}
fun Route.label()=when(this){ Route.AUTO->"Автоматически"; Route.ON->"Включён"; Route.OFF->"Выключен" }
fun MainActivity.vpn()=page("VPN") {
    val app=rmp
    feed.note("Меняет маршрут запросов TMDb, его изображений и ИИ. Не скрывает IP при просмотре и раздаче. На другие приложения не влияет.")
    feed.row("VPN",app.mode.label(),Tile.PRIMARY) {
        choose("Режим",Route.entries.map { it.label() }) { n->
            app.set("mode",Route.entries[n].name)
            redraw()
            if(app.mode==Route.ON && app.profile.ordinal>1) {
                val frame=FrameLayout(this)
                for((i,id) in listOf(R.drawable.rkn,R.drawable.hand,R.drawable.hand).withIndex()) {
                    val v=ImageView(this).apply { setImageResource(id) }
                    frame.addView(v,FrameLayout.LayoutParams(dp(112),dp(112),android.view.Gravity.CENTER))
                    if(i>0) {
                        val sign=if(i==1) -1f else 1f
                        v.scaleX=-sign; v.translationX=dp(155)*sign
                        v.animate().translationX(dp(49)*sign).setDuration(380).start()
                    }
                }
                val dialog=AlertDialog.Builder(this).setView(frame).show()
                frame.postDelayed({ if(!isDestroyed) dialog.dismiss() },850)
            }
        }
    }
    feed.note("Последний запрос · ${app.net.state}\nWorker · ${app.net.workerStatus}")
    for(mode in listOf(Route.OFF,Route.ON)) feed.row(if(mode==Route.OFF)"Проверить TMDb напрямую" else "Проверить TMDb через Worker") {
        load({ app.catalog.tmdb("configuration",mode,true) },{ toast(it.explain()); redraw() }) { toast("Доступно"); redraw() }
    }
    feed.row("Статус Worker"){ load({ app.net.text(Kind.HEALTH,refresh=true) },{ redraw() }) { redraw() } }
    feed.heading("Ключи API")
    feed.note("Для прямого доступа нужен свой ключ. В автоматическом режиме без ключа используется конфигурация Worker. Пустой ввод удаляет сохранённый ключ.")
    for((name,key) in listOf("TMDb v3" to "tmdb","OpenRouter" to "router")) {
        feed.row(name,if(app.value(key).isEmpty())"Не задан" else "Сохранён в зашифрованном виде"){
            ask(name,secure=true){ value->
                load({ app.protect(key,value) }) { redraw() }
            }
        }
    }
}

fun MainActivity.diagnostics()=page("Диагностика") {
    load({
        val formats=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
            .flatMap { it.supportedTypes.toList() }.distinct().sorted()
        val online=getSystemService(ConnectivityManager::class.java).activeNetwork!=null
        val mb=cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }/1048576
        listOf("RMP ${BuildConfig.VERSION_NAME}  ·  Android ${Build.VERSION.RELEASE}",
            "${Build.MODEL}  ·  ${Build.SUPPORTED_ABIS.joinToString()}",
            "ОЗУ ${rmp.ram} МБ  ·  ${rmp.profile.label}  ·  кэш $mb МБ",
            "Сеть ${if(online)"активна" else "отключена"}  ·  VPN ${rmp.mode.label()}",
            rmp.net.state,"Worker · ${rmp.net.workerStatus}","BitTorrent · ${rmp.torrents.status}",
            "До готовности плеера, мс · ${rmp.value("startup","—")}","Пропущенные кадры · ${rmp.value("dropped","—")}",
            "Ошибка плеера · ${rmp.value("playError","—")}","Декодеры\n"+formats.joinToString()).joinToString("\n\n")
    }) { report->
        feed.row("Скопировать отчёт") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("RMP",report))
            toast("Скопировано")
        }
        feed.note(report)
    }
}

private const val releases="https://api.github.com/repos/RRRiderrr/rmp/releases"
fun MainActivity.checkUpdate(manual:Boolean) {
    val now=System.currentTimeMillis()
    if(!manual && now-rmp.prefs.getLong("checked",0)<86400000L) return
    load({
        val versions=org.json.JSONArray(rmp.net.text(Kind.UPDATE,releases,refresh=manual)).objects()
        rmp.prefs.edit().putLong("checked",now).apply()
        versions.firstOrNull { !it.optBoolean("prerelease") && !it.optBoolean("draft") &&
            it.str("tag_name").matches(Regex("android-v[0-9]+[.][0-9]+[.][0-9]+")) }
    },{ if(manual) toast(it.explain()) }) { release->
        val tag=release?.str("tag_name")
        if(tag==null || !newer(tag.removePrefix("android-v"),BuildConfig.VERSION_NAME)) {
            if(manual) toast("Новых стабильных версий нет")
        } else AlertDialog.Builder(this).setTitle("Обновление $tag").setMessage(release.str("body").take(1500))
            .setNegativeButton("Позже",null).setPositiveButton("Скачать"){_,_->update(tag)}.show()
    }
}
fun newer(version:String,old:String):Boolean {
    val a=version.split('.').map { it.toIntOrNull()?:return false }
    val b=old.split('.').map { it.toIntOrNull()?:return false }
    if(a.size!=3 || b.size!=3) return false
    return (0..2).firstOrNull { a[it]!=b[it] }?.let { a[it]>b[it] }?:false
}
@Suppress("DEPRECATION")
private fun MainActivity.update(tag:String)=page("Обновление") {
    val root="https://github.com/RRRiderrr/rmp/releases/download/$tag/RMP.apk"
    feed.note("Загрузка и проверка APK…")
    val screen=feed
    load({
        val digest=rmp.net.bytes("$root.sha256",512).decodeToString().trim().substringBefore(' ')
        require(digest.matches(Regex("[a-fA-F0-9]{64}")))
        val file=File(cacheDir,"updates/RMP.apk")
        file.parentFile!!.mkdirs()
        val hash=MessageDigest.getInstance("SHA-256")
        rmp.net.media.newCall(Request.Builder().url(root).build()).read { response->
            require(response.isSuccessful)
            val input=response.body!!.byteStream()
            val size=response.body!!.contentLength()
            require(size in 1..250_000_000)
            file.outputStream().use { out->
                val buf=ByteArray(65536)
                var sum=0L
                var step=0
                while(true) {
                    val n=input.read(buf)
                    if(n<0) break
                    sum+=n
                    require(sum<=size)
                    out.write(buf,0,n); hash.update(buf,0,n)
                    val progress=(sum*100/size).toInt()
                    if(progress>=step+5) {
                        step=progress
                        runOnUiThread {
                            if(feed===screen) { screen.data[0]=Row("Скачано $progress%",style=Tile.NOTE); screen.notifyItemChanged(0) }
                        }
                    }
                }
                require(sum==size)
            }
        }
        require(hash.digest().hex().equals(digest,true))
        val flags=android.content.pm.PackageManager.GET_SIGNATURES
        val old=packageManager.getPackageInfo(packageName,flags)
        val apk=requireNotNull(packageManager.getPackageArchiveInfo(file.path,flags))
        require(apk.packageName==packageName && apk.versionCode>old.versionCode && apk.versionName==tag.removePrefix("android-v"))
        require(!old.signatures.isNullOrEmpty() && old.signatures!!.toSet()==apk.signatures!!.toSet())
        FileProvider.getUriForFile(this,"$packageName.updates",file)
    }) { uri->
        feed.row("Установить","Контрольная сумма и подпись совпали"){
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { toast("Системный установщик недоступен") }
        }
    }
}

package app.rmp

import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.util.LinkedList

enum class Section(val label:String) {
    HOME("Главная"),MOVIES("Фильмы"),SERIES("Сериалы"),ANIME("Аниме"),CARTOONS("Мультфильмы"),
    TV("IP-телевидение"),RADIO("Радио"),SEARCH("Поиск"),AI("ИИ-поиск"),TORRENTS("Торренты"),
    DOWNLOADS("Загрузки"),LOCAL("Локальные файлы"),NETWORK("Сетевые медиатеки"),PORTALS("Медиапорталы"),
    FAV("Избранное"),CONTINUE("Продолжить просмотр"),HISTORY("История"),RANDOM("Кинорулетка"),
    WALL("Киностена"),SETTINGS("Настройки"),MENU("Все разделы")
}
class Page(val title:String,val section:Section?,val draw:MainActivity.()->Unit) {
    var focus=-1
    var scroll:Parcelable?=null
}
class MainActivity:ComponentActivity() {
    lateinit var d:Design
    lateinit var feed:Feed
    private val stack=LinkedList<Page>()
    private var work=Job()
    var filter=Filter()
    private var pickKind="video"
    private val picker=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) importFile(uri,pickKind)
    }
    private val folder=registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if(uri!=null) {
            runCatching { contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            rmp.protect("folder",uri.toString())
            library(uri)
        }
    }
    private val speech=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        it.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { q->search(q) }
    }
    private val notification=registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun notifications() {
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            notification.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    fun voice() {
        try { speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) }
        catch(_:Exception){ toast("Распознавание речи недоступно") }
    }
    fun pick(kind:String) {
        pickKind=kind
        runCatching {
            if(kind=="folder") folder.launch(null)
            else picker.launch(if(kind=="video") arrayOf("audio/*","video/*") else arrayOf("*/*"))
        }.onFailure { toast("Системный выбор файлов недоступен") }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window,false)
        onBackPressedDispatcher.addCallback(this,object:OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { back() }
        })
        if(!rmp.prefs.contains("tv")) welcome() else go(Section.HOME)
    }
    override fun onConfigurationChanged(newConfig:Configuration) {
        super.onConfigurationChanged(newConfig)
        if(stack.isEmpty()) welcome() else redraw()
    }
    override fun onDestroy() { work.cancel(); super.onDestroy() }
    override fun onResume() {
        super.onResume()
        if(refreshOnReturn && stack.isNotEmpty()) { refreshOnReturn=false; redraw() }
    }
    private var refreshOnReturn=false
    private fun content(root:View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { v,insets->
            val i=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left,i.top,i.right,i.bottom)
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }
    private fun welcome() {
        d=Design(this)
        val scroll=ScrollView(this).apply {
            isFillViewport=true
            background=shape(0xff10131a.toInt(),0xff19294c.toInt(),0xff34204f.toInt(),radius=0)
        }
        val col=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; pad(24) }
        scroll.addView(col)
        fun title(value:String,size:Int,color:Int) {
            col.addView(text(value,size,color,true).apply { gravity=Gravity.CENTER; pad(0,7) })
        }
        title("RMP",55,Color.WHITE)
        title("Где будем смотреть?",26,Color.WHITE)
        title("Режим можно изменить в настройках",15,0xffc2cbe1.toInt())
        var focus:View?=null
        for(tv in listOf(false,true)) {
            val recommended=rmp.recommendedTV==tv
            val name=if(tv) "Телевизор" else "Смартфон / планшет"
            val button=d.button(name+if(recommended) "   ·   Рекомендуем" else "",recommended) {
                rmp.prefs.edit().putBoolean("tv",tv).apply()
                go(Section.HOME)
            }
            col.addView(button,LinearLayout.LayoutParams(minOf(dp(420),resources.displayMetrics.widthPixels-dp(52)),dp(62))
                .apply { topMargin=dp(16) })
            if(recommended) focus=button
        }
        content(scroll)
        focus?.requestFocus()
    }
    private fun save() {
        val page=stack.peekLast()?:return
        page.scroll=feed.grid.onSaveInstanceState()
        feed.view.focusedChild?.let { page.focus=feed.view.getChildAdapterPosition(it) }
    }
    fun back() {
        if(stack.size<=1) { finish(); return }
        stack.removeLast()
        draw()
    }
    fun redraw() { save(); draw() }
    fun page(title:String,section:Section?=null,body:MainActivity.()->Unit) {
        save()
        if(section==Section.HOME) stack.clear()
        if(stack.size>=24) stack.removeAt(1)
        stack.add(Page(title,section,body))
        draw()
    }
    fun go(s:Section) {
        if(stack.lastOrNull()?.section==s) { redraw(); return }
        page(s.label,s) { section(s) }
    }
    private fun draw() {
        work.cancel()
        work=SupervisorJob(lifecycleScope.coroutineContext[Job])
        d=Design(this)
        feed=Feed(d)
        val here=stack.last()
        val root=LinearLayout(this).apply {
            setBackgroundColor(d.bg)
            orientation=if(d.tv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val nav=LinearLayout(this).apply {
            orientation=if(d.tv) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            setBackgroundColor(d.panel)
            pad(5)
        }
        val tabs=listOf(Section.HOME,Section.SEARCH,Section.TV,Section.FAV,Section.MENU)
        val icons=listOf(android.R.drawable.ic_menu_view,android.R.drawable.ic_menu_search,
            android.R.drawable.ic_media_play,android.R.drawable.btn_star_big_on,android.R.drawable.ic_menu_sort_by_size)
        if(d.tv) {
            nav.addView(d.brand().apply { gravity=Gravity.CENTER; pad(4,20) })
            root.addView(ScrollView(this).apply { addView(nav); setBackgroundColor(d.panel) },LinearLayout.LayoutParams(dp(147),-1))
        }
        (if(d.tv) tabs+Section.SETTINGS else tabs).forEachIndexed { i,s->
            val active=here.section==s
            val label=if(d.tv) s.label else listOf("Главная","Поиск","ТВ","Избранное","Меню")[i]
            val v=text(label,if(d.tv) 15 else 11,if(active) d.accent else d.soft,true)
            v.gravity=Gravity.CENTER
            if(!d.tv) {
                val icon=getDrawable(icons[i])!!.mutate()
                icon.setTint(if(active) d.accent else d.soft)
                icon.setBounds(0,0,dp(22),dp(22))
                v.setCompoundDrawables(null,icon,null,null)
                v.compoundDrawablePadding=dp(3)
            }
            d.focus(v,shape(if(active)d.pill else d.panel)) { go(s) }
            nav.addView(v,if(d.tv) LinearLayout.LayoutParams(-1,dp(51)).apply { bottomMargin=dp(5) }
                else LinearLayout.LayoutParams(0,dp(54),1f))
        }
        val head=LinearLayout(this).apply { pad(d.gap,7); gravity=Gravity.CENTER_VERTICAL }
        if(stack.size>1) head.addView(d.button("‹"){ back() }.apply { contentDescription="Назад"; textSize=24f; minWidth=dp(48) })
        else if(!d.tv) head.addView(d.brand())
        val label=if(stack.size==1 && !d.tv) "" else here.title
        head.addView(text(label,if(d.tv) 24 else 19,d.fg,true).apply {
            maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END; pad(10,0)
        },LinearLayout.LayoutParams(0,-2,1f))
        if(here.section!=Section.SETTINGS) head.addView(d.button(if(d.tv) "Меню" else "Настройки") {
            go(if(d.tv) Section.MENU else Section.SETTINGS)
        })
        body.addView(head)
        body.addView(feed.view,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(body,if(d.tv) LinearLayout.LayoutParams(0,-1,1f) else LinearLayout.LayoutParams(-1,0,1f))
        if(!d.tv) root.addView(nav)
        content(root)
        here.draw(this)
        restore(here)
    }
    private fun restore(page:Page) {
        val f=feed
        val target=page.focus
        if(target>=f.itemCount) return
        page.scroll?.let { f.grid.onRestoreInstanceState(it); page.scroll=null }
        if(d.tv || target>=0) {
            val index=if(target>=0) target else f.data.indexOfFirst { it.click!=null }
            if(index>=0) f.view.post { if(feed===f) f.grid.findViewByPosition(index)?.requestFocus() }
            page.focus=-1
        }
    }
    fun <T> load(block:suspend ()->T,fail:((Throwable)->Unit)?=null,done:(T)->Unit) {
        val page=stack.last()
        lifecycleScope.launch(work) {
            try {
                val result=withContext(Dispatchers.IO) { block() }
                ensureActive()
                done(result)
                if(page.focus>=0 || (d.tv && currentFocus==null)) restore(page)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { fail?.invoke(e)?:feed.note(e.explain()) }
            catch(e:LinkageError) { feed.note("Торрент-движок несовместим с устройством") }
        }
    }
    fun toast(line:String)=Toast.makeText(this,line,Toast.LENGTH_SHORT).show()
    fun choose(title:String,items:List<String>,action:(Int)->Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()){_,i->action(i)}
            .setNegativeButton("Отмена",null).show()
    }
    fun ask(title:String,hint:String="",initial:String="",secure:Boolean=false,action:(String)->Unit) {
        val input=EditText(this).apply {
            setSingleLine()
            this.hint=hint
            if(secure) inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(initial); setSelection(initial.length)
        }
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("Отмена",null)
            .setPositiveButton("Готово"){_,_-> action(input.text.toString().trim().take(4096)) }.create()
        dialog.show()
        input.requestFocus()
        input.setOnEditorActionListener { _,_,_->dialog.getButton(-1).performClick(); true }
    }
    fun play(item:Media,queue:List<Media> = emptyList()) {
        rmp.queue=queue
        refreshOnReturn=true
        startActivity(Intent(this,PlayerActivity::class.java).putExtra("item",item.json().toString()))
    }
}

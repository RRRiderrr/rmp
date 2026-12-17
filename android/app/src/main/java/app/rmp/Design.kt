package app.rmp

import android.content.Context
import android.graphics.*
import android.graphics.drawable.*
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.*
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlin.math.roundToInt

fun Context.dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
fun Context.text(value:String,size:Int,color:Int,bold:Boolean=false)=TextView(this).apply {
    text=value
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP,size.toFloat())
    typeface=Typeface.create(if(bold) "sans-serif-medium" else "sans-serif",Typeface.NORMAL)
    includeFontPadding=false
    gravity=Gravity.CENTER_VERTICAL
}
fun Context.shape(vararg colors:Int,radius:Int=16)=GradientDrawable(GradientDrawable.Orientation.TL_BR,
    if(colors.size==1) intArrayOf(colors[0],colors[0]) else colors).apply { cornerRadius=dp(radius).toFloat() }
fun View.pad(x:Int,y:Int=x)=setPadding(context.dp(x),context.dp(y),context.dp(x),context.dp(y))

class Design(val c:Context) {
    val app=c.rmp
    val tv=app.tv
    val light=app.prefs.getBoolean("light",false)
    val bg=Color.parseColor(if(light)"#F4F7FB" else "#10131A")
    val panel=Color.parseColor(if(light)"#FFFFFF" else "#1B202C")
    val fg=Color.parseColor(if(light)"#172033" else "#EDF3FF")
    val soft=Color.parseColor(if(light)"#536178" else "#ABB6CE")
    val accent=Color.parseColor(app.value("accent",if(light)"#336ABD" else "#74AEFF"))
    val pill=if(light) 0xffe7eefb.toInt() else 0xff242b3b.toInt()
    val wide=c.resources.configuration.screenWidthDp>=650
    val gap=if(tv) 24 else 15
    fun brand()=c.text("RMP",if(tv) 29 else 26,fg,true).apply {
        typeface=Typeface.DEFAULT_BOLD
        letterSpacing=-.04f
        val line=GradientDrawable().apply { setColor(accent); setSize(c.dp(42),c.dp(3)); cornerRadius=c.dp(2).toFloat() }
        setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,null,line)
        compoundDrawablePadding=-c.dp(2)
    }
    fun focus(v:View,normal:Drawable,onClick:()->Unit) {
        v.isFocusable=true
        v.isClickable=true
        val hot=c.shape(panel).apply { setStroke(c.dp(3),accent) }
        v.background=StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),hot)
            addState(intArrayOf(android.R.attr.state_focused),hot)
            addState(intArrayOf(),normal)
        }
        v.setOnClickListener { onClick() }
        v.setOnFocusChangeListener { view,focused->
            if(app.profile.ordinal>1) {
                val scale=if(focused && tv) 1.025f else 1f
                view.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
            }
        }
    }
    fun button(title:String,primary:Boolean=false,onClick:()->Unit):TextView {
        val v=c.text(title,if(tv) 16 else 14,if(primary) Color.WHITE else fg,true)
        v.gravity=Gravity.CENTER
        v.minHeight=c.dp(48)
        v.pad(14,8)
        val normal=if(primary) c.shape(0xff3668bb.toInt(),0xff7246c4.toInt()) else c.shape(pill)
        focus(v,normal,onClick)
        if(primary) v.setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused),intArrayOf(android.R.attr.state_pressed),intArrayOf()),
            intArrayOf(fg,fg,Color.WHITE)))
        return v
    }
}

enum class Tile { TITLE, NOTE, ACTION, PRIMARY, POSTER, HERO, ROW }
data class Row(val title:String,val hint:String="",val style:Tile=Tile.ACTION,val image:String="",
               val click:(()->Unit)?=null)

class Feed(private val design:Design):RecyclerView.Adapter<Feed.Holder>() {
    val data=mutableListOf<Row>()
    val c=design.c
    val columns=if(design.tv) (c.resources.configuration.screenWidthDp/168).coerceIn(3,7)
        else (c.resources.configuration.screenWidthDp/165).coerceIn(2,6)
    val grid=GridLayoutManager(c,columns).apply {
        spanSizeLookup=object:GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position:Int)=if(data.getOrNull(position)?.style==Tile.POSTER) 1 else columns
        }
    }
    val view=RecyclerView(c).apply {
        layoutManager=grid
        adapter=this@Feed
        itemAnimator=null
        clipToPadding=false
        setPadding(c.dp(design.gap-6),c.dp(6),c.dp(design.gap-6),c.dp(24))
        descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
    }
    inner class Holder(val frame:FrameLayout,val type:Tile):RecyclerView.ViewHolder(frame) {
        val hero=type==Tile.HERO
        val art=hero || type==Tile.POSTER
        val icon=ImageView(c)
        val title=c.text("",when(type) {
            Tile.HERO->if(design.tv) 36 else 29
            Tile.TITLE->if(design.tv) 25 else 21
            Tile.NOTE,Tile.POSTER -> 15
            else->if(design.tv) 18 else 16
        },if(hero) Color.WHITE else if(type==Tile.NOTE) design.soft else design.fg,type!=Tile.NOTE)
        val hint=c.text("",if(design.tv) 14 else 13,if(hero) 0xffe2eaff.toInt() else design.soft)
        val body=LinearLayout(c).apply { orientation=LinearLayout.VERTICAL }
        val thumb=ImageView(c)
        init {
            frame.layoutParams=RecyclerView.LayoutParams(-1,-2).apply {
                val v=c.dp(if(type==Tile.TITLE) 9 else 5)
                setMargins(c.dp(6),v,c.dp(6),v)
            }
            if(art) {
                frame.pad(3)
                val h=if(hero) { if(design.tv) 245 else if(design.wide) 250 else 232 }
                    else if(design.tv) 165 else 188
                icon.scaleType=ImageView.ScaleType.CENTER_CROP
                icon.background=c.shape(0xff293b58.toInt(),0xff433163.toInt())
                icon.clipToOutline=true
                frame.addView(icon,FrameLayout.LayoutParams(-1,c.dp(h)))
                if(hero) frame.addView(View(c).apply {
                    background=GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                        intArrayOf(0xfa101526.toInt(),0x9c12182c.toInt(),0x0010131a)).apply { cornerRadius=c.dp(16).toFloat() }
                },FrameLayout.LayoutParams(-1,c.dp(h)))
                if(!hero) {
                    title.maxLines=1
                    title.ellipsize=TextUtils.TruncateAt.END
                    hint.maxLines=1
                    hint.ellipsize=TextUtils.TruncateAt.END
                }
                body.pad(if(hero) 20 else 9,if(hero) 18 else 10)
                frame.addView(body,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply {
                    if(!hero) topMargin=c.dp(h)
                })
            } else {
                val horizontal=LinearLayout(c).apply { gravity=Gravity.CENTER_VERTICAL }
                horizontal.pad(if(type==Tile.NOTE || type==Tile.TITLE) 2 else 15,if(type==Tile.TITLE) 6 else 13)
                if(type==Tile.ROW) {
                    thumb.scaleType=ImageView.ScaleType.FIT_CENTER
                    horizontal.addView(thumb,LinearLayout.LayoutParams(c.dp(48),c.dp(42)).apply { marginEnd=c.dp(12) })
                }
                horizontal.addView(body,LinearLayout.LayoutParams(0,-2,1f))
                if(type!=Tile.NOTE && type!=Tile.TITLE) {
                    horizontal.minimumHeight=c.dp(54)
                    horizontal.addView(c.text("›",25,design.accent,true))
                }
                frame.addView(horizontal)
            }
            if(hero) body.addView(c.text("RMP    /    КИНОЗАЛ",12,0xffbbd7ff.toInt(),true).apply {
                letterSpacing=.12f; setPadding(0,0,0,c.dp(8))
            })
            body.addView(title)
            hint.setPadding(0,c.dp(5),0,0)
            body.addView(hint)
        }
        fun bind(row:Row) {
            title.text=row.title
            hint.text=row.hint
            hint.visibility=if(row.hint.isEmpty()) View.GONE else View.VISIBLE
            if(art) icon.load(row.image.ifBlank { null })
            if(type==Tile.ROW) {
                thumb.visibility=if(row.image.isEmpty()) View.GONE else View.VISIBLE
                thumb.load(row.image.ifBlank { null })
            }
            if(row.click!=null) {
                design.focus(frame,if(type==Tile.PRIMARY) c.shape(design.pill,design.panel) else c.shape(design.panel),row.click)
            }
            if(type==Tile.PRIMARY) title.setTextColor(design.accent)
        }
    }
    override fun getItemViewType(position:Int)=data[position].style.ordinal
    override fun getItemCount()=data.size
    override fun onCreateViewHolder(parent:ViewGroup,viewType:Int)=Holder(FrameLayout(c),Tile.entries[viewType])
    override fun onBindViewHolder(holder:Holder,position:Int)=holder.bind(data[position])
    fun append(rows:List<Row>) {
        val first=data.size
        data.addAll(rows)
        notifyItemRangeInserted(first,rows.size)
    }
    fun row(title:String,hint:String="",style:Tile=Tile.ACTION,image:String="",click:(()->Unit)?=null)=
        append(listOf(Row(title,hint,style,image,click)))
    fun note(text:String)=row(text,style=Tile.NOTE)
    fun heading(text:String)=row(text,style=Tile.TITLE)
}

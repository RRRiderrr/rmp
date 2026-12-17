package app.rmp

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import org.json.JSONArray
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Profile(val label:String,val height:Int,val connections:Int) {
    LEGACY("Legacy TV",720,16), PERFORMANCE("Performance",720,24),
    BALANCED("Balanced",1080,50), ULTRA("Ultra",2160,80)
}
val Context.rmp get() = applicationContext as Rmp

class Rmp:Application(),ImageLoaderFactory {
    var queue=listOf<Media>()
    val prefs by lazy { getSharedPreferences("rmp",MODE_PRIVATE) }
    val net by lazy { NetworkManager(cacheDir) }
    val catalog by lazy { Catalog(this) }
    val torrents by lazy { TorrentEngine(this) }
    val recommendedTV get() = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK)==Configuration.UI_MODE_TYPE_TELEVISION
    val tv get() = prefs.getBoolean("tv",recommendedTV)
    val ram by lazy {
        val info=ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem / (1024*1024)
    }
    fun value(name:String,default:String="")=prefs.getString(name,default)?:default
    fun set(name:String,value:String) = prefs.edit().putString(name,value).apply()
    val profile: Profile get() {
        val auto=when {
            tv && Build.VERSION.SDK_INT<=25 -> Profile.LEGACY
            ram<2300 || Runtime.getRuntime().availableProcessors()<=2 || Build.VERSION.SDK_INT<=25 -> Profile.PERFORMANCE
            ram>=5800 && Build.VERSION.SDK_INT>=30 -> Profile.ULTRA
            else -> Profile.BALANCED
        }
        return Profile.valueOf(value("profile",auto.name))
    }
    val mode get()=Route.valueOf(value("mode","AUTO"))
    override fun newImageLoader()=ImageLoader.Builder(this).okHttpClient(net.images).crossfade(profile.ordinal>1)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(if(profile.ordinal<2) .08 else .16).build() }.build()

    private val aes:SecretKey by lazy {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey("local",null) as? SecretKey ?: KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("local",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    fun protect(name:String,plain:String) {
        if(plain.isEmpty()) return set(name,"")
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE,aes)
        c.updateAAD(name.toByteArray())
        set(name,Base64.encodeToString(c.iv+c.doFinal(plain.toByteArray()),Base64.NO_WRAP))
    }
    fun secret(name:String):String {
        val data=value(name)
        if(data.isEmpty()) return ""
        val bytes=Base64.decode(data,Base64.NO_WRAP)
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,aes,GCMParameterSpec(128,bytes,0,12))
        c.updateAAD(name.toByteArray())
        return c.doFinal(bytes,12,bytes.size-12).decodeToString()
    }
    private val lists=mutableMapOf<String,List<Media>>()
    @Synchronized fun list(name:String)=lists.getOrPut(name) {
        runCatching { JSONArray(secret(name)).objects().map(Media::read) }.getOrDefault(emptyList())
    }
    @Synchronized fun remember(name:String,item:Media,remove:Boolean=false) {
        val updated=((if(remove) emptyList() else listOf(item))+list(name).filterNot { it.key==item.key }).take(200)
        protect(name,JSONArray(updated.map { it.json() }).toString())
        lists[name]=updated
    }
    @Synchronized fun clear(name:String) { lists.remove(name); set(name,"") }
    fun position(item:Media) = prefs.getLong("pos."+item.key,0)
}

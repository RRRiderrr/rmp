package app.rmp

import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.rmp
    @Test fun encryptedList() {
        val item=Media("Моя запись","https://example.org/hidden")
        app.remember("test",item)
        assertFalse(app.value("test").contains("hidden"))
        assertEquals(item,Media.read(org.json.JSONArray(app.secret("test")).getJSONObject(0)))
        app.clear("test")
        assertTrue(app.list("test").isEmpty())
    }
    @Test fun bothLayouts() {
        for(mode in listOf(false,true)) {
            app.prefs.edit().putBoolean("tv",mode).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen->
                screen.onActivity {
                    assertEquals(mode,it.d.tv)
                    assertTrue(it.feed.data.any { r->r.style==Tile.HERO })
                    it.go(Section.MENU)
                    assertTrue(it.feed.data.size>=20)
                    it.go(Section.SETTINGS)
                    assertTrue(it.feed.data.any { r->r.title=="VPN" })
                    it.back()
                    assertTrue(it.feed.data.any { r->r.title=="Торренты" })
                }
                screen.recreate()
                screen.onActivity { assertEquals(mode,it.d.tv) }
            }
        }
    }
    @Test @androidx.test.filters.SdkSuppress(minSdkVersion=28) fun nativeParser() {
        val info="d6:lengthi48e4:name8:test.mp412:piece lengthi16384e6:pieces20:01234567890123456789e"
        val result=app.torrents.inspect(("d4:info"+info+"e").toByteArray())
        assertEquals(48L,result.second.single().bytes)
        assertTrue(runCatching { app.torrents.inspect("invalid".toByteArray()) }.isFailure)
        File(app.filesDir,"torrents/${result.first}.torrent").delete()
    }
}

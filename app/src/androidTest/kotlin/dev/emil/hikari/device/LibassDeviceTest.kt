package dev.emil.hikari.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.emil.hikari.ui.player.LibassSupport
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssTexType
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs on the device without an account: native libass + dynamically linked FriBidi. */
@RunWith(AndroidJUnit4::class)
class LibassDeviceTest {
    @Test
    fun libassLoadsWithASeparateFribidiAndRendersTheDemoFile() {
        assertTrue("libasskt/libass/libfribidi must load", LibassSupport.available)
        // LGPL requirement: FriBidi is its own shared object in this process, not baked into libass.so
        val maps = File("/proc/self/maps").readText()
        assertTrue("libfribidi.so not mapped", maps.lines().any { it.endsWith("/libfribidi.so") })
        assertTrue("libass.so not mapped", maps.lines().any { it.endsWith("/libass.so") })

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = ctx.assets.open("subs/hikari_demo_de.ass").use { it.readBytes() }
        val ass = Ass()
        val track = ass.createTrack()
        track.readBuffer(bytes)
        assertTrue("events parsed", (track.getEvents()?.size ?: 0) >= 7)
        val render = ass.createRender()
        render.setStorageSize(1920, 1080)
        render.setFrameSize(1920, 1080)
        render.setTrack(track)

        val before = render.renderFrame(500, AssTexType.BITMAP_RGBA)
        assertTrue("nothing before the first line", before?.images.isNullOrEmpty())
        val during = render.renderFrame(2_500, AssTexType.BITMAP_RGBA)
        val images = during?.images.orEmpty()
        assertTrue("bottom line + sign at 2.5 s", images.isNotEmpty())
        assertTrue("glyph bitmaps have pixels", images.any { (it.bitmap?.width ?: it.w) > 0 && (it.bitmap?.height ?: it.h) > 0 })
        // the sign (\\an8) sits in the upper half, the dialogue in the lower half
        assertTrue("top sign rendered", images.any { it.y < 540 })
        assertTrue("bottom line rendered", images.any { it.y > 540 })
        android.util.Log.i("HikariBench", "libass ok: ${images.size} images at 2.5 s")
        render.release(); track.release(); ass.release()
    }
}

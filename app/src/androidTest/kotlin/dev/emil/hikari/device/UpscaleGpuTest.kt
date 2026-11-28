package dev.emil.hikari.device

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.emil.hikari.core.data.playback.UpscaleFilter
import dev.emil.hikari.ui.player.upscale.UpscaleController
import dev.emil.hikari.ui.player.upscale.UpscaleEffect
import dev.emil.hikari.ui.player.upscale.UpscaleShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compiles and runs every filter on the device GPU (no DRM, no account) and reports the draw time
 * per frame (incl. glFinish → upper bound). Output size as on the Pixel 11 Pro in landscape.
 */
@RunWith(AndroidJUnit4::class)
class UpscaleGpuTest {
    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var surface = EGL14.EGL_NO_SURFACE

    @Before
    fun egl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE),
            0, configs, 0, 1, IntArray(1), 0,
        )
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0)
        assertTrue(EGL14.eglMakeCurrent(display, surface, surface, context))
    }

    @After
    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }

    @Test
    fun everyFilterCompilesRunsAndReportsItsGpuTime() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val report = StringBuilder("filter;input;output;passes;ms_per_frame\n")
        for (filter in UpscaleFilter.entries) {
            for ((w, h) in listOf(854 to 480, 1280 to 720, 1920 to 1080)) {
                val controller = UpscaleController().also { it.timing = true }
                val program = UpscaleEffect(ctx, filter, 2856, 1280, controller).toGlShaderProgram(ctx, false) as UpscaleShaderProgram
                val input = testPattern(w, h)
                val size = program.configure(w, h)
                val stats0 = controller.stats.value
                assertNull("$filter ${w}x$h: ${stats0.error}", stats0.error)
                val (outTex, outFbo) = target(size.width, size.height)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
                GLES20.glViewport(0, 0, size.width, size.height)
                repeat(10) { program.drawFrame(input, 0) } // warm-up
                repeat(60) { i -> program.drawFrame(input, i * 41_708L) }
                val ms = controller.stats.value.gpuMs ?: -1f
                // the image must survive the filter (no black/NaN output)
                val px = ByteBuffer.allocateDirect(4 * 64).order(ByteOrder.nativeOrder())
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
                GLES20.glReadPixels(size.width / 2 - 4, size.height / 2 - 4, 8, 8, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
                val sum = (0 until 64).sumOf { (px.get(it * 4).toInt() and 0xff) + (px.get(it * 4 + 1).toInt() and 0xff) }
                assertTrue("$filter ${w}x$h: output is black", sum > 0)
                assertEquals("GL error", GLES20.GL_NO_ERROR, GLES20.glGetError())
                val line = "${filter.label};${w}x$h;${size.width}x${size.height};${controller.stats.value.passes};${"%.2f".format(ms)}"
                report.appendLine(line)
                android.util.Log.i("HikariBench", line)
                program.release()
                GLES20.glDeleteTextures(2, intArrayOf(input, outTex), 0)
                GLES20.glDeleteFramebuffers(1, intArrayOf(outFbo), 0)
            }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("HikariBench", report.toString()) })
    }

    /** Checkerboard + gradient + thin lines: edges for the upscalers to work on. */
    private fun testPattern(w: Int, h: Int): Int {
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        for (y in 0 until h) for (x in 0 until w) {
            val checker = if (((x / 16) + (y / 16)) % 2 == 0) 220 else 40
            val line = if (x % 37 == 0 || y % 29 == 0) 255 else 0
            buf.put(maxOf(checker, line).toByte()).put((x * 255 / w).toByte()).put((y * 255 / h).toByte()).put(255.toByte())
        }
        buf.position(0)
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        return ids[0]
    }

    private fun target(w: Int, h: Int): Pair<Int, Int> {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val tex = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glGenFramebuffers(1, ids, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, ids[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        return tex to ids[0]
    }
}

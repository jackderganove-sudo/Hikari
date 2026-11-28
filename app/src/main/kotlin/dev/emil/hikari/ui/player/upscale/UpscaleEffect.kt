package dev.emil.hikari.ui.player.upscale

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.emil.hikari.core.data.playback.UpscaleFilter
import dev.emil.hikari.core.data.playback.UpscalePolicy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Numbers for the debug overlay / measurement report (never URLs or tokens). */
data class UpscaleStats(
    val filter: String = "–",
    val inputW: Int = 0,
    val inputH: Int = 0,
    val outputW: Int = 0,
    val outputH: Int = 0,
    val passes: Int = 0,
    /** Average draw time incl. glFinish over the last frames (upper bound of the GPU time). */
    val gpuMs: Float? = null,
    val halfFloat: Boolean = true,
    val error: String? = null,
)

/** Shared between the player (UI thread) and the GL thread of Media3's frame processor. */
class UpscaleController {
    /** Hold-to-compare: render the plain bilinear image instead of the filter. */
    @Volatile var bypass: Boolean = false
    /** Measure draw time (adds a glFinish per frame – only for the debug overlay / measurement). */
    @Volatile var timing: Boolean = false
    /** RCAS constant (linear, see [UpscalePolicy.rcasConstant]). */
    @Volatile var sharpness: Float = UpscalePolicy.rcasConstant(0.2f)

    private val _stats = MutableStateFlow(UpscaleStats())
    val stats: StateFlow<UpscaleStats> = _stats.asStateFlow()
    internal fun publish(transform: (UpscaleStats) -> UpscaleStats) { _stats.value = transform(_stats.value) }
}

/**
 * Upscaling effect for Media3's video pipeline. Only usable with Widevine L3 – the frames of a
 * secure (L1) decoder are not readable by GL.
 */
@OptIn(UnstableApi::class)
class UpscaleEffect(
    private val context: Context,
    val filter: UpscaleFilter,
    private val displayW: Int,
    private val displayH: Int,
    private val controller: UpscaleController,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        val asset = when (filter) {
            UpscaleFilter.Anime4KFast -> "shaders/anime4k/Anime4K_Upscale_CNN_x2_S.glsl"
            UpscaleFilter.Anime4KQuality -> "shaders/anime4k/Anime4K_Upscale_CNN_x2_M.glsl"
            UpscaleFilter.Fsr -> "shaders/fsr/FSR1_EASU_RCAS.glsl"
        }
        val text = this.context.assets.open(asset).bufferedReader().use { it.readText() }
        return UpscaleShaderProgram(MpvHookShader.parse(text), filter.label, displayW, displayH, controller)
    }
}

@OptIn(UnstableApi::class)
internal class UpscaleShaderProgram(
    private val passes: List<HookPass>,
    private val label: String,
    private val displayW: Int,
    private val displayH: Int,
    private val controller: UpscaleController,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents = */ false, /* texturePoolCapacity = */ 1) {

    private class Target(val tex: Int, val fbo: Int, val w: Int, val h: Int)
    private class Compiled(val plan: PassPlan, val program: Int, val target: Target)

    private var compiled: List<Compiled> = emptyList()
    private var present = 0
    private var quad = 0
    private var inputW = 0
    private var inputH = 0
    private var outW = 0
    private var outH = 0
    private val samples = ArrayDeque<Float>()

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        releaseGl()
        inputW = inputWidth; inputH = inputHeight
        val (tw, th) = UpscalePolicy.targetSize(inputWidth, inputHeight, displayW, displayH)
        val halfFloat = supportsHalfFloatTargets()
        try {
            val (plans, size) = PassPlanner.plan(passes, inputWidth, inputHeight, tw, th)
            if (!halfFloat && plans.isNotEmpty() && label.startsWith("Anime4K")) {
                // the CNN needs signed intermediate values; 8-bit targets would clip them
                throw IllegalStateException("no float render targets")
            }
            compiled = plans.map { p ->
                Compiled(p, link(MpvHookShader.fragmentSource(p.pass)), createTarget(p.width, p.height, halfFloat))
            }
            outW = size.first; outH = size.second
            controller.publish { UpscaleStats(label, inputWidth, inputHeight, outW, outH, compiled.size, null, halfFloat, null) }
        } catch (e: Exception) {
            // never break playback: fall back to the plain image and say why (debug overlay)
            releaseGl()
            compiled = emptyList()
            outW = inputWidth; outH = inputHeight
            controller.publish { UpscaleStats(label, inputWidth, inputHeight, outW, outH, 0, null, halfFloat, e.message ?: "shader error") }
        }
        present = link(MpvHookShader.fragmentSource(MpvHookShader.PRESENT_PASS))
        quad = createQuad()
        return Size(outW, outH)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val start = if (controller.timing) System.nanoTime() else 0L
        // Media3 has bound its output framebuffer; remember it for the final present
        val fbo = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        val textures = HashMap<String, Triple<Int, Int, Int>>() // name → (tex, w, h)
        textures["MAIN"] = Triple(inputTexId, inputW, inputH)
        if (!controller.bypass) {
            for (c in compiled) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, c.target.fbo)
                GLES20.glViewport(0, 0, c.target.w, c.target.h)
                draw(c.program, c.plan.pass, textures, c.target.w, c.target.h)
                textures[c.plan.pass.save] = Triple(c.target.tex, c.target.w, c.target.h)
            }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, outW, outH)
        // bypass: Media3's input stretched bilinearly to the same output size ("vorher")
        val main = if (controller.bypass) Triple(inputTexId, inputW, inputH) else textures.getValue("MAIN")
        draw(present, MpvHookShader.PRESENT_PASS, hashMapOf("MAIN" to main), outW, outH)
        if (controller.timing) {
            GLES20.glFinish()
            val ms = (System.nanoTime() - start) / 1_000_000f
            samples.addLast(ms); if (samples.size > 60) samples.removeFirst()
            if (samples.size % 15 == 0) controller.publish { it.copy(gpuMs = samples.average().toFloat()) }
        }
    }

    private fun draw(program: Int, pass: HookPass, textures: Map<String, Triple<Int, Int, Int>>, w: Int, h: Int) {
        GLES20.glUseProgram(program)
        var unit = 0
        for (name in (pass.binds + "MAIN").distinct()) {
            val (tex, tw, th) = textures[name] ?: continue
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "${name}_raw"), unit)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "${name}_size"), tw.toFloat(), th.toFloat())
            unit++
        }
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "target_size"), w.toFloat(), h.toFloat())
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "OUTPUT_size"), outW.toFloat(), outH.toFloat())
        if ("sharpness" in pass.params) GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "sharpness"), controller.sharpness)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quad)
        val loc = GLES20.glGetAttribLocation(program, "a_pos")
        GLES20.glEnableVertexAttribArray(loc)
        GLES20.glVertexAttribPointer(loc, 2, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(loc)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GlUtil.checkGlError()
    }

    private fun supportsHalfFloatTargets(): Boolean {
        val ext = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        return "GL_EXT_color_buffer_half_float" in ext || "GL_EXT_color_buffer_float" in ext
    }

    private fun createTarget(w: Int, h: Int, halfFloat: Boolean): Target {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val tex = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        if (halfFloat) {
            GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        } else {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glGenFramebuffers(1, ids, 0)
        val fbo = ids[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("framebuffer incomplete ($status)")
        return Target(tex, fbo, w, h)
    }

    private fun createQuad(): Int {
        val data = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val buffer = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(data).also { it.position(0) }
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, buffer, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        return ids[0]
    }

    private fun link(fragment: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1).also { GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, it, 0) }[0]
            if (ok == 0) {
                val log = GLES20.glGetShaderInfoLog(shader).take(300)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("shader compile failed: $log")
            }
            return shader
        }
        val vs = compile(GLES20.GL_VERTEX_SHADER, MpvHookShader.VERTEX_SOURCE)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val ok = IntArray(1).also { GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, it, 0) }[0]
        if (ok == 0) throw IllegalStateException("program link failed: ${GLES20.glGetProgramInfoLog(program).take(300)}")
        return program
    }

    private fun releaseGl() {
        compiled.forEach { c ->
            GLES20.glDeleteProgram(c.program)
            GLES20.glDeleteFramebuffers(1, intArrayOf(c.target.fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(c.target.tex), 0)
        }
        compiled = emptyList()
        if (present != 0) { GLES20.glDeleteProgram(present); present = 0 }
        if (quad != 0) { GLES20.glDeleteBuffers(1, intArrayOf(quad), 0); quad = 0 }
    }

    @Throws(VideoFrameProcessingException::class)
    override fun release() {
        super.release()
        runCatching { releaseGl() }
    }
}

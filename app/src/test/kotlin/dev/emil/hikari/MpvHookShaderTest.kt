package dev.emil.hikari

import dev.emil.hikari.ui.player.upscale.MpvHookShader
import dev.emil.hikari.ui.player.upscale.PassPlanner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MpvHookShaderTest {
    private fun asset(path: String) = File("src/main/assets/shaders/$path").readText()

    @Test
    fun anime4kSmallParsesIntoItsPassesWithBindsAndSizes() {
        val passes = MpvHookShader.parse(asset("anime4k/Anime4K_Upscale_CNN_x2_S.glsl"))
        assertEquals(5, passes.size) // 4 convolutions + depth-to-space
        assertEquals("conv2d_tf", passes[0].save)
        assertEquals(listOf("MAIN", "conv2d_last_tf"), passes.last().binds)
        assertEquals("conv2d_last_tf.w 2 *", passes.last().width)
        assertTrue(passes.all { it.code.contains("vec4 hook()") })
        assertTrue(passes.none { it.code.contains("//!") }, "directives never leak into code")
    }

    @Test
    fun anime4kMediumHasMorePasses() {
        val passes = MpvHookShader.parse(asset("anime4k/Anime4K_Upscale_CNN_x2_M.glsl"))
        assertTrue(passes.size > 4)
        assertEquals("MAIN", passes.last().save)
    }

    @Test
    fun rpnExpressionsLikeMpv() {
        val sizes = mapOf("MAIN" to (1280f to 720f), "OUTPUT" to (2560f to 1440f), "conv2d_tf" to (640f to 360f))
        assertEquals(1280f, MpvHookShader.eval("conv2d_tf.w 2 *", sizes))
        assertEquals(1f, MpvHookShader.eval("OUTPUT.w MAIN.w / 1.200 > OUTPUT.h MAIN.h / 1.200 > *", sizes))
        assertEquals(0f, MpvHookShader.eval("MAIN.w OUTPUT.w >", sizes))
        assertEquals(1f, MpvHookShader.eval("MAIN.w OUTPUT.w > !", sizes))
    }

    @Test
    fun plannerDoublesWithAnime4kAndSkipsWhenTheScaleIsTooSmall() {
        val passes = MpvHookShader.parse(asset("anime4k/Anime4K_Upscale_CNN_x2_S.glsl"))
        val (run, size) = PassPlanner.plan(passes, 1280, 720, 2276, 1280)
        assertEquals(5, run.size)
        assertEquals(2560 to 1440, size)
        assertEquals(1280 to 720, run[0].width to run[0].height)
        // 1080p → 1280p display is < 1.2×: Anime4K skips itself, output = input
        val (none, same) = PassPlanner.plan(passes, 1920, 1080, 2276, 1280)
        assertTrue(none.isEmpty())
        assertEquals(1920 to 1080, same)
    }

    @Test
    fun fsrRunsEasuAtTargetSizeThenRcasWithTheSharpnessParam() {
        val passes = MpvHookShader.parse(asset("fsr/FSR1_EASU_RCAS.glsl"))
        assertEquals(listOf("FSR1-EASU", "FSR1-RCAS"), passes.map { it.desc })
        assertEquals(listOf("sharpness"), passes[1].params)
        val (run, size) = PassPlanner.plan(passes, 854, 480, 1708, 960)
        assertEquals(2, run.size)
        assertEquals(1708 to 960, size)
        val glsl = MpvHookShader.fragmentSource(passes[1])
        assertTrue(glsl.startsWith("#version 300 es"))
        assertTrue(glsl.contains("uniform float sharpness;"))
        assertTrue(glsl.contains("uniform sampler2D MAIN_raw;"))
    }

    /**
     * Every generated pass must be valid GLSL ES 3.00 (checked with glslangValidator on the build
     * machine; skipped when the tool is missing). Catches shader errors before the device.
     */
    @Test
    fun allGeneratedPassesAreValidGlslEs300() {
        val validator = listOf("/usr/bin/glslangValidator", "/usr/local/bin/glslangValidator").map(::File).firstOrNull { it.canExecute() }
            ?: return
        val dir = File("build/shader-check").apply { deleteRecursively(); mkdirs() }
        val sources = listOf(
            "anime4k/Anime4K_Upscale_CNN_x2_S.glsl",
            "anime4k/Anime4K_Upscale_CNN_x2_M.glsl",
            "fsr/FSR1_EASU_RCAS.glsl",
        ).flatMap { path -> MpvHookShader.parse(asset(path)).mapIndexed { i, p -> "${File(path).nameWithoutExtension}_$i" to p } } +
            listOf("present" to MpvHookShader.PRESENT_PASS)
        val failures = mutableListOf<String>()
        for ((name, pass) in sources) {
            val frag = File(dir, "$name.frag").apply { writeText(MpvHookShader.fragmentSource(pass)) }
            val proc = ProcessBuilder(validator.path, frag.path).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            if (proc.waitFor() != 0) failures += "$name:\n$out"
        }
        val vert = File(dir, "quad.vert").apply { writeText(MpvHookShader.VERTEX_SOURCE) }
        ProcessBuilder(validator.path, vert.path).redirectErrorStream(true).start().let { p ->
            val out = p.inputStream.bufferedReader().readText()
            if (p.waitFor() != 0) failures += "vertex:\n$out"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n\n"))
        assertTrue(sources.size >= 5 + 8 + 2 + 1)
    }
}


package dev.emil.hikari.ui.player.upscale

/**
 * Minimal runtime for mpv "user shader" hook files (the format Anime4K ships in), enough for the
 * shaders bundled in `assets/shaders`: every pass hooks MAIN (RGB), reads the textures named by
 * `//!BIND`, renders at `//!WIDTH`/`//!HEIGHT` (RPN expressions) into `//!SAVE` and is skipped
 * when its `//!WHEN` expression is 0. `//!PARAM name` declares a float uniform (Hikari extension
 * for the FSR sharpness). The shader files themselves stay unmodified.
 */
data class HookPass(
    val desc: String,
    val binds: List<String>,
    val save: String,
    val width: String?,
    val height: String?,
    val condition: String?,
    val params: List<String>,
    val code: String,
)

object MpvHookShader {

    fun parse(text: String): List<HookPass> {
        val passes = mutableListOf<HookPass>()
        var desc = ""
        var binds = mutableListOf<String>()
        var save = "MAIN"
        var width: String? = null
        var height: String? = null
        var condition: String? = null
        var params = mutableListOf<String>()
        val code = StringBuilder()
        var inPass = false

        fun flush() {
            if (inPass) passes += HookPass(desc, binds.toList(), save, width, height, condition, params.toList(), code.toString().trim())
            desc = ""; binds = mutableListOf(); save = "MAIN"; width = null; height = null; condition = null
            params = mutableListOf(); code.clear()
        }

        var headerOpen = false
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.startsWith("//!")) {
                val key = line.removePrefix("//!").substringBefore(' ').uppercase()
                val value = line.substringAfter(' ', "").trim()
                // a directive after code starts the next pass
                if (!headerOpen) { flush(); inPass = true; headerOpen = true }
                when (key) {
                    "DESC" -> desc = value
                    "BIND" -> binds += value
                    "SAVE" -> save = value
                    "WIDTH" -> width = value
                    "HEIGHT" -> height = value
                    "WHEN" -> condition = value
                    "PARAM" -> params += value
                    else -> Unit // HOOK (always MAIN here), COMPONENTS (always RGBA16F), …
                }
            } else {
                if (inPass) {
                    headerOpen = false
                    code.appendLine(raw)
                }
            }
        }
        flush()
        return passes
    }

    /**
     * Evaluates mpv's RPN size/condition expressions, e.g. `conv2d_tf.w 2 *` or
     * `OUTPUT.w MAIN.w / 1.200 > OUTPUT.h MAIN.h / 1.200 > *`. [sizes] maps texture names to (w, h).
     */
    fun eval(expr: String, sizes: Map<String, Pair<Float, Float>>): Float {
        val stack = ArrayDeque<Float>()
        for (token in expr.trim().split(Regex("\\s+"))) {
            when (token) {
                "+", "-", "*", "/", ">", "<", "=" -> {
                    val b = stack.removeLast(); val a = stack.removeLast()
                    stack.addLast(
                        when (token) {
                            "+" -> a + b
                            "-" -> a - b
                            "*" -> a * b
                            "/" -> a / b
                            ">" -> if (a > b) 1f else 0f
                            "<" -> if (a < b) 1f else 0f
                            else -> if (a == b) 1f else 0f
                        },
                    )
                }
                "!" -> stack.addLast(if (stack.removeLast() == 0f) 1f else 0f)
                else -> {
                    val number = token.toFloatOrNull()
                    if (number != null) {
                        stack.addLast(number)
                    } else {
                        val name = token.substringBeforeLast('.')
                        val size = sizes[name] ?: error("unknown texture $name")
                        stack.addLast(if (token.endsWith(".w")) size.first else size.second)
                    }
                }
            }
        }
        return stack.single()
    }

    /** GLSL ES 3.00 fragment shader for one pass. Sampler for texture X is `X_raw`. */
    fun fragmentSource(pass: HookPass): String = buildString {
        appendLine("#version 300 es")
        appendLine("precision highp float;")
        appendLine("precision highp int;")
        appendLine("in vec2 v_pos;")
        appendLine("out vec4 hikari_fragColor;")
        appendLine("uniform vec2 target_size;")
        appendLine("uniform vec2 OUTPUT_size;")
        pass.params.forEach { appendLine("uniform float $it;") }
        val names = (pass.binds + "MAIN").distinct()
        for (n in names) {
            appendLine("uniform sampler2D ${n}_raw;")
            appendLine("uniform vec2 ${n}_size;")
            appendLine("#define ${n}_pt (vec2(1.0) / ${n}_size)")
            appendLine("#define ${n}_pos v_pos")
            appendLine("#define ${n}_mul 1.0")
            appendLine("#define ${n}_tex(pos) texture(${n}_raw, pos)")
            appendLine("#define ${n}_texOff(off) ${n}_tex(${n}_pos + ${n}_pt * vec2(off))")
        }
        // HOOKED_* aliases MAIN for MAIN hooks
        appendLine("#define HOOKED_raw MAIN_raw")
        appendLine("#define HOOKED_size MAIN_size")
        appendLine("#define HOOKED_pt MAIN_pt")
        appendLine("#define HOOKED_pos MAIN_pos")
        appendLine("#define HOOKED_tex(pos) MAIN_tex(pos)")
        appendLine("#define HOOKED_texOff(off) MAIN_texOff(off)")
        appendLine(pass.code)
        appendLine("void main() { hikari_fragColor = hook(); }")
    }

    const val VERTEX_SOURCE = """#version 300 es
in vec2 a_pos;
out vec2 v_pos;
void main() {
    v_pos = a_pos * 0.5 + 0.5;
    gl_Position = vec4(a_pos, 0.0, 1.0);
}
"""

    /** Copy/bilinear pass: the "before" image for hold-to-compare and the final present step. */
    val PRESENT_PASS = HookPass(
        desc = "present",
        binds = listOf("MAIN"),
        save = "OUTPUT",
        width = null,
        height = null,
        condition = null,
        params = emptyList(),
        code = "vec4 hook() { return vec4(MAIN_tex(MAIN_pos).rgb, 1.0); }",
    )
}

/** Size plan for a pass list (pure, unit-tested): which passes run and at what size. */
data class PassPlan(val pass: HookPass, val width: Int, val height: Int)

object PassPlanner {
    /**
     * @return the passes that run, with their render sizes; the final MAIN size is the size of the
     * last pass that saves MAIN (or the input if none runs).
     */
    fun plan(passes: List<HookPass>, inputW: Int, inputH: Int, outputW: Int, outputH: Int): Pair<List<PassPlan>, Pair<Int, Int>> {
        val sizes = mutableMapOf(
            "MAIN" to (inputW.toFloat() to inputH.toFloat()),
            "OUTPUT" to (outputW.toFloat() to outputH.toFloat()),
            "NATIVE" to (inputW.toFloat() to inputH.toFloat()),
        )
        val out = mutableListOf<PassPlan>()
        for (p in passes) {
            if (p.condition != null && MpvHookShader.eval(p.condition, sizes) == 0f) continue
            val firstBind = p.binds.firstOrNull() ?: "MAIN"
            val base = sizes[firstBind] ?: sizes.getValue("MAIN")
            val w = p.width?.let { MpvHookShader.eval(it, sizes) } ?: base.first
            val h = p.height?.let { MpvHookShader.eval(it, sizes) } ?: base.second
            out += PassPlan(p, w.toInt(), h.toInt())
            sizes[p.save] = w to h
        }
        val main = sizes.getValue("MAIN")
        return out to (main.first.toInt() to main.second.toInt())
    }
}

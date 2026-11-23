package dev.emil.hikari.ui.image

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import coil3.ImageLoader
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import dev.emil.hikari.core.data.demo.DemoContent
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Renders demo artwork (`demo://art/{kind}/{hue}/{variant}`) procedurally: a hue-based
 * gradient sky, soft light orbs and a star motif. No bundled or downloaded images, but
 * real bitmaps, so Coil caching, shared elements and cover colour extraction behave
 * exactly like with service artwork.
 */
class DemoArtFetcher(private val uri: Uri) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val parts = uri.path.orEmpty().trim('/').split('/') // art/kind/hue/variant → path after host
        val kind = parts.getOrNull(0) ?: "poster"
        val hue = parts.getOrNull(1)?.toFloatOrNull() ?: 260f
        val variant = parts.getOrNull(2)?.toIntOrNull() ?: 0
        val (w, h) = when (kind) {
            "wide" -> 960 to 540
            "thumb" -> 480 to 270
            else -> 400 to 600
        }
        return ImageFetchResult(render(w, h, hue, variant, kind).asImage(), isSampled = false, dataSource = DataSource.MEMORY)
    }

    private fun render(w: Int, h: Int, hue: Float, variant: Int, kind: String): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rnd = Random(variant * 7919 + hue.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        // sky
        p.shader = LinearGradient(
            0f, 0f, w * 0.3f, h.toFloat(),
            intArrayOf(hsv(hue, 0.55f, 0.95f), hsv(hue + 25, 0.75f, 0.55f), hsv(hue + 50, 0.85f, 0.18f)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

        // light orbs
        repeat(5) {
            val cx = rnd.nextFloat() * w
            val cy = rnd.nextFloat() * h * 0.8f
            val r = (0.15f + rnd.nextFloat() * 0.35f) * minOf(w, h)
            p.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(hsv(hue - 30 + rnd.nextInt(60), 0.35f, 1f, 0.55f), 0x00FFFFFF),
                null, Shader.TileMode.CLAMP,
            )
            c.drawCircle(cx, cy, r, p)
        }
        p.shader = null

        // horizon silhouette
        val horizon = Path().apply {
            moveTo(0f, h * 0.78f)
            var x = 0f
            while (x <= w) {
                lineTo(x, h * (0.72f + rnd.nextFloat() * 0.1f))
                x += w / 9f
            }
            lineTo(w.toFloat(), h.toFloat()); lineTo(0f, h.toFloat()); close()
        }
        p.color = hsv(hue + 60, 0.6f, 0.1f, 0.85f)
        c.drawPath(horizon, p)

        // star motif with glow
        val sx = w * (0.3f + rnd.nextFloat() * 0.4f)
        val sy = h * (if (kind == "poster") 0.32f else 0.4f)
        val sr = minOf(w, h) * (if (kind == "poster") 0.22f else 0.26f)
        p.color = hsv(hue - 20, 0.25f, 1f, 0.9f)
        p.maskFilter = BlurMaskFilter(sr * 0.6f, BlurMaskFilter.Blur.NORMAL)
        c.drawPath(star(sx, sy, sr), p)
        p.maskFilter = null
        p.color = 0xFFFFFFFF.toInt()
        c.drawPath(star(sx, sy, sr * 0.8f), p)

        // tiny sparkles
        repeat(14) {
            p.color = hsv(hue, 0.1f, 1f, 0.5f + rnd.nextFloat() * 0.5f)
            c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.65f, 1.2f + rnd.nextFloat() * 2.4f, p)
        }
        return bmp
    }

    private fun star(cx: Float, cy: Float, r: Float) = Path().apply {
        val inner = r * 0.16f
        for (i in 0 until 8) {
            val a = Math.PI / 4 * i - Math.PI / 2
            val rr = if (i % 2 == 0) r else inner
            val x = cx + (rr * cos(a)).toFloat()
            val y = cy + (rr * sin(a)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    private fun hsv(h: Float, s: Float, v: Float, a: Float = 1f): Int =
        android.graphics.Color.HSVToColor((a * 255).toInt(), floatArrayOf(((h % 360) + 360) % 360, s, v))

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == DemoContent.SCHEME) DemoArtFetcher(data) else null
    }
}

package dev.emil.hikari.core.data.playback

/** Off (default) keeps Widevine L1 + SurfaceView, the normal case. */
enum class UpscaleMode { Off, Auto, Always }

enum class UpscaleFilter(val label: String) {
    Anime4KFast("Anime4K Fast"),
    Anime4KQuality("Anime4K Quality"),
    Fsr("FSR 1"),
}

/** Why upscaling is not active although it was asked for (shown as a short hint in the player). */
enum class UpscaleBlock { BatteryLow, Thermal, NotNeeded, L3TooLow }

data class DeviceConditions(
    val batteryPercent: Int = 100,
    val charging: Boolean = false,
    /** android.os.PowerManager.THERMAL_STATUS_* (0 none … 6 shutdown). */
    val thermalStatus: Int = 0,
)

data class UpscaleDecision(
    /** Play with Widevine forced to L3 so GL can read the frames. */
    val useL3: Boolean,
    val filter: UpscaleFilter?,
    val block: UpscaleBlock? = null,
)

/**
 * Pure decision (unit-tested): L1 without effects unless the user wants upscaling and it makes
 * sense. Battery below 20 % (not charging) or thermal status ≥ SEVERE always fall back to L1.
 */
object UpscalePolicy {
    const val BATTERY_MIN_PERCENT = 20
    const val THERMAL_SEVERE = 3 // PowerManager.THERMAL_STATUS_SEVERE
    const val MAX_SCALE = 2f

    /**
     * @param sourceHeight height L1 plays (or would play) at, 0 if unknown
     * @param displayHeight short side of the display in pixels
     * @param l3MaxHeight highest height the service offered under L3 (measured), null if unknown
     */
    fun decide(
        mode: UpscaleMode,
        filter: UpscaleFilter,
        sourceHeight: Int,
        displayHeight: Int,
        l3MaxHeight: Int?,
        device: DeviceConditions,
    ): UpscaleDecision {
        if (mode == UpscaleMode.Off) return UpscaleDecision(useL3 = false, filter = null)
        if (device.batteryPercent < BATTERY_MIN_PERCENT && !device.charging) return UpscaleDecision(false, null, UpscaleBlock.BatteryLow)
        if (device.thermalStatus >= THERMAL_SEVERE) return UpscaleDecision(false, null, UpscaleBlock.Thermal)
        if (mode == UpscaleMode.Always) return UpscaleDecision(true, filter)
        // Auto: only when upscaling can actually help and L3 does not cost quality
        if (sourceHeight <= 0 || sourceHeight >= displayHeight) return UpscaleDecision(false, null, UpscaleBlock.NotNeeded)
        val l3Ok = if (l3MaxHeight != null) l3MaxHeight >= sourceHeight else sourceHeight <= 720
        return if (l3Ok) UpscaleDecision(true, filter) else UpscaleDecision(false, null, UpscaleBlock.L3TooLow)
    }

    /** Output size of the filter: display size, at most [MAX_SCALE] × the source (keeps aspect). */
    fun targetSize(srcW: Int, srcH: Int, displayW: Int, displayH: Int): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return srcW to srcH
        val fit = minOf(displayW.toFloat() / srcW, displayH.toFloat() / srcH)
        val scale = fit.coerceIn(1f, MAX_SCALE)
        // even sizes keep chroma and GL happy
        fun even(v: Float) = (kotlin.math.round(v).toInt() / 2) * 2
        return even(srcW * scale) to even(srcH * scale)
    }

    fun clampSharpness(stops: Float): Float = stops.coerceIn(0f, 2f)

    /** RCAS constant: sharpness in stops → linear (AMD FsrRcasCon: exp2(-stops)). */
    fun rcasConstant(stops: Float): Float = Math2.exp2(-clampSharpness(stops))
}

internal object Math2 {
    fun exp2(x: Float): Float = kotlin.math.exp(x * kotlin.math.ln(2f))
}

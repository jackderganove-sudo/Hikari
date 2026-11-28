package dev.emil.hikari.core.data

import dev.emil.hikari.core.data.playback.DeviceConditions
import dev.emil.hikari.core.data.playback.UpscaleBlock
import dev.emil.hikari.core.data.playback.UpscaleFilter
import dev.emil.hikari.core.data.playback.UpscaleMode
import dev.emil.hikari.core.data.playback.UpscalePolicy
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpscalePolicyTest {
    private val ok = DeviceConditions(batteryPercent = 80, thermalStatus = 0)
    private val f = UpscaleFilter.Anime4KFast

    private fun d(mode: UpscaleMode, src: Int, display: Int = 1280, l3: Int? = null, dev: DeviceConditions = ok) =
        UpscalePolicy.decide(mode, f, src, display, l3, dev)

    @Test
    fun offIsTheDefaultAndKeepsL1() {
        val r = d(UpscaleMode.Off, 480)
        assertFalse(r.useL3); assertNull(r.filter); assertNull(r.block)
        assertEquals(UpscaleMode.Off, dev.emil.hikari.core.data.playback.PlayerSettings().upscaleMode)
    }

    @Test
    fun alwaysUsesL3WithTheChosenFilter() {
        val r = d(UpscaleMode.Always, 1080)
        assertTrue(r.useL3); assertEquals(f, r.filter)
    }

    @Test
    fun autoOnlyWhenTheSourceIsBelowTheDisplayAndL3DoesNotCostQuality() {
        // L1 1080p on a 1280 px display, L3 measured at 480p → would be worse: stay on L1
        assertEquals(UpscaleBlock.L3TooLow, d(UpscaleMode.Auto, 1080, l3 = 480).block)
        // mobile data limit 480p, L3 offers 480p → upscale
        assertTrue(d(UpscaleMode.Auto, 480, l3 = 480).useL3)
        // unknown L3 offer: only sources up to 720p
        assertTrue(d(UpscaleMode.Auto, 720, l3 = null).useL3)
        assertFalse(d(UpscaleMode.Auto, 1080, l3 = null).useL3)
        // source as high as the display: nothing to gain
        assertEquals(UpscaleBlock.NotNeeded, d(UpscaleMode.Auto, 1440, display = 1440, l3 = 1080).block)
        assertEquals(UpscaleBlock.NotNeeded, d(UpscaleMode.Auto, 0).block)
    }

    @Test
    fun lowBatteryAndHeatAlwaysFallBackToL1() {
        for (mode in listOf(UpscaleMode.Auto, UpscaleMode.Always)) {
            assertEquals(UpscaleBlock.BatteryLow, d(mode, 480, l3 = 480, dev = DeviceConditions(19, charging = false)).block)
            assertTrue(d(mode, 480, l3 = 480, dev = DeviceConditions(19, charging = true)).useL3, "charging is fine")
            assertEquals(UpscaleBlock.Thermal, d(mode, 480, l3 = 480, dev = DeviceConditions(90, thermalStatus = 3)).block)
            assertTrue(d(mode, 480, l3 = 480, dev = DeviceConditions(90, thermalStatus = 2)).useL3, "MODERATE is fine")
        }
    }

    @Test
    fun targetSizeIsTheDisplayAtMostTwiceTheSource() {
        assertEquals(1708 to 960, UpscalePolicy.targetSize(854, 480, 2856, 1280)) // 2× cap
        assertEquals(2276 to 1280, UpscalePolicy.targetSize(1280, 720, 2856, 1280)) // display height
        assertEquals(1920 to 1080, UpscalePolicy.targetSize(1920, 1080, 1280, 720)) // never downscale
    }

    @Test
    fun sharpnessIsClampedAndConvertedLikeAmd() {
        assertEquals(0f, UpscalePolicy.clampSharpness(-1f))
        assertEquals(2f, UpscalePolicy.clampSharpness(5f))
        assertTrue(abs(UpscalePolicy.rcasConstant(0f) - 1f) < 1e-6)
        assertTrue(abs(UpscalePolicy.rcasConstant(1f) - 0.5f) < 1e-6)
        assertTrue(abs(UpscalePolicy.rcasConstant(0.2f) - 0.870551f) < 1e-4)
    }
}

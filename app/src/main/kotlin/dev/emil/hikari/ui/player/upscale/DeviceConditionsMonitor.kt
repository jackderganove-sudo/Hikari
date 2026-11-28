package dev.emil.hikari.ui.player.upscale

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import dev.emil.hikari.core.data.playback.DeviceConditions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Battery level/charging and thermal status as a flow (for the upscaling shut-off). */
object DeviceConditionsMonitor {
    fun observe(context: Context): Flow<DeviceConditions> = callbackFlow {
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        var current = DeviceConditions(thermalStatus = thermal(power))

        fun fromBattery(intent: Intent?) {
            intent ?: return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            current = current.copy(batteryPercent = percent, charging = charging)
            trySend(current)
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = fromBattery(intent)
        }
        // sticky broadcast: the first value arrives immediately
        fromBattery(app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
        trySend(current)

        val thermalListener = if (Build.VERSION.SDK_INT >= 29) {
            PowerManager.OnThermalStatusChangedListener { status ->
                current = current.copy(thermalStatus = status)
                trySend(current)
            }.also { power.addThermalStatusListener(it) }
        } else null

        awaitClose {
            runCatching { app.unregisterReceiver(receiver) }
            if (Build.VERSION.SDK_INT >= 29 && thermalListener != null) power.removeThermalStatusListener(thermalListener)
        }
    }.distinctUntilChanged()

    private fun thermal(power: PowerManager): Int = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0
}

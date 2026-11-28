package dev.emil.hikari.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.emil.hikari.core.data.session.Owner
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okio.Path.Companion.toPath

enum class ThemeMode { System, Light, Dark }

enum class MotionLevel { Full, Normal, Reduced }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.System,
    val trueBlack: Boolean = false,
    val dynamicColor: Boolean = true,
    val motion: MotionLevel = MotionLevel.Full,
    /** Double-tap seek step in seconds (player). */
    val doubleTapSeconds: Int = 10,
    /** Debug only: force Widevine L3 to compare offered resolutions. */
    val debugForceL3: Boolean = false,
    /** Debug only: measurement mode – no progress sync, no AniList sync. */
    val debugMeasureMode: Boolean = false,
    /** Debug only: pretend the battery is low / the device is hot (upscaling shut-off test). */
    val debugSimulateLowBattery: Boolean = false,
    val debugSimulateHot: Boolean = false,
    /** Highest height Crunchyroll offered under L3 (last measurement), 0 = unknown. */
    val l3MaxHeight: Int = 0,
)

fun createPreferencesDataStore(path: String): DataStore<Preferences> =
    PreferenceDataStoreFactory.createWithPath(produceFile = { path.toPath() })

/**
 * Device-wide settings plus profile-scoped values. Profile values live under
 * `p:{accountId}:{profileId}:…` so an account's keys can be removed on logout.
 */
class HikariPreferences(private val store: DataStore<Preferences>) {

    val settings: Flow<AppSettings> = store.data.map { p ->
        AppSettings(
            themeMode = p[THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.System,
            trueBlack = p[TRUE_BLACK] ?: false,
            dynamicColor = p[DYNAMIC] ?: true,
            motion = p[MOTION]?.let { runCatching { MotionLevel.valueOf(it) }.getOrNull() } ?: MotionLevel.Full,
            doubleTapSeconds = p[DOUBLE_TAP]?.toIntOrNull()?.coerceIn(5, 30) ?: 10,
            debugForceL3 = p[FORCE_L3] ?: false,
            debugMeasureMode = p[MEASURE_MODE] ?: false,
            debugSimulateLowBattery = p[SIM_BATTERY] ?: false,
            debugSimulateHot = p[SIM_HOT] ?: false,
            l3MaxHeight = p[L3_MAX_HEIGHT] ?: 0,
        )
    }

    suspend fun setDebugMeasureMode(enabled: Boolean) {
        store.edit { it[MEASURE_MODE] = enabled }
    }
    suspend fun setDebugSimulateLowBattery(enabled: Boolean) {
        store.edit { it[SIM_BATTERY] = enabled }
    }
    suspend fun setDebugSimulateHot(enabled: Boolean) {
        store.edit { it[SIM_HOT] = enabled }
    }
    /** Remembers the best height offered under L3 (feeds the "Automatisch" rule). */
    suspend fun setL3MaxHeight(height: Int) {
        store.edit { it[L3_MAX_HEIGHT] = height }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        store.edit { it[THEME] = mode.name }
    }
    suspend fun setTrueBlack(enabled: Boolean) {
        store.edit { it[TRUE_BLACK] = enabled }
    }
    suspend fun setDynamicColor(enabled: Boolean) {
        store.edit { it[DYNAMIC] = enabled }
    }
    suspend fun setDoubleTapSeconds(seconds: Int) {
        store.edit { it[DOUBLE_TAP] = seconds.coerceIn(5, 30).toString() }
    }
    suspend fun setDebugForceL3(enabled: Boolean) {
        store.edit { it[FORCE_L3] = enabled }
    }
    suspend fun setMotion(level: MotionLevel) {
        store.edit { it[MOTION] = level.name }
    }

    /** Installation id sent as `device_id`; created once and kept across logout. */
    suspend fun deviceId(): String {
        store.data.first()[DEVICE_ID]?.let { return it }
        var id = ""
        store.edit { p -> id = p[DEVICE_ID] ?: Uuid.random().toString().also { p[DEVICE_ID] = it } }
        return id
    }

    // ---- raw string slots used by the credential cache ----

    suspend fun getString(key: String): String? = store.data.first()[stringPreferencesKey(key)]
    suspend fun putString(key: String, value: String?) {
        store.edit { p ->
            val k = stringPreferencesKey(key)
            if (value == null) p.remove(k) else p[k] = value
        }
    }
    fun observeString(key: String): Flow<String?> = store.data.map { it[stringPreferencesKey(key)] }

    // ---- profile-scoped ----

    private fun scoped(owner: Owner, name: String) = stringPreferencesKey("p:${owner.key}:$name")

    suspend fun getScoped(owner: Owner, name: String): String? = store.data.first()[scoped(owner, name)]

    suspend fun setScoped(owner: Owner, name: String, value: String?) {
        store.edit { p -> if (value == null) p.remove(scoped(owner, name)) else p[scoped(owner, name)] = value }
    }

    suspend fun lastSeason(owner: Owner, seriesId: String): String? = store.data.first()[scoped(owner, "season:$seriesId")]

    suspend fun setLastSeason(owner: Owner, seriesId: String, seasonId: String) {
        store.edit { it[scoped(owner, "season:$seriesId")] = seasonId }
    }

    /** Removes all profile-scoped values of [accountId]. */
    suspend fun clearAccount(accountId: String) {
        store.edit { p ->
            val prefix = "p:$accountId:"
            p.asMap().keys.filter { it.name.startsWith(prefix) }.forEach { p.remove(it) }
        }
    }

    suspend fun countForAccount(accountId: String): Int =
        store.data.first().asMap().keys.count { it.name.startsWith("p:$accountId:") }

    private companion object {
        val THEME = stringPreferencesKey("theme_mode")
        val TRUE_BLACK = booleanPreferencesKey("true_black")
        val DYNAMIC = booleanPreferencesKey("dynamic_color")
        val MOTION = stringPreferencesKey("motion_level")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val DOUBLE_TAP = stringPreferencesKey("double_tap_seconds")
        val FORCE_L3 = booleanPreferencesKey("debug_force_l3")
        val MEASURE_MODE = booleanPreferencesKey("debug_measure_mode")
        val SIM_BATTERY = booleanPreferencesKey("debug_sim_battery")
        val SIM_HOT = booleanPreferencesKey("debug_sim_hot")
        val L3_MAX_HEIGHT = androidx.datastore.preferences.core.intPreferencesKey("l3_max_height")
    }
}

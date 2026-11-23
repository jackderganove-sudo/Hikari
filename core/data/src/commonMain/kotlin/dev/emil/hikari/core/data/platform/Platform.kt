package dev.emil.hikari.core.data.platform

/**
 * Encrypted key/value storage for refresh material and debug overrides.
 * Android: AES-GCM with a non-exportable Android Keystore key, files in no-backup storage.
 * iOS (later): Keychain.
 */
interface SecretStore {
    suspend fun read(name: String): ByteArray?
    suspend fun write(name: String, value: ByteArray)
    suspend fun delete(name: String)
}

/** Static facts about the running app, provided by the platform module. */
data class AppInfo(
    val versionName: String,
    val isDebug: Boolean,
    val androidRelease: String = "14",
)

/** Current BCP-47 locale for API requests, e.g. `de-DE`. */
fun interface LocaleProvider {
    fun locale(): String
}

/** Test/desktop fallback. Not encrypted – never used on Android. */
class InMemorySecretStore : SecretStore {
    private val map = mutableMapOf<String, ByteArray>()
    override suspend fun read(name: String) = map[name]?.copyOf()
    override suspend fun write(name: String, value: ByteArray) { map[name] = value.copyOf() }
    override suspend fun delete(name: String) { map.remove(name) }
}

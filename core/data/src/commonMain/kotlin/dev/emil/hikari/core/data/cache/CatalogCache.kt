package dev.emil.hikari.core.data.cache

import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.data.session.Owner
import kotlin.time.Clock
import kotlinx.serialization.KSerializer

/** Typed JSON snapshots of catalogue data, scoped per [Owner]. */
class CatalogCache(
    private val dao: CacheDao,
    private val playheads: PlayheadDao? = null,
    private val anilist: AniListDao? = null,
) {

    suspend fun <T> get(owner: Owner, key: String, serializer: KSerializer<T>): T? =
        dao.get(owner.key, key)?.let { runCatching { HikariJson.decodeFromString(serializer, it.json) }.getOrNull() }

    suspend fun <T> put(owner: Owner, key: String, serializer: KSerializer<T>, value: T) {
        dao.put(CacheEntry(owner.key, key, HikariJson.encodeToString(serializer, value), Clock.System.now().toEpochMilliseconds()))
    }

    suspend fun coverColor(owner: Owner, seriesId: String): Int? = dao.coverColor(owner.key, seriesId)

    suspend fun saveCoverColor(owner: Owner, seriesId: String, argb: Int) =
        dao.putCoverColor(CoverColorEntry(owner.key, seriesId, argb))

    /** Deletes all rows of every profile of [accountId]. */
    suspend fun clearAccount(accountId: String) {
        val prefix = "$accountId:"
        dao.deleteEntriesWithPrefix(prefix)
        dao.deleteColorsWithPrefix(prefix)
        playheads?.deleteWithPrefix(prefix)
        anilist?.deleteMappingsWithPrefix(prefix)
        anilist?.deleteQueueWithPrefix(prefix)
    }

    suspend fun countForAccount(accountId: String): Int = dao.countWithPrefix("$accountId:")
}

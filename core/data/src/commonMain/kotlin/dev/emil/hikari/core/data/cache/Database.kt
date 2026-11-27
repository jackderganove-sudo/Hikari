package dev.emil.hikari.core.data.cache

import androidx.room.AutoMigration
import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.Upsert
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/**
 * Every row belongs to exactly one owner (`{accountId}:{profileId}` or `demo:demo`),
 * and every query filters by it, so profiles never see each other's data.
 */
@Entity(tableName = "cache_entry", primaryKeys = ["ownerKey", "key"])
data class CacheEntry(
    val ownerKey: String,
    val key: String,
    val json: String,
    val updatedAtMs: Long,
)

@Entity(tableName = "cover_color", primaryKeys = ["ownerKey", "seriesId"])
data class CoverColorEntry(
    val ownerKey: String,
    val seriesId: String,
    val argb: Int,
)

/** Local watch position per owner; [synced] = last value confirmed by the account. */
@Entity(tableName = "local_playhead", primaryKeys = ["ownerKey", "contentId"])
data class LocalPlayhead(
    val ownerKey: String,
    val contentId: String,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean,
    val synced: Boolean,
    val updatedAtMs: Long,
)

@Dao
interface PlayheadDao {
    @Query("SELECT * FROM local_playhead WHERE ownerKey = :owner AND contentId = :contentId")
    suspend fun get(owner: String, contentId: String): LocalPlayhead?

    @Query("SELECT * FROM local_playhead WHERE ownerKey = :owner AND contentId IN (:ids)")
    suspend fun getAll(owner: String, ids: List<String>): List<LocalPlayhead>

    @Upsert
    suspend fun put(entry: LocalPlayhead)

    @Query("UPDATE local_playhead SET synced = 1 WHERE ownerKey = :owner AND contentId = :contentId AND updatedAtMs = :updatedAtMs")
    suspend fun markSynced(owner: String, contentId: String, updatedAtMs: Long)

    @Query("DELETE FROM local_playhead WHERE substr(ownerKey, 1, length(:prefix)) = :prefix")
    suspend fun deleteWithPrefix(prefix: String)
}

/** Crunchyroll season → AniList media, per owner. [mediaId] null = "no mapping" chosen. */
@Entity(tableName = "anilist_mapping", primaryKeys = ["ownerKey", "seasonId"])
data class AniListMappingEntity(
    val ownerKey: String,
    val seasonId: String,
    val seriesId: String,
    val mediaId: Int?,
    val confidence: Double,
    /** auto | confirmed | manual | pending */
    val source: String,
    val mediaTitle: String?,
    val mediaEpisodes: Int?,
    @androidx.room.ColumnInfo(defaultValue = "")
    val seriesTitle: String = "",
)

/** Pending AniList write, one per medium (highest progress wins). */
@Entity(tableName = "anilist_queue", primaryKeys = ["ownerKey", "mediaId"])
data class AniListQueueEntity(
    val ownerKey: String,
    val mediaId: Int,
    val progress: Int?,
    val status: String?,
    val repeat: Int?,
    val attempts: Int,
    val nextAttemptAtMs: Long,
)

@Dao
interface AniListDao {
    @Query("SELECT * FROM anilist_mapping WHERE ownerKey = :owner AND seasonId = :seasonId")
    suspend fun mapping(owner: String, seasonId: String): AniListMappingEntity?

    @Query("SELECT * FROM anilist_mapping WHERE ownerKey = :owner")
    suspend fun mappings(owner: String): List<AniListMappingEntity>

    @Query("SELECT * FROM anilist_mapping WHERE ownerKey = :owner AND seriesId = :seriesId")
    suspend fun mappingsForSeries(owner: String, seriesId: String): List<AniListMappingEntity>

    @Upsert
    suspend fun putMapping(entity: AniListMappingEntity)

    @Query("SELECT * FROM anilist_queue WHERE ownerKey = :owner ORDER BY nextAttemptAtMs")
    suspend fun queue(owner: String): List<AniListQueueEntity>

    @Query("SELECT * FROM anilist_queue WHERE ownerKey = :owner AND mediaId = :mediaId")
    suspend fun queued(owner: String, mediaId: Int): AniListQueueEntity?

    @Upsert
    suspend fun enqueue(entity: AniListQueueEntity)

    @Query("DELETE FROM anilist_queue WHERE ownerKey = :owner AND mediaId = :mediaId")
    suspend fun dequeue(owner: String, mediaId: Int)

    @Query("DELETE FROM anilist_mapping WHERE substr(ownerKey, 1, length(:prefix)) = :prefix")
    suspend fun deleteMappingsWithPrefix(prefix: String)

    @Query("DELETE FROM anilist_queue WHERE substr(ownerKey, 1, length(:prefix)) = :prefix")
    suspend fun deleteQueueWithPrefix(prefix: String)
}

@Dao
interface CacheDao {
    @Query("SELECT * FROM cache_entry WHERE ownerKey = :owner AND `key` = :key")
    suspend fun get(owner: String, key: String): CacheEntry?

    @Upsert
    suspend fun put(entry: CacheEntry)

    @Query("SELECT argb FROM cover_color WHERE ownerKey = :owner AND seriesId = :seriesId")
    suspend fun coverColor(owner: String, seriesId: String): Int?

    @Upsert
    suspend fun putCoverColor(entry: CoverColorEntry)

    /** Removes everything of one account (all of its profiles). */
    @Query("DELETE FROM cache_entry WHERE substr(ownerKey, 1, length(:prefix)) = :prefix")
    suspend fun deleteEntriesWithPrefix(prefix: String)

    @Query("DELETE FROM cover_color WHERE substr(ownerKey, 1, length(:prefix)) = :prefix")
    suspend fun deleteColorsWithPrefix(prefix: String)

    @Query("SELECT COUNT(*) FROM cache_entry WHERE substr(ownerKey, 1, length(:prefix)) = :prefix")
    suspend fun countWithPrefix(prefix: String): Int
}

@Database(
    entities = [CacheEntry::class, CoverColorEntry::class, LocalPlayhead::class, AniListMappingEntity::class, AniListQueueEntity::class],
    version = 4,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4)],
)
@ConstructedBy(HikariDatabaseConstructor::class)
abstract class HikariDatabase : RoomDatabase() {
    abstract fun cacheDao(): CacheDao
    abstract fun playheadDao(): PlayheadDao
    abstract fun aniListDao(): AniListDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object HikariDatabaseConstructor : RoomDatabaseConstructor<HikariDatabase> {
    override fun initialize(): HikariDatabase
}

/** Platform supplies the builder (file path / in-memory); this applies the shared config. */
fun buildHikariDatabase(builder: RoomDatabase.Builder<HikariDatabase>): HikariDatabase =
    builder
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()

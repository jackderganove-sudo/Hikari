package dev.emil.hikari.core.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.playback.PlayInfo
import dev.emil.hikari.core.api.playback.StreamSessionInfo
import dev.emil.hikari.core.api.playback.VideoToken
import dev.emil.hikari.core.data.cache.HikariDatabase
import dev.emil.hikari.core.data.cache.buildHikariDatabase
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.playback.LeaseStore
import dev.emil.hikari.core.data.playback.PlayerPreferences
import dev.emil.hikari.core.data.playback.PlayerSettings
import dev.emil.hikari.core.data.playback.ProgressRepository
import dev.emil.hikari.core.data.playback.ProgressTracker
import dev.emil.hikari.core.data.playback.SkipMode
import dev.emil.hikari.core.data.playback.StreamLeaseBackend
import dev.emil.hikari.core.data.playback.StreamSessionController
import dev.emil.hikari.core.data.playback.SyncState
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.model.FailureKind
import dev.emil.hikari.core.model.Playhead
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private fun lease(id: String, token: String = "tok-$id", account: String = ACCOUNT, renew: Int = 20, maxPause: Int = 300) = PlayInfo(
    contentId = id, manifestUrl = "https://cdn.example.invalid/$id.mpd", token = VideoToken(token), audioLocale = "ja-JP",
    hardSubs = emptyMap(), softSubs = emptyList(), versions = emptyList(),
    session = StreamSessionInfo(renew, maxPause, usesStreamLimits = true), drmUrl = null, accountId = account,
)

/** Records the lease protocol in order. */
private class FakeBackend(private val releaseDelayMs: Long = 0) : StreamLeaseBackend {
    val log = mutableListOf<String>()
    var keepAliveError: ApiException? = null
    var openError: ApiException? = null

    override suspend fun open(contentId: String): PlayInfo {
        openError?.let { throw it }
        log += "open:$contentId"
        return lease(contentId)
    }

    override suspend fun keepAlive(info: PlayInfo, playheadSeconds: Long) {
        log += "keepalive:${info.contentId}@$playheadSeconds"
        keepAliveError?.let { throw it }
    }

    override suspend fun release(info: PlayInfo) {
        delay(releaseDelayMs)
        log += "release:${info.contentId}:${info.token.reveal()}"
    }

    override suspend fun releaseOrphan(contentId: String, token: VideoToken, accountId: String) {
        log += "orphan:$contentId:${token.reveal()}"
    }
}

class PlaybackDataTest {
    private val secrets = dev.emil.hikari.core.data.platform.InMemorySecretStore()

    private fun TestScope.controller(backend: FakeBackend, time: TestTimeSource = TestTimeSource()) =
        StreamSessionController(backend, ApplicationScope(backgroundScope), LeaseStore(secrets), time)

    @Test
    fun newStreamOpensOnlyAfterPreviousIsReleased() = runTest {
        val backend = FakeBackend(releaseDelayMs = 1_000)
        val c = controller(backend)
        c.open("EP1")
        c.open("EP1DE") // audio switch
        assertEquals(listOf("open:EP1", "release:EP1:tok-EP1", "open:EP1DE"), backend.log)
    }

    @Test
    fun keepAliveRunsAtRenewIntervalWithCurrentPlayheadAndStopsOnRelease() = runTest {
        val backend = FakeBackend()
        val c = controller(backend)
        c.open("EP1")
        var position = 100L
        val player = CoroutineScope(coroutineContext + Job())
        c.startKeepAlive(player) { position }
        advanceTimeBy(20_001); position = 120
        advanceTimeBy(20_000)
        c.release()
        advanceTimeBy(60_000)
        assertEquals(listOf("open:EP1", "keepalive:EP1@100", "keepalive:EP1@120", "release:EP1:tok-EP1"), backend.log)
        player.coroutineContext[Job]!!.cancel()
    }

    @Test
    fun rejectedKeepAliveMeansReopenButOfflineDoesNot() = runTest {
        val backend = FakeBackend()
        val c = controller(backend)
        c.open("EP1")
        val player = CoroutineScope(coroutineContext + Job())
        c.startKeepAlive(player) { 5 }
        backend.keepAliveError = ApiException.Offline()
        advanceTimeBy(20_001)
        assertFalse(c.needsReopen())
        backend.keepAliveError = ApiException.Forbidden("playback.token_expired")
        advanceTimeBy(20_000)
        assertTrue(c.needsReopen())
        player.coroutineContext[Job]!!.cancel()
    }

    @Test
    fun pauseLongerThanMaximumPauseRequiresSilentReopen() = runTest {
        val time = TestTimeSource()
        val c = controller(FakeBackend(), time)
        c.open("EP1") // maxPause 300 s
        c.onPaused()
        time += 299.seconds
        assertFalse(c.needsReopen())
        time += 2.seconds
        assertTrue(c.needsReopen())
        c.onResumed()
        assertTrue(c.needsReopen(), "flag stays until a new lease is opened")
        c.open("EP1")
        assertFalse(c.needsReopen())
    }

    @Test
    fun releaseSurvivesCancelledCaller() = runTest {
        val backend = FakeBackend(releaseDelayMs = 500)
        val c = controller(backend)
        c.open("EP1")
        val caller = launch { c.release() }
        runCurrent()
        caller.cancel() // e.g. ViewModel cleared
        advanceTimeBy(1_000)
        assertTrue("release:EP1:tok-EP1" in backend.log, backend.log.toString())

        c.open("EP2")
        val job = c.releaseAsync()
        advanceTimeBy(1_000)
        assertTrue(job.isCompleted)
        assertTrue("release:EP2:tok-EP2" in backend.log)
    }

    @Test
    fun failedOpenNeverReleasesForeignStreams() = runTest {
        val backend = FakeBackend()
        val c = controller(backend)
        backend.openError = ApiException.TooManyStreams()
        runCatching { c.open("EP1") }.let { assertIs<ApiException.TooManyStreams>(it.exceptionOrNull()) }
        assertTrue(backend.log.none { it.startsWith("release") || it.startsWith("orphan") })
        assertNull(c.current)
    }

    @Test
    fun orphanedLeaseIsReleasedOnceForSameAccountThenForgotten() = runTest {
        val backend = FakeBackend()
        controller(backend).open("EP1") // app killed before release
        val afterRestart = controller(backend)
        afterRestart.releaseOrphan(ACCOUNT)
        afterRestart.releaseOrphan(ACCOUNT)
        assertEquals(1, backend.log.count { it.startsWith("orphan:EP1:tok-EP1") })
        assertNull(secrets.read("active_stream_lease"))

        controller(backend).open("EP2")
        controller(backend).releaseOrphan("other-account")
        assertTrue(backend.log.none { it.startsWith("orphan:EP2") }, "never for another account")
        assertNull(secrets.read("active_stream_lease"), "forgotten anyway")
    }

    @Test
    fun progressIsThrottledLocal12sAccount45sAndFlushedImmediately() = runTest {
        val env = TestEnv()
        val repo = ProgressRepository(env.db.playheadDao())
        val owner = Owner(ACCOUNT, "p1")
        val pushes = mutableListOf<Long>()
        val time = TestTimeSource()
        val tracker = ProgressTracker(repo, owner, "EP1", { _, s -> pushes += s }, time)

        for (sec in 0..60) {
            tracker.onTick(sec * 1000L, 1_400_000, playing = true)
            time += 1.seconds
        }
        assertEquals(listOf(45L), pushes, "account at most every 45 s")
        assertEquals(57_000, repo.local(owner, "EP1")!!.positionMs, "local saves at 12, 24, 36, (45 with sync), 57 s")

        tracker.flush(61_500, 1_400_000) // pause / seek end / stop
        assertEquals(listOf(45L, 61L), pushes)
        assertTrue(repo.local(owner, "EP1")!!.synced)
        assertIs<SyncState.Synced>(repo.syncState.value)
    }

    @Test
    fun syncFailureIsReportedAndStaysUnsynced() = runTest {
        val env = TestEnv()
        val repo = ProgressRepository(env.db.playheadDao())
        val owner = Owner(ACCOUNT, "p1")
        val tracker = ProgressTracker(repo, owner, "EP1", { _, _ -> throw ApiException.Offline() })
        tracker.flush(30_000, 1_400_000)
        assertEquals(SyncState.Failed(FailureKind.Offline), repo.syncState.value)
        assertFalse(repo.local(owner, "EP1")!!.synced, "never pretend it worked")
    }

    @Test
    fun watchedRuleAndResumePosition() {
        assertTrue(ProgressRepository.isWatched(1_260_000, 1_400_000, null), "90 %")
        assertFalse(ProgressRepository.isWatched(1_250_000, 1_400_000, null))
        assertTrue(ProgressRepository.isWatched(1_200_000, 1_400_000, creditsStartMs = 1_190_000), "credits started")
        assertEquals(0, ProgressRepository.resumePositionMs(null, Playhead("e", 1400, fullyWatched = true), 1_400_000))
        assertEquals(600_000, ProgressRepository.resumePositionMs(null, Playhead("e", 600, false), 1_400_000))
        assertEquals(0, ProgressRepository.resumePositionMs(null, Playhead("e", 1395, false), 1_400_000), "last 15 s → from start")
    }

    @Test
    fun playerPreferencesArePerProfile() = runTest {
        val env = TestEnv()
        val prefs = PlayerPreferences(env.prefs)
        val a = Owner(ACCOUNT, "p1")
        val b = Owner(ACCOUNT, "p2")
        prefs.update(a) { it.copy(audioLocale = "de-DE", subtitleLocale = PlayerSettings.SUBTITLES_OFF, skipIntro = SkipMode.Auto, qualityMobile = 360) }
        assertEquals("de-DE", prefs.load(a).audioLocale)
        assertEquals(SkipMode.Auto, prefs.load(a).skipIntro)
        assertEquals(360, prefs.load(a).qualityMobile)
        assertEquals(PlayerSettings(), prefs.load(b), "other profile keeps defaults")
        assertEquals(480, PlayerSettings().qualityMobile, "mobile default capped at 480p")
    }

    @Test
    fun migrationFromV1KeepsCacheAndAddsPlayheadTable() = runTest {
        val dir = Files.createTempDirectory("mig").toFile()
        val path = File(dir, "hikari.db").absolutePath
        val schema = Json.parseToJsonElement(
            File("schemas/dev.emil.hikari.core.data.cache.HikariDatabase/1.json").readText(),
        ).jsonObject["database"]!!.jsonObject
        BundledSQLiteDriver().open(path).use { conn ->
            schema["entities"]!!.jsonArray.forEach { e ->
                conn.execSQL(e.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", e.jsonObject["tableName"]!!.jsonPrimitive.content))
            }
            schema["setupQueries"]!!.jsonArray.forEach { conn.execSQL(it.jsonPrimitive.content) }
            conn.execSQL("INSERT INTO cache_entry (ownerKey, `key`, json, updatedAtMs) VALUES ('a:p', 'home', '{}', 1)")
            conn.execSQL("PRAGMA user_version = 1")
        }
        val db: HikariDatabase = buildHikariDatabase(Room.databaseBuilder<HikariDatabase>(name = path))
        assertNotNull(db.cacheDao().get("a:p", "home"), "cache survives the migration")
        assertNull(db.playheadDao().get("a:p", "EP1"))
        db.close()
    }
}

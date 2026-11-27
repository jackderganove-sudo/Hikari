package dev.emil.hikari.core.data.anilist

import dev.emil.hikari.core.api.anilist.AniListEntry
import dev.emil.hikari.core.api.anilist.AniListMedia
import dev.emil.hikari.core.api.anilist.AniListStatus
import dev.emil.hikari.core.api.anilist.RelationType
import dev.emil.hikari.core.model.Episode
import kotlin.math.abs

/** What we know about one Crunchyroll season for matching. */
data class SeasonInfo(
    val seriesId: String,
    val seriesTitle: String,
    val seasonTitle: String,
    val seasonNumber: Int,
    val episodeCount: Int?,
    /** Year of the season's first episode, if known. */
    val year: Int?,
)

data class MatchCandidate(val media: AniListMedia, val confidence: Double, val linkMatch: Boolean)

/**
 * Crunchyroll season → AniList entry. AniList usually has one entry per season (and per split
 * cour). Strategy: entries whose `externalLinks` point to this Crunchyroll series are strong
 * candidates; among those the season is chosen by chronological order, episode count, year and
 * season markers. Title similarity is only the fallback.
 */
object AniListMatcher {
    const val AUTO = 0.85
    const val CONFIRM = 0.5

    private val MAIN = setOf("TV", "TV_SHORT", "ONA")
    private val SIDE = setOf("MOVIE", "SPECIAL", "OVA", "MUSIC")
    private val DUB = Regex("\\((?:[A-Za-zÀ-ÿ -]+ )?(dub|dubbed|synchro|doblaje|dublado)\\)|\\b[A-Za-z]+ dub\\b", RegexOption.IGNORE_CASE)
    private val ROMAN = mapOf("ii" to 2, "iii" to 3, "iv" to 4, "v" to 5, "vi" to 6)

    /** Search results plus their SEQUEL/PREQUEL relations (one hop), distinct by id. */
    fun candidatesFrom(results: List<AniListMedia>): List<AniListMedia> =
        (results + results.flatMap { m ->
            m.relations.filter { it.type == RelationType.SEQUEL || it.type == RelationType.PREQUEL }.map { it.media }
        }).distinctBy { it.id }

    fun normalize(title: String): String =
        title.replace(DUB, " ")
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Season number encoded in a title: "Season 2", "2nd Season", "Part 2", "II", trailing "2". */
    fun seasonMarker(title: String): Int? {
        val t = normalize(title)
        Regex("\\bseason (\\d+)\\b").find(t)?.let { return it.groupValues[1].toInt() }
        Regex("\\b(\\d+)(?:st|nd|rd|th) season\\b").find(t)?.let { return it.groupValues[1].toInt() }
        Regex("\\bstaffel (\\d+)\\b").find(t)?.let { return it.groupValues[1].toInt() }
        Regex("\\bpart (\\d+)\\b").find(t)?.let { return it.groupValues[1].toInt() }
        t.split(' ').lastOrNull()?.let { last -> ROMAN[last]?.let { return it } }
        Regex("\\b(\\d)$").find(t)?.let { return it.groupValues[1].toInt() }
        return null
    }

    /** Titles without season markers, for similarity. */
    private fun stem(title: String): String =
        normalize(title)
            .replace(Regex("\\b(season|staffel|part|cour) \\d+\\b"), " ")
            .replace(Regex("\\b\\d+(st|nd|rd|th) season\\b"), " ")
            .replace(Regex("\\b(ii|iii|iv|v|vi)$"), " ")
            .replace(Regex("\\s+"), " ").trim()

    /** Sørensen–Dice on character bigrams. */
    fun similarity(a: String, b: String): Double {
        val x = stem(a)
        val y = stem(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        fun bigrams(s: String) = s.windowed(2).groupingBy { it }.eachCount()
        val bx = bigrams(x)
        val by = bigrams(y)
        val inter = bx.entries.sumOf { (k, v) -> minOf(v, by[k] ?: 0) }
        return 2.0 * inter / (x.length - 1 + y.length - 1).coerceAtLeast(1)
    }

    fun rank(season: SeasonInfo, candidates: List<AniListMedia>): List<MatchCandidate> {
        val pool = candidates.distinctBy { it.id }
        val linked = pool.filter { season.seriesId.uppercase() in it.crunchyrollSeriesIds }
        val mains = linked.filter { it.format in MAIN }.sortedWith(compareBy({ it.year ?: Int.MAX_VALUE }, { it.id }))
        val ranked = pool.map { m ->
            if (m in linked) MatchCandidate(m, linkScore(season, m, mains), linkMatch = true)
            else {
                val title = titleScore(season, m)
                val factor = when {
                    // explicitly linked to a different Crunchyroll series → almost certainly not ours
                    m.crunchyrollSeriesIds.isNotEmpty() -> 0.4
                    // no link at all: keep below the link-based candidates
                    linked.isNotEmpty() -> 0.7
                    else -> 1.0
                }
                MatchCandidate(m, title * factor, linkMatch = false)
            }
        }
        return ranked.sortedByDescending { it.confidence }
    }

    private fun linkScore(season: SeasonInfo, m: AniListMedia, mains: List<AniListMedia>): Double {
        var c = 0.6
        if (m.format in MAIN) {
            val index = mains.indexOf(m) + 1
            c += if (index == season.seasonNumber) 0.2 else -0.1
        } else {
            c -= 0.25
        }
        c += episodesScore(season.episodeCount, m.episodes, good = 0.15, near = 0.08, bad = -0.15)
        c += yearScore(season.year, m.year, good = 0.05, bad = -0.1)
        val marker = m.titles.firstNotNullOfOrNull { seasonMarker(it) }
        if (marker != null && marker > 1) c += if (marker == season.seasonNumber) 0.05 else -0.1
        return c.coerceIn(0.0, 1.0)
    }

    private fun titleScore(season: SeasonInfo, m: AniListMedia): Double {
        val wanted = listOf(season.seasonTitle, season.seriesTitle).filter { it.isNotBlank() }
        val sim = m.titles.maxOfOrNull { t -> wanted.maxOf { similarity(t, it) } } ?: 0.0
        var c = sim * 0.6
        val marker = m.titles.firstNotNullOfOrNull { seasonMarker(it) } ?: 1
        c += if (marker == season.seasonNumber) 0.15 else -0.15
        c += episodesScore(season.episodeCount, m.episodes, good = 0.15, near = 0.08, bad = -0.1)
        c += yearScore(season.year, m.year, good = 0.1, bad = -0.05)
        c += when (m.format) {
            in MAIN -> 0.05
            in SIDE -> -0.25
            else -> 0.0
        }
        return c.coerceIn(0.0, 1.0)
    }

    private fun episodesScore(want: Int?, have: Int?, good: Double, near: Double, bad: Double): Double {
        if (want == null || have == null || want <= 0) return 0.0
        val d = abs(want - have)
        return when {
            d <= 1 -> good
            d <= 2 -> near
            else -> bad
        }
    }

    private fun yearScore(want: Int?, have: Int?, good: Double, bad: Double): Double {
        if (want == null || have == null) return 0.0
        return if (abs(want - have) <= 1) good else bad
    }
}

/**
 * Episode number relative to the season (Crunchyroll sometimes counts through seasons).
 * Specials (empty, fractional, "SP", 0) return null and are never synced.
 */
fun relativeEpisodeNumber(episode: Episode, seasonEpisodes: List<Episode>): Int? {
    val n = episode.episodeNumber.trim().toIntOrNull()?.takeIf { it > 0 } ?: return null
    val first = seasonEpisodes.mapNotNull { it.episodeNumber.trim().toIntOrNull()?.takeIf { v -> v > 0 } }.minOrNull() ?: return n
    return (n - first + 1).takeIf { it > 0 }
}

/**
 * Crunchyroll may put two AniList entries (split cour) into one season: episodes beyond the
 * entry's count continue in its SEQUEL. Returns the entry + episode number to sync, or null.
 */
fun resolveTarget(media: AniListMedia, relativeEpisode: Int): Pair<AniListMedia, Int>? {
    var m = media
    var ep = relativeEpisode
    repeat(4) {
        val total = m.episodes ?: return m to ep
        if (ep <= total) return m to ep
        val sequel = m.relations.firstOrNull { it.type == RelationType.SEQUEL && it.media.format in setOf("TV", "TV_SHORT", "ONA") }?.media
            ?: return null
        ep -= total
        m = sequel
    }
    return null
}

sealed interface SyncPlan {
    data object None : SyncPlan
    data class Save(val progress: Int?, val status: AniListStatus?, val repeat: Int? = null) : SyncPlan
    data object AskRewatch : SyncPlan
}

object AniListSyncRules {
    /** An episode counts as watched (90 % / credits rule). Never moves progress backwards. */
    fun onWatched(entry: AniListEntry?, episode: Int, totalEpisodes: Int?): SyncPlan {
        val last = totalEpisodes != null && totalEpisodes > 0 && episode >= totalEpisodes
        return when (entry?.status) {
            AniListStatus.COMPLETED -> SyncPlan.None // rewatch only after explicit opt-in
            AniListStatus.REPEATING ->
                if (episode <= entry.progress) SyncPlan.None
                else if (last) SyncPlan.Save(episode, AniListStatus.COMPLETED, entry.repeat + 1)
                else SyncPlan.Save(episode, AniListStatus.REPEATING)
            else -> when {
                entry != null && episode <= entry.progress -> SyncPlan.None
                last -> SyncPlan.Save(episode, AniListStatus.COMPLETED)
                else -> SyncPlan.Save(episode, AniListStatus.CURRENT)
            }
        }
    }

    /** First playback of an episode. */
    fun onStarted(entry: AniListEntry?, episode: Int): SyncPlan = when {
        entry?.status == AniListStatus.PLANNING -> SyncPlan.Save(null, AniListStatus.CURRENT)
        entry?.status == AniListStatus.COMPLETED && episode == 1 -> SyncPlan.AskRewatch
        else -> SyncPlan.None
    }

    /** User accepted "Als Rewatch eintragen?". */
    fun startRewatch(): SyncPlan.Save = SyncPlan.Save(0, AniListStatus.REPEATING)

    private val STATUS_RANK = mapOf(
        AniListStatus.COMPLETED to 4, AniListStatus.REPEATING to 3, AniListStatus.CURRENT to 2, AniListStatus.PLANNING to 1,
    )

    /** Coalesces a queued write with a new one: highest progress and "furthest" status win. */
    fun merge(queued: SyncPlan.Save?, next: SyncPlan.Save): SyncPlan.Save {
        if (queued == null) return next
        val progress = listOfNotNull(queued.progress, next.progress).maxOrNull()
        val status = listOfNotNull(queued.status, next.status).maxByOrNull { STATUS_RANK[it] ?: 0 }
        val repeat = listOfNotNull(queued.repeat, next.repeat).maxOrNull()
        return SyncPlan.Save(progress, status, repeat)
    }
}

/** Result of parsing the OAuth redirect `hikari://anilist#access_token=…&state=…`. */
sealed interface AuthRedirect {
    data class Token(val accessToken: String, val expiresInSeconds: Long?, val state: String?) : AuthRedirect {
        override fun toString(): String = "Token(***, expires=$expiresInSeconds, state=${state != null})"
    }
    data class Error(val error: String) : AuthRedirect
    data object Invalid : AuthRedirect
}

fun parseAuthRedirect(fragmentOrQuery: String?): AuthRedirect {
    if (fragmentOrQuery.isNullOrBlank()) return AuthRedirect.Invalid
    val params = fragmentOrQuery.trimStart('#', '?').split('&').mapNotNull { part ->
        val i = part.indexOf('=')
        if (i <= 0) null else part.substring(0, i) to decodeUrlComponent(part.substring(i + 1))
    }.toMap()
    params["error"]?.let { return AuthRedirect.Error(it.take(60)) }
    val token = params["access_token"]?.takeIf { it.isNotBlank() } ?: return AuthRedirect.Invalid
    return AuthRedirect.Token(token, params["expires_in"]?.toLongOrNull(), params["state"])
}

private fun decodeUrlComponent(s: String): String {
    val out = StringBuilder()
    var i = 0
    val bytes = mutableListOf<Byte>()
    fun flush() { if (bytes.isNotEmpty()) { out.append(bytes.toByteArray().decodeToString()); bytes.clear() } }
    while (i < s.length) {
        val c = s[i]
        if (c == '%' && i + 2 < s.length) {
            val v = s.substring(i + 1, i + 3).toIntOrNull(16)
            if (v != null) { bytes += v.toByte(); i += 3; continue }
        }
        flush()
        out.append(if (c == '+') ' ' else c)
        i++
    }
    flush()
    return out.toString()
}

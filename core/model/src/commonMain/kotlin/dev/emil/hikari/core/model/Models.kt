package dev.emil.hikari.core.model

import kotlinx.serialization.Serializable

/** One rendition of an artwork in a specific size. */
@Serializable
data class ImageSource(val url: String, val width: Int, val height: Int)

/** All renditions of one artwork, smallest first. */
@Serializable
data class Artwork(val sources: List<ImageSource>) {
    /** Picks the smallest rendition at least [minWidth] wide, else the largest one. */
    fun best(minWidth: Int): String? =
        sources.sortedBy { it.width }.let { sorted ->
            (sorted.firstOrNull { it.width >= minWidth } ?: sorted.lastOrNull())?.url
        }

    val isEmpty: Boolean get() = sources.isEmpty()

    companion object {
        val None = Artwork(emptyList())
        fun single(url: String, width: Int = 1200, height: Int = 1800) =
            Artwork(listOf(ImageSource(url, width, height)))
    }
}

@Serializable
data class SeriesSummary(
    val id: String,
    val title: String,
    val description: String = "",
    val posterTall: Artwork = Artwork.None,
    val posterWide: Artwork = Artwork.None,
    val episodeCount: Int? = null,
    val seasonCount: Int? = null,
    val isSimulcast: Boolean = false,
    val audioLocales: List<String> = emptyList(),
    val subtitleLocales: List<String> = emptyList(),
    val maturityRatings: List<String> = emptyList(),
)

@Serializable
data class SeriesDetail(
    val summary: SeriesSummary,
    val launchYear: Int? = null,
    val contentProvider: String? = null,
    val keywords: List<String> = emptyList(),
) {
    val id: String get() = summary.id
}

@Serializable
data class Season(
    val id: String,
    val seriesId: String,
    val title: String,
    val seasonNumber: Int,
    val displayNumber: String = "",
    val episodeCount: Int? = null,
    val audioLocales: List<String> = emptyList(),
    val isSubbed: Boolean = false,
    val isDubbed: Boolean = false,
)

@Serializable
data class Episode(
    val id: String,
    val seriesId: String,
    val seasonId: String,
    val seriesTitle: String = "",
    val title: String,
    val episodeNumber: String = "",
    val sequenceNumber: Double = 0.0,
    val durationMs: Long = 0,
    val description: String = "",
    val thumbnail: Artwork = Artwork.None,
    val isPremiumOnly: Boolean = false,
    val seasonNumber: Int? = null,
    /** ISO date of the first broadcast (used for AniList matching). */
    val airDate: String = "",
    /** Same for every language version of this episode (original version's guid); "" if unknown. */
    val canonicalId: String = "",
    val audioLocale: String = "",
) {
    /** Deduplication key across dubs and rewatches. */
    val dedupeKey: String
        get() = canonicalId.ifBlank {
            if (seasonNumber != null && sequenceNumber > 0) "$seriesId|S$seasonNumber|E$sequenceNumber" else id
        }
}

/** Saved watch position of one episode. */
@Serializable
data class Playhead(
    val contentId: String,
    val positionSeconds: Long,
    val fullyWatched: Boolean,
) {
    fun progress(durationMs: Long): Float = when {
        fullyWatched -> 1f
        durationMs <= 0 -> 0f
        else -> (positionSeconds * 1000f / durationMs).coerceIn(0f, 1f)
    }
}

/** Continue-watching item: an episode plus where the user stopped. */
@Serializable
data class ContinueItem(
    val episode: Episode,
    val seriesPoster: Artwork = Artwork.None,
    val playhead: Playhead,
    /** The previous episode is finished: this one starts from the beginning ("Nächste Folge"). */
    val isNextEpisode: Boolean = false,
    /** When the series was last watched (sort key). */
    val lastPlayedMs: Long = 0,
) {
    val progress: Float get() = playhead.progress(episode.durationMs)
    val remainingSeconds: Long
        get() = (episode.durationMs / 1000 - playhead.positionSeconds).coerceAtLeast(0)
}

@Serializable
data class Profile(
    val id: String,
    val name: String,
    val avatarUrl: String? = null,
    val isPrimary: Boolean = false,
    val isSelected: Boolean = false,
    /** Profile is protected by a PIN; profile-scoped endpoints need it (not supported yet). */
    val isPinProtected: Boolean = false,
    val canSwitch: Boolean = true,
    val preferredAudioLocale: String? = null,
)

@Serializable
enum class HomeSection { ContinueWatching, Watchlist, Popular }

/** Why a section could not be refreshed. `Forbidden` is treated as "not available for this account". */
@Serializable
enum class FailureKind { Offline, Forbidden, Server, Other }

@Serializable
data class SectionFailure(val section: HomeSection, val kind: FailureKind)

@Serializable
data class HomeFeed(
    val hero: List<SeriesSummary>,
    val continueWatching: List<ContinueItem>,
    val watchlist: List<SeriesSummary>,
    val popular: List<SeriesSummary>,
    /** Sections whose last refresh failed; their content may be cached or empty. */
    val failures: List<SectionFailure> = emptyList(),
) {
    val isEmpty: Boolean
        get() = hero.isEmpty() && continueWatching.isEmpty() && watchlist.isEmpty() && popular.isEmpty() &&
            failures.isEmpty()

    fun failureOf(section: HomeSection): FailureKind? = failures.firstOrNull { it.section == section }?.kind
}

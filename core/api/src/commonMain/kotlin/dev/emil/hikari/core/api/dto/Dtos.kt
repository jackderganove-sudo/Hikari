package dev.emil.hikari.core.api.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Wire formats of the content/v2 and accounts/v1 APIs. Every field has a default
 * so that missing or renamed fields degrade gracefully instead of failing a screen.
 */

@Serializable
internal data class ListResponse<T>(
    val total: Int = 0,
    val data: List<T> = emptyList(),
    val meta: PageMetaDto = PageMetaDto(),
)

@Serializable
internal data class PageMetaDto(
    @SerialName("next_page") val nextPage: String? = null,
    @SerialName("total_before_filter") val totalBeforeFilter: Int? = null,
)

@Serializable
internal data class ImageDto(
    val source: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val type: String = "",
)

@Serializable
internal data class ImagesDto(
    @SerialName("poster_tall") val posterTall: List<List<ImageDto>> = emptyList(),
    @SerialName("poster_wide") val posterWide: List<List<ImageDto>> = emptyList(),
    val thumbnail: List<List<ImageDto>> = emptyList(),
)

@Serializable
internal data class SeriesMetadataDto(
    @SerialName("episode_count") val episodeCount: Int? = null,
    @SerialName("season_count") val seasonCount: Int? = null,
    @SerialName("is_simulcast") val isSimulcast: Boolean = false,
    @SerialName("audio_locales") val audioLocales: List<String> = emptyList(),
    @SerialName("subtitle_locales") val subtitleLocales: List<String> = emptyList(),
    @SerialName("maturity_ratings") val maturityRatings: List<String> = emptyList(),
    @SerialName("series_launch_year") val launchYear: Int? = null,
    @SerialName("extended_description") val extendedDescription: String = "",
    @SerialName("is_dubbed") val isDubbed: Boolean = false,
    @SerialName("is_subbed") val isSubbed: Boolean = false,
    val keywords: List<String> = emptyList(),
)

@Serializable
internal data class EpisodeMetadataDto(
    @SerialName("series_id") val seriesId: String = "",
    @SerialName("series_title") val seriesTitle: String = "",
    @SerialName("season_id") val seasonId: String = "",
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("episode") val episode: String = "",
    @SerialName("episode_number") val episodeNumber: Int? = null,
    @SerialName("sequence_number") val sequenceNumber: Double = 0.0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    @SerialName("is_premium_only") val isPremiumOnly: Boolean = false,
    @SerialName("episode_air_date") val airDate: String = "",
    @SerialName("audio_locale") val audioLocale: String = "",
    /** All language versions of this episode (same set for every dub) – used to deduplicate. */
    val versions: List<EpisodeVersionDto> = emptyList(),
)

@Serializable
internal data class EpisodeVersionDto(
    val guid: String = "",
    @SerialName("audio_locale") val audioLocale: String = "",
    val original: Boolean = false,
)

/** Stable id across dubs: guid of the original version, else the smallest version guid. */
internal fun List<EpisodeVersionDto>.canonicalGuid(): String =
    firstOrNull { it.original && it.guid.isNotBlank() }?.guid ?: map { it.guid }.filter { it.isNotBlank() }.minOrNull().orEmpty()

/** Generic discover panel (browse, search, watchlist, history). */
@Serializable
internal data class PanelDto(
    val id: String = "",
    val type: String = "",
    val title: String = "",
    val description: String = "",
    val images: ImagesDto = ImagesDto(),
    @SerialName("series_metadata") val seriesMetadata: SeriesMetadataDto? = null,
    @SerialName("episode_metadata") val episodeMetadata: EpisodeMetadataDto? = null,
)

@Serializable
internal data class SearchGroupDto(
    val type: String = "",
    val count: Int = 0,
    val items: List<PanelDto> = emptyList(),
)

@Serializable
internal data class SeriesDto(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    @SerialName("extended_description") val extendedDescription: String = "",
    val images: ImagesDto = ImagesDto(),
    @SerialName("episode_count") val episodeCount: Int? = null,
    @SerialName("season_count") val seasonCount: Int? = null,
    @SerialName("is_simulcast") val isSimulcast: Boolean = false,
    @SerialName("audio_locales") val audioLocales: List<String> = emptyList(),
    @SerialName("subtitle_locales") val subtitleLocales: List<String> = emptyList(),
    @SerialName("maturity_ratings") val maturityRatings: List<String> = emptyList(),
    @SerialName("series_launch_year") val launchYear: Int? = null,
    @SerialName("content_provider") val contentProvider: String? = null,
    val keywords: List<String> = emptyList(),
)

@Serializable
internal data class SeasonDto(
    val id: String = "",
    @SerialName("series_id") val seriesId: String = "",
    val title: String = "",
    @SerialName("season_number") val seasonNumber: Int = 0,
    @SerialName("season_sequence_number") val seasonSequenceNumber: Int = 0,
    @SerialName("season_display_number") val seasonDisplayNumber: String = "",
    @SerialName("number_of_episodes") val numberOfEpisodes: Int? = null,
    @SerialName("audio_locales") val audioLocales: List<String> = emptyList(),
    @SerialName("is_subbed") val isSubbed: Boolean = false,
    @SerialName("is_dubbed") val isDubbed: Boolean = false,
)

@Serializable
internal data class EpisodeDto(
    val id: String = "",
    val title: String = "",
    @SerialName("series_id") val seriesId: String = "",
    @SerialName("series_title") val seriesTitle: String = "",
    @SerialName("season_id") val seasonId: String = "",
    @SerialName("season_number") val seasonNumber: Int? = null,
    val episode: String = "",
    @SerialName("episode_number") val episodeNumber: Int? = null,
    @SerialName("sequence_number") val sequenceNumber: Double = 0.0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val description: String = "",
    val images: ImagesDto = ImagesDto(),
    @SerialName("is_premium_only") val isPremiumOnly: Boolean = false,
    @SerialName("episode_air_date") val airDate: String = "",
)

@Serializable
internal data class PlayheadDto(
    @SerialName("content_id") val contentId: String = "",
    val playhead: Long = 0,
    @SerialName("fully_watched") val fullyWatched: Boolean = false,
)

@Serializable
internal data class HistoryEntryDto(
    val id: String = "",
    @SerialName("parent_id") val parentId: String = "",
    @SerialName("date_played") val datePlayed: String = "",
    val playhead: Long = 0,
    @SerialName("fully_watched") val fullyWatched: Boolean = false,
    val panel: PanelDto? = null,
)

@Serializable
internal data class WatchlistEntryDto(
    val panel: PanelDto? = null,
    val playhead: Long = 0,
    @SerialName("fully_watched") val fullyWatched: Boolean = false,
    @SerialName("never_watched") val neverWatched: Boolean = false,
    @SerialName("is_favorite") val isFavorite: Boolean = false,
)

@Serializable
internal data class WatchlistStatusDto(
    val id: String = "",
    @SerialName("is_favorite") val isFavorite: Boolean = false,
)

@Serializable
internal data class MultiProfileDto(
    val profiles: List<ProfileDto> = emptyList(),
)

@Serializable
internal data class ProfileDto(
    @SerialName("profile_id") val profileId: String = "",
    @SerialName("profile_name") val profileName: String = "",
    val avatar: String = "",
    @SerialName("is_primary") val isPrimary: Boolean = false,
    @SerialName("is_selected") val isSelected: Boolean = false,
    @SerialName("is_pin_protected") val isPinProtected: Boolean = false,
    @SerialName("can_switch") val canSwitch: Boolean = true,
    @SerialName("preferred_content_audio_language") val preferredAudio: String? = null,
)

@Serializable
internal data class AddWatchlistBody(@SerialName("content_id") val contentId: String)

@Serializable
internal data class UpNextEntryDto(
    val panel: PanelDto? = null,
    val playhead: Long = 0,
    @SerialName("fully_watched") val fullyWatched: Boolean = false,
    @SerialName("never_watched") val neverWatched: Boolean = false,
)

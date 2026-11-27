package dev.emil.hikari.core.api.dto

import dev.emil.hikari.core.model.Artwork
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.ImageSource
import dev.emil.hikari.core.model.Playhead
import dev.emil.hikari.core.model.Profile
import dev.emil.hikari.core.model.Season
import dev.emil.hikari.core.model.SeriesDetail
import dev.emil.hikari.core.model.SeriesSummary

internal fun List<List<ImageDto>>.toArtwork(): Artwork =
    Artwork(flatten().filter { it.source.startsWith("https://") }.map { ImageSource(it.source, it.width, it.height) })

internal fun PanelDto.toSeriesSummary(): SeriesSummary = SeriesSummary(
    id = id,
    title = title,
    description = description,
    posterTall = images.posterTall.toArtwork(),
    posterWide = images.posterWide.toArtwork(),
    episodeCount = seriesMetadata?.episodeCount,
    seasonCount = seriesMetadata?.seasonCount,
    isSimulcast = seriesMetadata?.isSimulcast ?: false,
    audioLocales = seriesMetadata?.audioLocales.orEmpty(),
    subtitleLocales = seriesMetadata?.subtitleLocales.orEmpty(),
    maturityRatings = seriesMetadata?.maturityRatings.orEmpty(),
)

internal fun PanelDto.toEpisode(): Episode? {
    val meta = episodeMetadata ?: return null
    return Episode(
        id = id,
        seriesId = meta.seriesId,
        seasonId = meta.seasonId,
        seriesTitle = meta.seriesTitle,
        title = title,
        episodeNumber = meta.episode.ifBlank { meta.episodeNumber?.toString().orEmpty() },
        sequenceNumber = meta.sequenceNumber,
        durationMs = meta.durationMs,
        description = description,
        thumbnail = images.thumbnail.toArtwork(),
        isPremiumOnly = meta.isPremiumOnly,
        seasonNumber = meta.seasonNumber,
        airDate = meta.airDate,
        canonicalId = meta.versions.canonicalGuid(),
        audioLocale = meta.audioLocale,
    )
}

internal fun SeriesDto.toSummary(): SeriesSummary = SeriesSummary(
    id = id,
    title = title,
    description = extendedDescription.ifBlank { description },
    posterTall = images.posterTall.toArtwork(),
    posterWide = images.posterWide.toArtwork(),
    episodeCount = episodeCount,
    seasonCount = seasonCount,
    isSimulcast = isSimulcast,
    audioLocales = audioLocales,
    subtitleLocales = subtitleLocales,
    maturityRatings = maturityRatings,
)

internal fun SeriesDto.toDetail(): SeriesDetail = SeriesDetail(
    summary = toSummary(),
    launchYear = launchYear,
    contentProvider = contentProvider,
    keywords = keywords,
)

internal fun SeasonDto.toSeason(): Season = Season(
    id = id,
    seriesId = seriesId,
    title = title,
    seasonNumber = if (seasonSequenceNumber > 0) seasonSequenceNumber else seasonNumber,
    displayNumber = seasonDisplayNumber,
    episodeCount = numberOfEpisodes,
    audioLocales = audioLocales,
    isSubbed = isSubbed,
    isDubbed = isDubbed,
)

internal fun EpisodeDto.toEpisode(): Episode = Episode(
    id = id,
    seriesId = seriesId,
    seasonId = seasonId,
    seriesTitle = seriesTitle,
    title = title,
    episodeNumber = episode.ifBlank { episodeNumber?.toString().orEmpty() },
    sequenceNumber = sequenceNumber,
    durationMs = durationMs,
    description = description,
    thumbnail = images.thumbnail.toArtwork(),
    isPremiumOnly = isPremiumOnly,
    seasonNumber = seasonNumber,
    airDate = airDate,
)

internal fun PlayheadDto.toPlayhead() = Playhead(contentId, playhead, fullyWatched)

internal const val AVATAR_BASE = "https://static.crunchyroll.com/assets/avatar/170x170/"

internal fun ProfileDto.toProfile() = Profile(
    id = profileId,
    name = profileName,
    avatarUrl = avatar.takeIf { it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c in "-_." } }
        ?.let { AVATAR_BASE + it },
    isPrimary = isPrimary,
    isSelected = isSelected,
    isPinProtected = isPinProtected,
    canSwitch = canSwitch,
    preferredAudioLocale = preferredAudio?.takeIf { it.matches(Regex("^[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,4})?$")) },
)

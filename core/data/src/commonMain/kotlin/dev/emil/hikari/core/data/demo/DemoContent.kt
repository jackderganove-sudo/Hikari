package dev.emil.hikari.core.data.demo

import dev.emil.hikari.core.model.Artwork
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.ImageSource
import dev.emil.hikari.core.model.Playhead
import dev.emil.hikari.core.model.Season
import dev.emil.hikari.core.model.SeriesDetail
import dev.emil.hikari.core.model.SeriesSummary

/**
 * Invented sample catalogue for the demo mode. No real titles, no service artwork:
 * images are `demo://art/{kind}/{hue}/{variant}` URIs rendered procedurally by the app.
 */
object DemoContent {
    const val SCHEME = "demo"

    fun art(kind: String, hue: Int, variant: Int, w: Int, h: Int): Artwork =
        Artwork(listOf(ImageSource("$SCHEME://art/$kind/$hue/$variant", w, h)))

    private data class Spec(
        val title: String,
        val description: String,
        val hue: Int,
        val seasons: Int,
        val episodesPerSeason: Int,
        val year: Int,
        val simulcast: Boolean = false,
        val dubbed: Boolean = true,
    )

    private val specs = listOf(
        Spec("Sternenpfad", "Eine junge Kartografin folgt einer Linie aus Licht, die nur nachts am Himmel erscheint.", 265, 2, 12, 2024, simulcast = true),
        Spec("Laternenstadt", "In einer Stadt ohne Sonne halten Laternenwächter die Dunkelheit in Schach.", 32, 3, 10, 2022),
        Spec("Nebelkap", "Ein Leuchtturm, ein Geheimnis und ein Sommer, der nicht enden will.", 195, 1, 13, 2025, simulcast = true),
        Spec("Mondhafen", "Schmuggler, Diplomaten und ein Hafen, der nur bei Vollmond existiert.", 220, 2, 11, 2023),
        Spec("Kirschfeuer", "Zwei rivalisierende Feuerwerksfamilien und ein Festival, das alles entscheidet.", 345, 1, 12, 2025, dubbed = false),
        Spec("Glasgarten", "Eine Botanikerin züchtet Pflanzen aus Glas – und eine davon spricht.", 150, 2, 8, 2021),
        Spec("Funkenreiter", "Rennen auf Blitzen über einer schwebenden Inselkette.", 50, 1, 24, 2024, simulcast = true),
        Spec("Tiefenecho", "Ein U-Boot-Team empfängt ein Signal aus einer Zeit vor der Zeit.", 205, 2, 12, 2020),
        Spec("Papierdrachen", "Origami wird lebendig, wenn man es mit dem richtigen Wunsch faltet.", 10, 1, 12, 2023, dubbed = false),
        Spec("Aurora-Akademie", "Die Schule für Wetterzauberei nimmt jedes Jahr nur sieben Schüler auf.", 175, 3, 12, 2019),
        Spec("Schattenpost", "Briefträger zwischen der Welt der Lebenden und der Träume.", 285, 1, 10, 2025),
        Spec("Bernsteinzug", "Ein Zug, der nie anhält, und seine Passagiere, die nie aussteigen.", 40, 2, 9, 2022),
    )

    private fun seriesId(i: Int) = "DEMO-S%02d".fmt(i)
    private fun seasonId(i: Int, s: Int) = "DEMO-S%02d-T%d".fmt(i, s)
    private fun episodeId(i: Int, s: Int, e: Int) = "DEMO-S%02d-T%d-E%02d".fmt(i, s, e)

    val series: List<SeriesSummary> = specs.mapIndexed { i, s ->
        SeriesSummary(
            id = seriesId(i),
            title = s.title,
            description = s.description,
            posterTall = art("poster", s.hue, i, 600, 900),
            posterWide = art("wide", s.hue, i, 1280, 720),
            episodeCount = s.seasons * s.episodesPerSeason,
            seasonCount = s.seasons,
            isSimulcast = s.simulcast,
            audioLocales = if (s.dubbed) listOf("ja-JP", "de-DE") else listOf("ja-JP"),
            subtitleLocales = listOf("de-DE", "en-US"),
            maturityRatings = listOf("12"),
        )
    }

    fun detail(id: String): SeriesDetail? {
        val i = series.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
        return SeriesDetail(series[i], launchYear = specs[i].year, contentProvider = "Demo-Studio", keywords = listOf("Demo"))
    }

    fun seasons(id: String): List<Season> {
        val i = series.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return emptyList()
        val spec = specs[i]
        return (1..spec.seasons).map { s ->
            Season(
                id = seasonId(i, s),
                seriesId = id,
                title = if (s == 1) spec.title else "${spec.title} – Staffel $s",
                seasonNumber = s,
                displayNumber = "$s",
                episodeCount = spec.episodesPerSeason,
                audioLocales = series[i].audioLocales,
                isSubbed = true,
                isDubbed = spec.dubbed,
            )
        }
    }

    private val episodeTitles = listOf(
        "Der erste Funke", "Ein Weg ohne Karte", "Stimmen im Nebel", "Das verschlossene Tor", "Mitternachtsmarkt",
        "Unter falscher Flagge", "Spiegelwasser", "Die stille Glocke", "Ein Versprechen aus Asche", "Rückkehr",
        "Ferne Signale", "Das letzte Licht", "Schwellenzeit",
    )

    fun episodes(seasonId: String): List<Episode> {
        val (i, s) = parseSeason(seasonId) ?: return emptyList()
        val spec = specs[i]
        return (1..spec.episodesPerSeason).map { e ->
            val n = (s - 1) * spec.episodesPerSeason + e
            Episode(
                id = episodeId(i, s, e),
                seriesId = seriesId(i),
                seasonId = seasonId,
                seriesTitle = spec.title,
                title = episodeTitles[(e - 1 + i) % episodeTitles.size],
                episodeNumber = "$e",
                sequenceNumber = e.toDouble(),
                durationMs = (22 + (n % 3)) * 60_000L + 30_000L,
                description = "Folge $e von ${spec.title}. Beispieltext für den Demo-Modus.",
                thumbnail = art("thumb", (spec.hue + e * 9) % 360, i * 100 + e, 640, 360),
                isPremiumOnly = e > 3,
                seasonNumber = s,
            )
        }
    }

    /** Fixed progress so the demo shows bars in various states. */
    fun playhead(episode: Episode): Playhead? {
        val parts = parseEpisode(episode.id) ?: return null
        val (i, s, e) = parts
        if (s != 1) return null
        val seconds = episode.durationMs / 1000
        return when {
            i % 3 == 0 && e <= 3 -> Playhead(episode.id, seconds, fullyWatched = true)
            i % 3 == 0 && e == 4 -> Playhead(episode.id, seconds * 2 / 5, fullyWatched = false)
            i % 3 == 1 && e == 1 -> Playhead(episode.id, seconds * 3 / 4, fullyWatched = false)
            else -> null
        }
    }

    val initialWatchlist: Set<String> = setOf(seriesId(1), seriesId(4), seriesId(6), seriesId(9))

    private fun parseSeason(id: String): Pair<Int, Int>? {
        val m = Regex("""^DEMO-S(\d{2})-T(\d+)$""").find(id) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    private fun parseEpisode(id: String): Triple<Int, Int, Int>? {
        val m = Regex("""^DEMO-S(\d{2})-T(\d+)-E(\d{2})$""").find(id) ?: return null
        return Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }

    private fun String.fmt(vararg args: Int): String {
        var i = 0
        return Regex("%0?(\\d?)d").replace(this) { m ->
            val width = m.groupValues[1].toIntOrNull() ?: 0
            args[i++].toString().padStart(width, '0')
        }
    }
}

package dev.emil.hikari.core.api

/**
 * Invented fixture data shaped like content/v2 responses. Titles, IDs and URLs are
 * placeholders; adjust shapes with the debug "API-Struktur" screen after a real login.
 */
object Fixtures {
    private fun img(type: String, w: Int, h: Int) =
        """{"source":"https://img.example.invalid/$type-$w.jpg","width":$w,"height":$h,"type":"$type"}"""

    private val seriesImages = """{"poster_tall":[[${img("poster_tall", 240, 360)},${img("poster_tall", 600, 900)}]],
        |"poster_wide":[[${img("poster_wide", 640, 360)},${img("poster_wide", 1280, 720)}]]}""".trimMargin()

    // shape verified against real browse / cms/objects responses (2026-11-23, keys only)
    private fun seriesPanel(id: String, title: String) = """{"id":"$id","type":"series","title":"$title",
        |"description":"Beschreibung $title","slug":"","slug_title":"x","channel_id":"crunchyroll","external_id":"SRZ.$id",
        |"linked_resource_key":"cms:/series/$id","last_public":"2026-01-01T00:00:00Z","new":false,
        |"promo_title":"","promo_description":"","images":$seriesImages,
        |"images_localized":{"hero_background":{"behavior":"x","locale":"de-DE","url":"https://img.example.invalid/hero.jpg"}},
        |"rating":{"average":"4.8","total":10},
        |"series_metadata":{"episode_count":24,"season_count":2,"is_simulcast":true,"is_dubbed":true,"is_subbed":true,
        |"is_mature":false,"mature_blocked":false,"series_launch_year":2024,"extended_description":"Lang $title",
        |"availability_status":"available","availability_notes":"","linked_guid":"","tenant_categories":["Action"],
        |"audio_locales":["ja-JP","de-DE"],"subtitle_locales":["de-DE"],"maturity_ratings":["12"],"new_field":{"a":1}}}""".trimMargin()

    val cmsObjects = """{"total":2,"data":[${seriesPanel("SERIES0002", "Laternenstadt")},${seriesPanel("SERIES0003", "Nebelkap")}]}"""

    private fun episodePanel(id: String, seriesId: String, seriesTitle: String, n: Int) = """{"id":"$id","type":"episode",
        |"title":"Folge $n","description":"","images":{"thumbnail":[[${img("thumbnail", 320, 180)}]]},
        |"episode_metadata":{"series_id":"$seriesId","series_title":"$seriesTitle","season_id":"SEASON0001",
        |"season_number":1,"episode":"$n","episode_number":$n,"sequence_number":$n,"duration_ms":1440000,"is_premium_only":true}}""".trimMargin()

    val browse = """{"total":2,"data":[${seriesPanel("SERIES0001", "Sternenpfad")},${seriesPanel("SERIES0002", "Laternenstadt")},
        |{"id":"MOVIE00001","type":"movie_listing","title":"Film"}],"meta":{}}""".trimMargin()

    val search = """{"total":2,"data":[{"type":"top_results","count":1,"items":[${seriesPanel("SERIES0009", "Top")}]},
        |{"type":"series","count":2,"items":[${seriesPanel("SERIES0001", "Sternenpfad")},${seriesPanel("SERIES0003", "Nebelkap")}]}]}""".trimMargin()

    val searchEmpty = """{"total":0,"data":[]}"""

    // series / seasons / episodes: shapes verified against real cms responses (keys only)
    val series = """{"total":1,"meta":{},"data":[{"id":"SERIES0001","title":"Sternenpfad","description":"kurz","slug":"","slug_title":"x",
        |"channel_id":"crunchyroll","media_count":24,"season_tags":[],"seo_title":"","seo_description":"","is_dubbed":true,"is_subbed":true,
        |"is_mature":false,"mature_blocked":false,"availability_status":"available","availability_notes":"",
        |"extended_description":"Eine lange Beschreibung.","images":$seriesImages,"episode_count":24,"season_count":2,
        |"is_simulcast":false,"audio_locales":["ja-JP"],"subtitle_locales":["de-DE","en-US"],"maturity_ratings":["12"],
        |"series_launch_year":2024,"content_provider":"Beispielstudio","keywords":["Abenteuer"]}]}""".trimMargin()

    val seasons = """{"total":2,"meta":{"versions_considered":true},"data":[
        |{"id":"SEASON0002","series_id":"SERIES0001","title":"Sternenpfad Staffel 2","season_number":2,"season_sequence_number":2,
        |"season_display_number":"2","number_of_episodes":12,"is_subbed":true,"is_dubbed":false},
        |{"id":"SEASON0001","title":"Sternenpfad","identifier":"x","is_complete":true,"season_tags":[],"versions":[],"images":{},"audio_locale":"ja-JP","season_number":1,"season_sequence_number":1,"season_display_number":"1",
        |"number_of_episodes":12,"is_subbed":true,"is_dubbed":true,"audio_locales":["ja-JP","de-DE"]}]}""".trimMargin()

    val episodes = """{"total":2,"meta":{"versions_considered":true},"data":[
        |{"id":"EPISODE002","title":"Zweite Folge","series_id":"SERIES0001","series_title":"Sternenpfad","season_id":"SEASON0001",
        |"season_number":1,"episode":"2","episode_number":2,"sequence_number":2,"duration_ms":1420000,
        |"images":{"thumbnail":[[${img("thumbnail", 320, 180)},${img("thumbnail", 1280, 720)}]]},"is_premium_only":true,
        |"next_episode_id":"EPISODE003","next_episode_title":"x","listing_id":"","media_type":"episode","hd_flag":true,"versions":[],
        |"episode_air_date":"2024-01-01T00:00:00Z","upload_date":"2024-01-01T00:00:00Z","available_date":null,"premium_date":null},
        |{"id":"EPISODE001","title":"Erste Folge","series_id":"SERIES0001","season_id":"SEASON0001",
        |"episode":"1","episode_number":1,"sequence_number":1,"duration_ms":1400000,"images":{"thumbnail":[[]]}}]}""".trimMargin()

    val playheads = """{"total":2,"data":[
        |{"content_id":"EPISODE001","playhead":1400,"fully_watched":true,"last_modified":"2026-01-01T00:00:00Z"},
        |{"content_id":"EPISODE002","playhead":710,"fully_watched":false,"last_modified":"2026-01-02T00:00:00Z"}]}""".trimMargin()

    val watchlist = """{"total":2,"data":[
        |{"panel":${episodePanel("EPISODE101", "SERIES0002", "Laternenstadt", 3)},"new":false,"playhead":420,"fully_watched":false,"never_watched":false,"is_favorite":false},
        |{"panel":${seriesPanel("SERIES0003", "Nebelkap")},"playhead":0,"fully_watched":false,"never_watched":true,"new":false,"is_favorite":false},
        |{"panel":null}],"meta":{"total_before_filter":3}}""".trimMargin()

    val history = """{"total":2,"data":[
        |{"id":"EPISODE201","parent_id":"SERIES0004","parent_type":"series","date_played":"2026-11-01T10:00:00Z",
        |"playhead":300,"fully_watched":false,"panel":${episodePanel("EPISODE201", "SERIES0004", "Mondhafen", 5)}},
        |{"id":"EPISODE202","date_played":"2026-11-01T09:00:00Z","playhead":10,"fully_watched":false}]}""".trimMargin()

    val watchlistStatusPresent = """{"total":1,"data":[{"id":"SERIES0001","is_favorite":false,"date_added":"2026-01-01"}]}"""
    val watchlistStatusAbsent = """{"total":0,"data":[]}"""

    // shape verified against real accounts/v1/me/multiprofile (keys only)
    val profiles = """{"tier_max_profiles":5,"max_profiles":5,"profiles":[
        |{"profile_id":"profile-a","profile_name":"Haupt","avatar":"0001-test-avatar.png","wallpaper":"w.png","username":"",
        |"email":"","is_primary":true,"is_selected":true,"is_pin_protected":true,"can_switch":true,"profile_type":"standard",
        |"maturity_rating":"M3","manga_maturity_rating":"M3","extended_maturity_rating":{"UN":"M3"},"age_consent":true,
        |"do_not_sell":false,"prefer_closed_captions":false,"prefer_description_audio_role":false,
        |"preferred_communication_language":"de-DE","preferred_content_audio_language":"ja-JP","preferred_content_subtitle_language":"de-DE"},
        |{"profile_id":"profile-b","profile_name":"Zweit","avatar":"../../evil","is_primary":false,"is_selected":false,
        |"is_pin_protected":false,"can_switch":true,"preferred_content_audio_language":"de-DE; DROP"}]}""".trimMargin()
}

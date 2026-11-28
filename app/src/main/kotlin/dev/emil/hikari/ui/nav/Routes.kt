package dev.emil.hikari.ui.nav

import kotlinx.serialization.Serializable

@Serializable data object HomeRoute

@Serializable data object SearchRoute

@Serializable data object LibraryRoute

@Serializable data object SettingsRoute

@Serializable data object ApiShapesRoute

@Serializable data object LicensesRoute

/**
 * Detail screen. Title and artwork are passed along so the header can render (and the
 * shared element can land) before the network answers. [sharedKey] identifies the card
 * the user tapped, as the same series may appear in several rows.
 */
@Serializable
data class DetailRoute(
    val seriesId: String,
    val title: String,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val sharedKey: String? = null,
    /** Season to open first (e.g. the season of a "continue watching" episode). */
    val seasonId: String? = null,
)

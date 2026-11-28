package dev.emil.hikari.ui.nav

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.emil.hikari.R
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.debug.BuildDebugTools
import dev.emil.hikari.ui.components.LocalNavAnimatedScope
import dev.emil.hikari.ui.components.LocalSharedTransitionScope
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.detail.DetailScreen
import dev.emil.hikari.ui.home.HomeScreen
import dev.emil.hikari.ui.library.LibraryScreen
import dev.emil.hikari.ui.login.LoginScreen
import dev.emil.hikari.ui.pin.PinLockScreen
import dev.emil.hikari.ui.profiles.ProfilesScreen
import dev.emil.hikari.ui.search.SearchScreen
import dev.emil.hikari.ui.settings.SettingsScreen
import dev.emil.hikari.ui.theme.HikariMotion
import dev.emil.hikari.ui.theme.HikariTheme
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlin.reflect.KClass
import org.koin.compose.viewmodel.koinViewModel

val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

@Composable
fun HikariRoot(vm: RootViewModel = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val current = settings ?: return

    HikariTheme(current) {
        val motion = LocalHikariMotion.current
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = state,
                contentKey = { s ->
                    when (s) {
                        SessionState.Restoring -> "restoring"
                        is SessionState.SignedOut -> "login"
                        is SessionState.ChoosingProfile -> "profiles"
                        is SessionState.PinRequired -> "pin:${s.profile.id}"
                        else -> "main:${s.owner?.key}"
                    }
                },
                transitionSpec = {
                    (fadeIn(motion.effects()) + scaleIn(motion.spatialSlow(), initialScale = if (motion.isFull) 0.92f else 1f))
                        .togetherWith(fadeOut(motion.effects()) + scaleOut(motion.effects(), targetScale = if (motion.isFull) 1.06f else 1f))
                },
                label = "root",
            ) { s ->
                when (s) {
                    SessionState.Restoring -> Box(Modifier.fillMaxSize())
                    is SessionState.SignedOut -> LoginScreen(reason = s.reason)
                    is SessionState.ChoosingProfile -> ProfilesScreen(s.profiles)
                    is SessionState.PinRequired -> PinLockScreen(s)
                    is SessionState.SignedIn, SessionState.Demo -> MainScaffold(isDemo = s == SessionState.Demo)
                }
            }
        }
    }
}

private data class Tab(val route: Any, val routeClass: KClass<*>, val label: Int, val icon: ImageVector, val selectedIcon: ImageVector)

private val tabs = listOf(
    Tab(HomeRoute, HomeRoute::class, R.string.nav_home, Icons.Outlined.Home, Icons.Rounded.Home),
    Tab(SearchRoute, SearchRoute::class, R.string.nav_search, Icons.Outlined.Search, Icons.Rounded.Search),
    Tab(LibraryRoute, LibraryRoute::class, R.string.nav_library, Icons.Outlined.VideoLibrary, Icons.Rounded.VideoLibrary),
    Tab(SettingsRoute, SettingsRoute::class, R.string.nav_profile, Icons.Outlined.Person, Icons.Rounded.Person),
)

@Composable
private fun MainScaffold(isDemo: Boolean) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val motion = LocalHikariMotion.current
    val entry by nav.currentBackStackEntryAsState()
    val destination = entry?.destination
    val showBar = destination == null || tabs.any { destination.hasRoute(it.routeClass) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val wide = with(density) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() } >= 600.dp

    AniListLoginResults(snackbar)
    CompositionLocalProvider(LocalSnackbar provides snackbar) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (!wide) {
                    AnimatedVisibility(
                        visible = showBar,
                        enter = slideInVertically(motion.spatial()) { it } + fadeIn(motion.effects()),
                        exit = slideOutVertically(motion.spatial()) { it } + fadeOut(motion.effects()),
                    ) {
                        NavigationBar {
                            tabs.forEach { tab ->
                                val selected = destination?.hasRoute(tab.routeClass) == true
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { nav.switchTab(tab.route) },
                                    icon = { TabIcon(tab, selected) },
                                    label = { Text(stringResource(tab.label)) },
                                )
                            }
                        }
                    }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide && showBar) {
                    NavigationRail {
                        tabs.forEach { tab ->
                            val selected = destination?.hasRoute(tab.routeClass) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { nav.switchTab(tab.route) },
                                icon = { TabIcon(tab, selected) },
                                label = { Text(stringResource(tab.label)) },
                            )
                        }
                    }
                }
                MainNavHost(nav, isDemo, motion, Modifier.weight(1f))
            }
        }
    }
}

/** Result of an AniList login that came back through the browser redirect. */
@Composable
private fun AniListLoginResults(snackbar: SnackbarHostState) {
    val coordinator = org.koin.compose.koinInject<dev.emil.hikari.anilist.AniListCoordinator>()
    val res = androidx.compose.ui.platform.LocalResources.current
    androidx.compose.runtime.LaunchedEffect(coordinator) {
        coordinator.loginResults.collect { r ->
            val text = when (r) {
                is dev.emil.hikari.core.data.anilist.AniListService.LoginResult.Success -> res.getString(R.string.anilist_login_success, r.userName)
                dev.emil.hikari.core.data.anilist.AniListService.LoginResult.StateMismatch -> res.getString(R.string.anilist_login_state)
                is dev.emil.hikari.core.data.anilist.AniListService.LoginResult.Failed -> res.getString(R.string.anilist_login_failed)
            }
            snackbar.showSnackbar(text)
        }
    }
}

@Composable
private fun TabIcon(tab: Tab, selected: Boolean) {
    Icon(
        if (selected) tab.selectedIcon else tab.icon,
        contentDescription = null,
        modifier = Modifier.hikariGlow(RoundedCornerShape(50), active = selected, radius = 12.dp),
    )
}

private fun NavHostController.switchTab(route: Any) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun MainNavHost(nav: NavHostController, isDemo: Boolean, motion: HikariMotion, modifier: Modifier) {
    SharedTransitionLayout(modifier) {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            NavHost(
                navController = nav,
                startDestination = HomeRoute,
                enterTransition = { tabEnter(motion) },
                exitTransition = { fadeOut(motion.effects()) },
                popEnterTransition = { tabEnter(motion) },
                popExitTransition = { fadeOut(motion.effects()) },
            ) {
                composable<HomeRoute> {
                    CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                        HomeScreen(isDemo = isDemo, onOpenSeries = { nav.navigate(it) })
                    }
                }
                composable<SearchRoute> {
                    CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                        SearchScreen(onOpenSeries = { nav.navigate(it) })
                    }
                }
                composable<LibraryRoute> {
                    CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                        LibraryScreen(onOpenSeries = { nav.navigate(it) })
                    }
                }
                composable<SettingsRoute> {
                    CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                        SettingsScreen(isDemo = isDemo, onOpenApiShapes = { nav.navigate(ApiShapesRoute) }, onOpenSeries = { nav.navigate(it) }, onOpenLicenses = { nav.navigate(LicensesRoute) })
                    }
                }
                composable<DetailRoute>(
                    enterTransition = { detailEnter(motion) },
                    exitTransition = { detailExit(motion) },
                    popEnterTransition = { fadeIn(motion.effects()) },
                    popExitTransition = { detailExit(motion) },
                ) { backStackEntry ->
                    CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                        DetailScreen(route = backStackEntry.toRoute(), onBack = { nav.popBackStack() })
                    }
                }
                composable<LicensesRoute> {
                    dev.emil.hikari.ui.about.LicensesScreen(onBack = { nav.popBackStack() })
                }
                if (BuildDebugTools.available) {
                    composable<ApiShapesRoute> {
                        BuildDebugTools.ApiShapesScreen(onBack = { nav.popBackStack() })
                    }
                }
            }
        }
    }
}

private fun tabEnter(motion: HikariMotion): EnterTransition =
    fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = if (motion.isFull) 0.97f else 1f)

private fun detailEnter(motion: HikariMotion): EnterTransition =
    if (motion.isReduced) fadeIn(motion.effects())
    else fadeIn(motion.effects()) + slideInHorizontally(motion.spatial()) { it / 6 }

private fun detailExit(motion: HikariMotion): ExitTransition =
    if (motion.isReduced) fadeOut(motion.effects())
    else fadeOut(motion.effects()) + slideOutHorizontally(motion.spatial()) { it / 6 }

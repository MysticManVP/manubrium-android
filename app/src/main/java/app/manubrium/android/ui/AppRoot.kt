package app.manubrium.android.ui

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import app.manubrium.android.ui.components.focusRing
import app.manubrium.android.ui.components.pressScale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Graph
import app.manubrium.android.ui.components.Icons
import app.manubrium.android.ui.nav.*
import app.manubrium.android.ui.player.PlayerScreen
import app.manubrium.android.ui.screens.*
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** For the poster that flies from a card to its page. Null where there is nothing to fly between. */
val LocalSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalScreenScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

private class Tab(val name: String, val icon: ImageVector, val route: Any)

private val TABS = listOf(
    Tab("Home", Icons.Home, HomeRoute),
    Tab("Library", Icons.Library, LibraryRoute()),
    Tab("Search", Icons.Search, SearchRoute),
    Tab("Add", Icons.Plus, RequestsRoute()),
    Tab("Downloads", Icons.Download, DownloadsRoute),
)

/** Add is only there for people who may request something, and nothing is downloaded to a TV. */
@Composable
private fun tabs(graph: Graph): List<Tab> {
    val can by graph.requests.allowed.collectAsStateWithLifecycle()
    val m = LocalMetrics.current
    // the rail of a phone on its side has no room for a fifth; there it is in the accounts menu
    return TABS.filter { if (it.route is RequestsRoute) can.any && !(m.short && !m.compact) else it.route != DownloadsRoute || !m.tv }
}

@Composable
fun AppRoot(graph: Graph, inPictureInPicture: Boolean, playerShowing: MutableState<Boolean>) {
    val context = LocalContext.current
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val tv = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) }
    val metrics = remember(size, density, tv) { with(density) { Metrics.of(DpSize(size.width.toDp(), size.height.toDp()), tv) } }
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    ManubriumTheme(metrics, settings.reduceMotion) {
        Box(Modifier.fillMaxSize().background(Bg)) {
            val account by graph.accounts.active.collectAsStateWithLifecycle()
            var adding by rememberSaveable { mutableStateOf(false) }
            LockGate(graph) {
                when {
                    account == null -> SignInScreen(graph, false) {}
                    adding -> {
                        BackHandler { adding = false }
                        val before = remember { account?.key }
                        LaunchedEffect(account?.key) { if (account?.key != before) adding = false }
                        SignInScreen(graph, true) { adding = false }
                    }
                    // a different account starts afresh at Home
                    else -> key(account?.key) { SignedIn(graph, inPictureInPicture, playerShowing) { adding = true } }
                }
            }
        }
    }
}

@Composable
private fun SignedIn(graph: Graph, inPictureInPicture: Boolean, playerShowing: MutableState<Boolean>, onAddAccount: () -> Unit) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    var sheet by remember { mutableStateOf<AppSheet?>(null) }
    var menu by remember { mutableStateOf<Navigator.Step.ItemMenu?>(null) }
    val metrics = LocalMetrics.current

    LaunchedEffect(nav) {
        graph.navigator.steps.collect { step ->
            when (step) {
                is Navigator.Step.To -> {
                    if (step.tab) playerShowing.value = false
                    if (step.tab) nav.tab(step.route) else nav.navigate(step.route) { launchSingleTop = true }
                }
                Navigator.Step.Back -> if (playerShowing.value) playerShowing.value = false else nav.popBackStack()
                Navigator.Step.Player -> playerShowing.value = true
                is Navigator.Step.Open -> sheet = step.sheet
                is Navigator.Step.ItemMenu -> menu = step
            }
        }
    }
    LaunchedEffect(Unit) {
        graph.notices.collect { n ->
            snackbar.currentSnackbarData?.dismiss()
            launch {
                val showing = launch {
                    if (snackbar.showSnackbar(n.text, n.action, duration = SnackbarDuration.Indefinite) == SnackbarResult.ActionPerformed) n.onAction?.invoke()
                }
                delay(n.durationMs)
                showing.cancel()
            }
        }
    }
    // the player went away by itself (stopped from a remote, last episode over)
    val playback by graph.playback.state.collectAsStateWithLifecycle()
    LaunchedEffect(playback.active) { if (!playback.active) playerShowing.value = false }

    Box(Modifier.fillMaxSize()) {
        if (!inPictureInPicture) {
            if (metrics.compact) {
                Column {
                    Box(Modifier.weight(1f)) { Screens(graph, nav) }
                    StatusBars(graph)
                    BarText(if (tabs(graph).size > 4) 1.15f else 1.3f) { BottomBar(graph, nav) }
                }
            } else {
                Row {
                    BarText { SideRail(graph, nav) }
                    Column(Modifier.weight(1f)) {
                        Box(Modifier.weight(1f)) { Screens(graph, nav) }
                        StatusBars(graph)
                    }
                }
            }
        }
        if (playerShowing.value) PlayerScreen(graph, inPictureInPicture) { playerShowing.value = false }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (metrics.compact && !playerShowing.value) 72.dp else 16.dp))
    }
    when (sheet) {
        AppSheet.Accounts -> AccountsSheet(graph, onAddAccount) { sheet = null }
        AppSheet.Together -> TogetherSheet(graph) { sheet = null }
        AppSheet.Devices -> DevicesSheet(graph) { sheet = null }
        null -> {}
    }
    menu?.let { ItemMenuSheet(graph, it.item, it.inContinueWatching) { menu = null } }
}

private fun NavHostController.tab(route: Any) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun Screens(graph: Graph, nav: NavHostController) {
    val time = if (LocalReducedMotion.current) 0 else 200
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedScope provides if (LocalReducedMotion.current) null else this) {
            NavHost(nav, HomeRoute, Modifier.fillMaxSize(), enterTransition = { fadeIn(tween(time)) }, exitTransition = { fadeOut(tween(time)) }) {
                composable<HomeRoute> { Place { HomeScreen(graph) } }
                composable<LibraryRoute> { e -> Place { LibraryScreen(graph, e.toRoute<LibraryRoute>().id) } }
                composable<SearchRoute> { Place { SearchScreen(graph) } }
                composable<DownloadsRoute> { Place { DownloadsScreen(graph) } }
                composable<SettingsRoute> { Place { SettingsScreen(graph) } }
                composable<StatsRoute> { Place { StatsScreen(graph) } }
                composable<RemoteRoute> { Place { RemoteScreen(graph) } }
                composable<DetailsRoute> { e -> Place { e.toRoute<DetailsRoute>().let { DetailsScreen(graph, it.id, it.seasonId, it.rowKey) } } }
                composable<PersonRoute> { e -> Place { PersonScreen(graph, e.toRoute<PersonRoute>().id) } }
                composable<RequestsRoute> { e -> Place { RequestsScreen(graph, e.toRoute<RequestsRoute>().term) } }
                composable<PlaylistsRoute> { Place { PlaylistsScreen(graph) } }
                composable<PlaylistRoute> { e -> Place { PlaylistScreen(graph, e.toRoute<PlaylistRoute>().id) } }
            }
        }
    }
}

@Composable
private fun AnimatedVisibilityScope.Place(content: @Composable () -> Unit) = CompositionLocalProvider(LocalScreenScope provides this, content = content)

@Composable
private fun NavHostController.isAt(tab: Tab): Boolean {
    val entry by currentBackStackEntryAsState()
    return entry?.destination?.hierarchy?.any { it.hasRoute(tab.route::class) } == true
}

@Composable
private fun TabIcon(graph: Graph, tab: Tab) {
    val coming = if (tab.route == DownloadsRoute) {
        graph.downloads.list.collectAsStateWithLifecycle().value.count { it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued }
    } else 0
    BadgedBox(badge = { if (coming > 0) Badge(containerColor = Accent, contentColor = Ink) { Text("$coming") } }) { Icon(tab.icon, null, Modifier.size(24.dp)) }
}

@Composable
private fun NavHostController.opens(graph: Graph, tab: Tab): () -> Unit {
    val here = isAt(tab)
    return { if (here) graph.navigator.reselected.tryEmit(tab.route) else tab(tab.route) }
}

/** The names in the bars have no room to grow beyond this; the icons say the same. */
@Composable
private fun BarText(most: Float = 1.3f, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(most)), content = content)
}

/** The tab being used, also while on a page opened from it. */
@Composable
private fun NavHostController.tabInUse(): Tab {
    var last by rememberSaveable { mutableIntStateOf(0) }
    val now = TABS.indexOfFirst { isAt(it) }
    if (now >= 0 && now != last) SideEffect { last = now }
    return TABS[if (now >= 0) now else last]
}

@Composable
private fun BottomBar(graph: Graph, nav: NavHostController) {
    val current = nav.tabInUse()
    Column(Modifier.fillMaxWidth().background(Bg2)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Border))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 6.dp, bottom = 4.dp).selectableGroup()) {
            for (tab in tabs(graph)) {
                val on = tab === current
                val color by animateColorAsState(if (on) TextMain else Muted, tween(200), label = "tab")
                val pill by animateFloatAsState(if (on) 1f else 0f, tween(if (LocalReducedMotion.current) 0 else 250, easing = Ease), label = "pill")
                val source = remember { MutableInteractionSource() }
                Column(
                    Modifier.weight(1f).pressScale(source, 0.94f).focusRing(source, Radius.Field).selectable(on, source, null, role = Role.Tab, onClick = nav.opens(graph, tab)),
                    Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(56.dp, 30.dp).drawBehind {
                            val w = size.width * (0.6f + 0.4f * pill)
                            drawRoundRect(Selected, Offset((size.width - w) / 2, 0f), Size(w, size.height), CornerRadius(size.height / 2), alpha = pill)
                        },
                        Alignment.Center,
                    ) { CompositionLocalProvider(LocalContentColor provides color) { TabIcon(graph, tab) } }
                    Text(tab.name, color = color, style = Type.Chip, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SideRail(graph: Graph, nav: NavHostController) {
    val colors = NavigationRailItemDefaults.colors(selectedIconColor = TextMain, selectedTextColor = TextMain, indicatorColor = Selected, unselectedIconColor = Muted, unselectedTextColor = Muted)
    // a phone on its side has no room for the logo and the names
    val short = LocalMetrics.current.short
    NavigationRail(containerColor = Bg2, header = if (short) null else ({ app.manubrium.android.ui.components.BrandMark(Modifier.padding(top = 8.dp).size(32.dp)) })) {
        Spacer(Modifier.weight(1f))
        for (tab in tabs(graph)) NavigationRailItem(nav.isAt(tab), nav.opens(graph, tab), { TabIcon(graph, tab) }, Modifier.semantics { contentDescription = tab.name }, label = if (short) null else ({ Text(tab.name, style = Type.Chip) }), colors = colors)
        Spacer(Modifier.weight(1f))
        NavigationRailItem(false, { graph.navigator.open(AppSheet.Together) }, { Icon(Icons.Users, "Watch together") }, colors = colors)
        if (!short) NavigationRailItem(false, { graph.navigator.to(SettingsRoute) }, { Icon(Icons.Settings, "Settings") }, colors = colors)
        NavigationRailItem(false, { graph.navigator.open(AppSheet.Accounts) }, { app.manubrium.android.ui.components.Avatar(graph, graph.accounts.active.collectAsStateWithLifecycle().value, 32.dp) }, Modifier.semantics { contentDescription = "Accounts and settings" }, colors = colors)
    }
}

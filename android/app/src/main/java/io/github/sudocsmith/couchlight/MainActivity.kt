package io.github.sudocsmith.couchlight

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.focus.FocusDirection
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Outlives the screen, so "play in Kodi" keeps retrying while Kodi starts up in front of us. */
val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

class MainActivity : ComponentActivity() {
    private var resumed by mutableStateOf(false)
    private var homePresses by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Images.init(applicationContext)
        setContent {
            val settings by remember { applicationContext.settings }.collectAsState(initial = null)
            Box(Modifier.fillMaxSize().background(Base)) {
                val s = settings ?: return@Box
                CompositionLocalProvider(
                    LocalAccent provides Accents[s.accent.coerceIn(Accents.indices)],
                    LocalReduceMotion provides s.reduceMotion,
                    LocalMinimalFocus provides s.minimalFocus,
                ) { Launcher(s, resumed, homePresses) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        launcherInFront = true
        ShizukuStarter.check(applicationContext)
        CoroutineScope(Dispatchers.IO).launch { SetupImport.run(applicationContext) }
    }
    override fun onPause() { super.onPause(); resumed = false; launcherInFront = false }

    // Home pressed while we are already showing: go back to the main screen.
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); homePresses++ }

    // The remote's Netflix button (BUTTON_12) does nothing while the launcher is showing.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_12) true else super.dispatchKeyEvent(event)

    // A remote/controller Settings button opens Android settings directly.
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_SETTINGS) return super.onKeyUp(keyCode, event)
        openAndroidSettings()
        return true
    }
}

// Layout numbers. The screen is 960 x 540 dp; 48 / 27 dp is the 5 % overscan margin.
// Hierarchy: Continue watching biggest, Library posters next, apps smallest.
val ShowW = 200.dp
val ShowH = 98.dp      // lower than 16:9; the artwork is trimmed a little top and bottom
private val GridW = 110.dp      // seven fit across without scrolling
private val GridH = 62.dp

private val Side = 48.dp
private val ScreenW = 960.dp
private const val KODI_REFRESH_MS = 60_000L
private const val LIBRARY_SCAN_EVERY_MS = 10 * 60_000L     // how often Kodi is asked to rescan its folders

/** Height of the line of text under a Continue watching tile, so the empty row is exactly as tall as a full one. */
private val EmptyRowCaption = 30.dp

private const val STOP_AFTER_RETURN_MS = 120L
private const val ROW_MOVE_MS = 560            // Continue watching tiles changing places (the Shield runs animations at double speed)
private const val KODI_WARM_UP_MS = 3_000L      // how long Kodi is left in front while it starts after boot
private var kodiWarmedUp = false

/** When Kodi was last asked to rescan (kept for as long as the launcher is running). */
private var lastLibraryScan = -LIBRARY_SCAN_EVERY_MS

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Launcher(s: Settings, resumed: Boolean, homePresses: Int) {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val reduce = LocalReduceMotion.current
    fun update(change: (Settings) -> Settings) { scope.launch { ctx.updateSettings(change) } }

    var showSettings by remember { mutableStateOf(false) }
    var appSheet by remember { mutableStateOf<AppInfo?>(null) }
    var kodiSheet by remember { mutableStateOf<KodiItem?>(null) }
    var sheetFromWideTile by remember { mutableStateOf(false) }      // which row the sheet was opened from
    var artPicker by remember { mutableStateOf<KodiItem?>(null) }
    var snapshot by remember { mutableStateOf<ImageBitmap?>(null) }   // blurred screen behind a sheet
    var focusTarget by remember { mutableStateOf<Any?>(null) }        // KodiItem, AppInfo or null

    var setSheet by remember { mutableStateOf<KodiItem?>(null) }       // a movie collection whose parts are on show
    LaunchedEffect(homePresses) { showSettings = false; appSheet = null; kodiSheet = null; setSheet = null }
    BackHandler { showSettings = false }      // Back never leaves the launcher

    // Installed apps: cached list first, then the real one, then again on every package change.
    var apps by remember { mutableStateOf(loadAppCache(ctx)) }
    var appsVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadApps(ctx) }
        packageChanges(ctx).collect { pkg ->
            Images.forget("app:$pkg", "app:$pkg"); Images.forget("app:$pkg:dark2", "app:$pkg:dark2")
            apps = withContext(Dispatchers.IO) { loadApps(ctx) }
            appsVersion++
        }
    }

    // Kodi row: starts from the cached copy, refreshes when we come to the front and on a timer.
    val kodi = remember(s.kodiPort, s.kodiUser, s.kodiPass) { Kodi(ctx, s.kodiPort, s.kodiUser, s.kodiPass) }
    var kodiItems by remember { mutableStateOf(Kodi.loadCache(ctx)) }
    var library by remember { mutableStateOf(Kodi.loadCache(ctx, "kodi_shows") to Kodi.loadCache(ctx, "kodi_movies")) }
    val groupedMovies = remember(library.second, s.hiddenKodi) { Kodi.groupCollections(library.second.filter { it.key !in s.hiddenKodi }) }
    var kodiUp by remember { mutableStateOf(true) }
    var kodiRefresh by remember { mutableIntStateOf(0) }
    val kodiRow = rememberLazyListState()
    var kodiRowFocused by remember { mutableStateOf(false) }
    // True once the home screen is in front and anything left playing has been stopped. Until then
    // the rows are not refreshed (Kodi would still report the order from before the video).
    var returned by remember { mutableStateOf(false) }
    var startedKey by remember { mutableStateOf<String?>(null) }     // the tile whose video was just started
    val hiddenKodi by rememberUpdatedState(s.hiddenKodi)

    // Puts a list in the Continue watching row. Whatever was watched last goes to the front. Left
    // alone, the row stays scrolled to the tile that used to be first, so the tile in focus can end
    // up off the left edge with a gap where the row ends. Line the row up again instead: on the
    // tile in focus if there is one, else on the start.
    fun showContinueWatching(items: List<KodiItem>) {
        val order = items.filter { it.key !in hiddenKodi }.map { it.key }
        if (order != kodiItems.filter { it.key !in hiddenKodi }.map { it.key }) {
            val focused = if (kodiRowFocused) order.indexOf((focusTarget as? KodiItem)?.key) else -1
            kodiRow.requestScrollToItem((focused - 1).coerceAtLeast(0))
        }
        kodiItems = items
    }

    LaunchedEffect(kodi, resumed, returned, kodiRefresh) {
        while (resumed && returned) {
            // The reading and sorting is done off the main thread, and only the results are handed to
            // the screen: Kodi's answers for a long-running show are large, and working through them on
            // the main thread held the screen still for over a second, right when it is being used
            // (just back from a video). Seen 2026-11-30.
            val rows = withContext(Dispatchers.Default) {
                runCatching { kodi.continueWatching() to runCatching { kodi.library() }.getOrNull() }
            }
            rows.onSuccess { (items, all) -> showContinueWatching(items); kodiUp = true; if (all != null) library = all }
                .onFailure { kodiUp = false }
            val shows = library.first
            if (kodiUp) withContext(Dispatchers.Default) {
                // Keep a copy of every show's episode list, so its sheet opens at once (also right after waking).
                runCatching { shows.filter { kodi.cachedEpisodes(it.id) == null }.take(40).forEach { kodi.episodes(it.id) } }
                // Look inside each show's files for chapter marks (once per file), so that "Skip intro" is
                // ready the moment an episode starts.
                runCatching { shows.forEach { show -> kodi.cachedEpisodes(show.id)?.let { Intros.learn(ctx, kodi, it) } } }
            }
            // Every so often, have Kodi rescan its folders so added / removed files show up by themselves.
            var soon = false
            if (kodiUp && SystemClock.elapsedRealtime() - lastLibraryScan > LIBRARY_SCAN_EVERY_MS) {
                lastLibraryScan = SystemClock.elapsedRealtime()
                soon = runCatching { kodi.refreshLibrary() }.isSuccess
            }
            // After asking for a rescan, look again shortly so new items appear without a long wait.
            delay(if (!kodiUp) 5_000 else if (soon) 20_000 else KODI_REFRESH_MS)
        }
    }
    // Fetch artwork ahead of time so tiles and backgrounds are ready before they are focused.
    LaunchedEffect(kodiItems, s.blur) {
        kodiItems.forEach {
            kodi.tile(it); kodi.logo(it)
            kodi.backdrop(it, s.blur)
        }
    }
    // The Library row's posters too, for both tabs, so switching to Movies shows them at once
    // instead of a row of empty boxes for a moment (the first time after the launcher starts).
    LaunchedEffect(library.first, groupedMovies) {
        delay(1500)
        (library.first + groupedMovies).forEach { runCatching { kodi.posterTile(it, compact = true) } }
    }
    /** Plays an episode or movie. [from] is the show or movie it belongs to, when it was started from a tile. */
    fun play(isEpisode: Boolean, id: Int, resume: Boolean = true, from: KodiItem? = null) {
        startedKey = from?.key
        appScope.launch { kodi.playAndShow(isEpisode, id, resume) }
    }

    // Coming back to the home screen (Back or Home during a video) stops whatever Kodi is playing;
    // Kodi keeps the position, and the rows are then read again.
    LaunchedEffect(resumed) {
        returned = false
        // A video started from here will be the most recently watched, so its Continue watching tile
        // goes to the front now - while the video covers the home screen - and is already in place
        // on the way back, instead of the row shuffling a second after you return.
        startedKey?.let { key ->
            startedKey = null
            val tile = kodiItems.firstOrNull { it.key == key }
            if (tile != null) showContinueWatching(listOf(tile) + (kodiItems - tile))
        }
        if (!resumed) return@LaunchedEffect
        // Wait for the switch from Kodi to the home screen to finish before stopping: stopping at once
        // makes Kodi fall back to its menu while its window is still fading out, which shows as a flash.
        delay(STOP_AFTER_RETURN_MS)
        val stop = runCatching { kodi.stopVideo() }
        if (stop.getOrDefault(false)) {
            delay(100)
        } else if (stop.exceptionOrNull() is java.net.SocketTimeoutException) {
            // Kodi is running but did not answer. Around the Shield going to sleep and waking up that
            // is normal for a few seconds, so it is asked again before anything is concluded.
            var silent = true
            for (attempt in 1..3) {
                delay(2000)
                if (kodi.answers()) { silent = false; break }
            }
            if (!silent) runCatching { kodi.stopVideo() }
            // Still nothing: it is stuck. Have it restarted before it is next shown. (Android does not
            // let the launcher close Kodi on this Shield; the request is ignored.)
            else Kodi.restartBeforeNextUse()
        }
        kodi.endSession()     // Kodi shows its own menus again when it is opened by itself
        returned = true       // starts the refresh above
    }

    // Once per start of the launcher (so after every boot): if Kodi isn't running, start it and
    // come straight back, so the first video of the day doesn't wait for Kodi to load.
    LaunchedEffect(kodi) {
        if (kodiWarmedUp) return@LaunchedEffect
        kodiWarmedUp = true
        delay(2000)
        if (runCatching { kodi.call("JSONRPC.Ping") }.isFailure && ctx.launchPackage(KODI_PACKAGE)) {
            delay(KODI_WARM_UP_MS)
            ctx.showLauncher()
        }
    }

    // Background follows focus: a show's blurred fanart, or colour blobs in an app's own tone.
    val scene by produceState(Scene(), focusTarget, s.blur, showSettings) {
        val target = if (showSettings) null else focusTarget
        value = when (target) {
            is KodiItem -> Scene(kodi.backdrop(target, s.blur), Images.tones(target.tonesKey)?.muted ?: DefaultWash)
            is AppInfo -> Scene(null, Images.tones(target.imageKey(s.darkTiles))?.muted ?: DefaultWash)
            is java.io.File -> Scene(null, Images.tones(Photos.tonesKey(target))?.muted ?: DefaultWash)   // photo tile
            else -> Scene()
        }
    }

    // The whole screen is drawn through a layer so it can be captured and blurred behind sheets.
    val layer = rememberGraphicsLayer()
    fun openSheet(open: () -> Unit) = scope.launch {
        snapshot = runCatching {
            val full = layer.toImageBitmap().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
            withContext(Dispatchers.Default) {
                Images.blur(Bitmap.createScaledBitmap(full, 320, 180, true), 10).asImageBitmap()
            }
        }.getOrNull()
        open()
    }

    Box(Modifier.fillMaxSize().drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }) {
        // 0 = whichever look this start landed on, 1..n = a fixed look, -1 = colours from the artwork
        val look = when {
            s.background < 0 -> null
            s.background == 0 -> Looks[lookForThisStart]
            else -> Looks[(s.background - 1).coerceIn(Looks.indices)]
        }
        // With a colour theme the background stays put; it only follows focus in "From artwork" mode.
        Backdrop(if (look != null) Scene() else scene, s.dim / 100f, look)

        if (showSettings) {
            SettingsScreen(s, kodi, ::update, onBack = { showSettings = false })
            return@Box
        }

        val visible = apps.filter { it.pkg !in s.hiddenApps && (it.tv || s.showNonTvApps) }
        val shownKodi = kodiItems.filter { it.key !in s.hiddenKodi }

        // Photo tile: re-read the folder whenever the launcher comes to the front.
        val photos = remember(resumed) { Photos.list(ctx) }
        var photoStep by remember { mutableIntStateOf(0) }
        var viewingPhoto by remember { mutableStateOf(false) }
        val photo = if (photos.isEmpty()) null else photos[(Photos.startIndex + photoStep).mod(photos.size)]

        // Rows fade in and rise 12 dp on launch, 40 ms apart.
        val intro = remember { Animatable(if (reduce) 1f else 0f) }
        LaunchedEffect(Unit) { intro.animateTo(1f, tween(480, easing = LinearEasing)) }
        fun Modifier.enter(index: Int) = graphicsLayer {
            val p = ((intro.value * 480f - index * 40f) / 320f).coerceIn(0f, 1f)
            val eased = p * p * (3f - 2f * p)
            alpha = eased
            translationY = (1f - eased) * 12.dp.toPx()
        }

        // Each tab keeps its own place: with one shared, the other tab's list came up scrolled to
        // wherever this one had been, cut off at the left edge.
        val showsRow = rememberLazyListState()
        val moviesRow = rememberLazyListState()
        val libraryFocus = remember { mutableStateOf<String?>(null) }    // key of the Library poster in focus
        var moviesTab by remember { mutableStateOf(false) }      // Library row: false = TV shows

        // Put focus on the first tile when the home screen (re)appears.
        val firstTile = remember { FocusRequester() }
        val firstIs = when {
            !kodiUp -> "down"
            shownKodi.isNotEmpty() -> "show"
            else -> "app"
        }
        LaunchedEffect(Unit) {
            repeat(20) {
                if (runCatching { firstTile.requestFocus() }.isSuccess) return@LaunchedEffect
                delay(50)
            }
        }

        // Continue watching and Library sit together at the top; Apps is docked at the bottom edge.
        Column(
            Modifier.fillMaxSize().padding(top = 22.dp, bottom = 14.dp),
        ) {
            Column(Modifier.enter(0)) {
                Label("Continue watching")
                // When the list changes while you are looking (something new was started from the Library),
                // the tiles glide to their new places, uncovering the new one. Only the move is animated:
                // with a fade-in as well, every tile in the row blinks out and fades back whenever the
                // row is re-scrolled (and whenever the animation is switched on, so it stays on).
                val glide = !reduce
                // The end padding lets every tile scroll to the same left-hand position.
                LazyRow(
                    Modifier.onFocusChanged { kodiRowFocused = it.hasFocus }.keepSidewaysFocus(),
                    state = kodiRow,
                    contentPadding = PaddingValues(
                        start = Side, end = ScreenW - Side - ShowW, top = 26.dp, bottom = 12.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    if (!kodiUp) item("down") {
                        KodiDownTile(Modifier.focusRequester(firstTile), onFocus = { focusTarget = null }) {
                            ctx.launchPackage(KODI_PACKAGE)
                        }
                    }
                    itemsIndexed(shownKodi, key = { _, it -> it.key }) { i, item ->
                        KodiTile(
                            item, kodi, poster = false,       // Continue watching: wide, rounded artwork tiles
                            modifier = if (i == 0 && firstIs == "show") Modifier.focusRequester(firstTile) else Modifier,
                            // The row itself keeps the tile in focus in view; nothing else may scroll it,
                            // or the two fight and the row jerks.
                            onFocus = { focusTarget = item },
                            onClick = { play(item.isShow, item.playId, from = item) },
                            onLongClick = { openSheet { sheetFromWideTile = true; kodiSheet = item } },
                            outer = if (glide) Modifier.animateItem(
                                fadeInSpec = null, placementSpec = tween(ROW_MOVE_MS), fadeOutSpec = null,
                            ) else Modifier,
                        )
                    }
                    // Nothing in progress: keep the row's height so nothing below moves, but show no text.
                    if (kodiUp && shownKodi.isEmpty()) item("empty") { Spacer(Modifier.height(ShowH + EmptyRowCaption)) }
                }
            }

            // Library: every show or movie in Kodi, with a switch between the two.
            Column(Modifier.enter(1)) {
                Divider()
                // Moving onto a tab switches to it (no OK needed). Coming into the tabs from above or below
                // always lands on the tab that is already showing.
                val showsTab = remember { FocusRequester() }
                val moviesTabFocus = remember { FocusRequester() }
                Row(
                    Modifier.padding(start = Side, top = 8.dp)
                        .focusProperties {
                            enter = { if (moviesTab) moviesTabFocus else showsTab }
                            exit = { if (it == FocusDirection.Left || it == FocusDirection.Right) FocusRequester.Cancel else FocusRequester.Default }
                        }
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Label("Library", Modifier.padding(end = 6.dp))
                    Chip(
                        "TV shows", Modifier.focusRequester(showsTab).onFocusChanged { if (it.isFocused) moviesTab = false },
                        small = true, active = !moviesTab,
                    ) { moviesTab = false }
                    Chip(
                        "Movies", Modifier.focusRequester(moviesTabFocus).onFocusChanged { if (it.isFocused) moviesTab = true },
                        small = true, active = moviesTab,
                    ) { moviesTab = true }
                }
                // Everything is listed, including what is in Continue watching, so any episode can be picked.
                val shown = if (moviesTab) groupedMovies else library.first.filter { it.key !in s.hiddenKodi }
                LazyRow(
                    Modifier.keepSidewaysFocus(),
                    state = if (moviesTab) moviesRow else showsRow,
                    contentPadding = PaddingValues(start = Side, end = ScreenW - Side - CompactPosterW, top = 22.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(shown, key = { _, it -> it.key }) { i, item ->
                        KodiTile(
                            item, kodi, poster = true, compact = true,
                            onFocus = { focusTarget = item },
                            rowFocus = libraryFocus,
                            // A show opens its episode list; a movie just plays.
                            // A show opens its episode list, a collection its movies; a single movie just plays.
                            onClick = {
                                if (item.isSet) openSheet { setSheet = item }
                                else if (item.isShow) openSheet { sheetFromWideTile = false; kodiSheet = item }
                                else play(false, item.playId, resume = item.progress > 0f, from = item)
                            },
                            onLongClick = { openSheet { if (item.isSet) setSheet = item else { sheetFromWideTile = false; kodiSheet = item } } },
                        )
                    }
                    if (shown.isEmpty()) item("none") {
                        Txt(
                            if (moviesTab) "No movies in the library yet" else "No TV shows in the library yet",
                            Modifier.height(CompactPosterH + 26.dp).padding(top = 50.dp), color = TextSecondary,
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f))       // all spare height goes here, above the Apps row
            // Apps: one row. The photo tile (if the photos folder has pictures) comes first.
            Column(Modifier.enter(2)) {
                Divider()
                Spacer(Modifier.height(8.dp))
                Label("Apps")
                LazyRow(
                    Modifier.keepSidewaysFocus(),
                    contentPadding = PaddingValues(start = Side, end = Side, top = 22.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (photo != null) item("photo") {
                        PhotoTile(photo, GridW, GridH, onFocus = { focusTarget = photo }, onClick = { viewingPhoto = true })
                    }
                    items(visible, key = { it.pkg }) { app ->
                        AppTile(
                            app, GridW, GridH, appsVersion, s.darkTiles,
                            modifier = if (firstIs == "app" && app == visible.first()) Modifier.focusRequester(firstTile) else Modifier,
                            onFocus = { focusTarget = app },
                            onClick = { ctx.launch(app) },
                            onLongClick = { openSheet { appSheet = app } },
                        )
                    }
                }
            }
        }

        if (viewingPhoto && photo != null) {
            PhotoViewer(photo, onStep = { photoStep += it }, onClose = { viewingPhoto = false })
        }

        // Top bar: three small icons (settings, app store, Kodi with its status dot) and the clock.
        // Settings, the store and Kodi live here instead of in the Apps row.
        Row(
            Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = Side).keepSidewaysFocus(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconChip(SETTINGS_PACKAGE) { showSettings = true }
            if (ctx.isInstalled(STORE_PACKAGE)) IconChip(STORE_PACKAGE) { ctx.launchPackage(STORE_PACKAGE) }
            IconChip(KODI_PACKAGE, dot = if (kodiUp) Mint else TextSecondary) { appScope.launch { kodi.bringToFront() } }
            Spacer(Modifier.width(4.dp))
            Clock()
        }
    }

    appSheet?.let { app ->
        val first = remember { FocusRequester() }
        fun done(action: () -> Unit): () -> Unit = { appSheet = null; action() }
        GlassSheet(snapshot, onClose = { appSheet = null }) {
            Txt(app.label, Modifier.padding(start = 16.dp, bottom = 10.dp), size = 26, weight = 600)
            TextRow("Hide", Modifier.focusRequester(first), onClick = done { update { it.copy(hiddenApps = it.hiddenApps + app.pkg) } })
            TextRow("App info", onClick = done { ctx.openAppInfo(app.pkg) })
            TextRow("Uninstall", onClick = done { ctx.uninstall(app.pkg) })
        }
        LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
    }

    artPicker?.let { item ->
        ArtPicker(
            item, kodi, s.tmdbKey, startWithBackdrops = sheetFromWideTile, snapshot = snapshot,
            onApplied = { kodiRefresh++ },
            onClose = { artPicker = null },
        )
    }

    setSheet?.let { set ->
        // Always the current copy of each part, so progress bars are right after watching one.
        val parts = groupedMovies.firstOrNull { it.key == set.key }?.members ?: set.members
        CollectionSheet(
            set, parts, kodi, snapshot,
            onPlay = { m -> setSheet = null; play(false, m.playId, resume = m.progress > 0f, from = m) },
            onOptions = { m -> setSheet = null; sheetFromWideTile = false; kodiSheet = m },
            onClose = { setSheet = null },
        )
    }

    kodiSheet?.let { item ->
        EpisodeSheet(
            item, kodi, snapshot,
            onPlay = { isEpisode, id, resume -> play(isEpisode, id, resume, from = item) },
            alwaysIntro = item.key in s.playIntros,
            onAlwaysIntro = { on -> update { it.copy(playIntros = if (on) it.playIntros + item.key else it.playIntros - item.key) } },
            onOpenShow = {
                appScope.launch { kodi.bringToFront { kodi.openShow(item.id) } }
            },
            onHide = { update { it.copy(hiddenKodi = it.hiddenKodi + item.key) } },
            onChangeArt = { artPicker = item },
            onChanged = { kodiRefresh++ },
            onClose = { kodiSheet = null },
        )
    }

    // After several episodes in a row that nobody touched, playback stopped by itself (Kodi.playAndShow).
    StillWatching.ask?.let { ask ->
        StillWatchingSheet(
            ask, library.first.firstOrNull { it.id == ask.showId }, kodi, resumed,
            onContinue = {
                StillWatching.ask = null
                play(true, ask.next.id, from = kodiItems.firstOrNull { it.isShow && it.id == ask.showId })
            },
            onClose = { StillWatching.ask = null },
        )
    }
}

/**
 * Left and Right never leave this row. At either end the highlight simply stays where it is,
 * instead of jumping to whatever else on the screen happens to lie in that direction.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Modifier.keepSidewaysFocus() = focusProperties {
    exit = { if (it == FocusDirection.Left || it == FocusDirection.Right) FocusRequester.Cancel else FocusRequester.Default }
}.focusGroup()

/** Section label: small, medium weight, sentence case. */
@Composable
private fun Label(text: String, modifier: Modifier = Modifier.padding(start = Side)) =
    Txt(text, modifier, size = 14, weight = 500, color = TextSecondary)

/**
 * App tile. The banner is shown exactly as the app supplies it; the glow and the background
 * wash use colours picked from it. Apps that only have an icon get a name pill (apps
 * that only have an icon).
 */
@Composable
private fun AppTile(
    app: AppInfo,
    width: Dp,
    height: Dp,
    version: Int,
    dark: Boolean,
    modifier: Modifier = Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val ctx = LocalContext.current.applicationContext
    val key = app.imageKey(dark)
    val image by produceState(Images.inMemory(key), app.pkg, version, dark) { value = appImage(ctx, app, dark) }
    // Each app keeps a soft halo in its own colour even when it is not selected.
    HeroTile(width, height, Images.tones(key)?.vibrant, onClick, modifier, onLongClick, onFocus, ambient = 0.5f) { f ->
        image?.let { Image(it, app.label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High) }
        // A light sheen from the top-left corner gives the flat banners a little depth.
        Box(
            Modifier.fillMaxSize().background(
                Brush.linearGradient(0f to TextPrimary.copy(alpha = 0.16f), 0.45f to Color.Transparent)
            )
        )
        // A banner already carries the name; only icon-only apps need a label.
        if (!app.hasBanner) Pill(app.label, Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}


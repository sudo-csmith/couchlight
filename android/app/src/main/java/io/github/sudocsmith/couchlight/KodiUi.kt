package io.github.sudocsmith.couchlight

import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Poster sizes: Continue watching uses the large one, the Library row the compact one.

val PosterW = 88.dp
val CompactPosterW = 68.dp
val PosterH = 132.dp
val CompactPosterH = 102.dp

/**
 * Tile for a show or movie, in one of two styles:
 * - wide: 16:9 artwork with the logo (or title) over a short bottom scrim;
 * - poster: the upright poster as-is, since a poster already carries the title.
 * Either way the artwork is left vivid, and glow, border and progress bar use the colour
 * picked from it.
 */
@Composable
fun KodiTile(
    item: KodiItem,
    kodi: Kodi,
    poster: Boolean,
    compact: Boolean = false,       // smaller poster, for the Library row
    modifier: Modifier = Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    // Shared by the movie posters of one row: the key of the one in focus (null = none). While a
    // movie is in focus its title shows under it, and the other movies' captions step back.
    rowFocus: MutableState<String?>? = null,
    shownTitle: String? = null,     // title to show under a movie poster instead of its own (see partNames)
    outer: Modifier = Modifier,     // for the whole tile, e.g. the row's animation when tiles change places
) {
    if (rowFocus != null) DisposableEffect(item.key) {
        onDispose { if (rowFocus.value == item.key) rowFocus.value = null }
    }
    // Starts from the copy in memory, if there is one: an empty box would show for a frame or two.
    val image by produceState(if (poster) kodi.cachedPosterTile(item, compact) else kodi.cachedTile(item), item.wide, item.poster, poster, compact) {
        value = if (poster) kodi.posterTile(item, compact) else kodi.tile(item)
    }
    val logo by produceState(if (poster) null else kodi.cachedLogo(item), item.logo, poster) { value = if (poster) null else kodi.logo(item) }
    val vibrant = Images.tones(item.tonesKey)?.vibrant
    val barColor = LocalFocusColor.current ?: vibrant ?: LocalAccent.current.start
    val width = if (!poster) ShowW else if (compact) CompactPosterW else PosterW
    val height = if (!poster) ShowH else if (compact) CompactPosterH else PosterH
    val edge = if (poster) 8.dp else 14.dp

    HeroTile(
        width, height, vibrant, onClick,
        if (rowFocus == null) modifier else modifier.onFocusChanged {
            if (it.isFocused) rowFocus.value = item.key else if (rowFocus.value == item.key) rowFocus.value = null
        },
        onLongClick, onFocus,
        radius = if (poster) TileRadius else 20.dp,      // wide tiles keep the soft, rounded look
        outer = outer,
        caption = { f -> Column {
            // The focused movie's title may run under its neighbours, so their captions step back while
            // any movie in the row is in focus - the same for every title, short or long, so moving
            // along the row never makes them blink back on.
            val libraryMovie = poster && !item.isShow
            val focusedKey = rowFocus?.value
            val dim by animateFloatAsState(if (libraryMovie && focusedKey != null && focusedKey != item.key) 0.2f else 1f, label = "dim")
            Txt(
                // Under a poster: a short centred line. The year for a show or a movie, "8 movies" for a collection.
                if (!poster) item.subtitle
                else if (item.isShow && item.year > 0) item.year.toString()
                else item.subtitle.substringAfter(" · ").replace(" unwatched", " episodes").replace(" min left", "m left"),
                // Allowed to run a little past the poster edges, so "200 episodes" is not cut off.
                (if (poster) Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally, unbounded = true).padding(top = 8.dp) else Modifier.padding(start = 2.dp, top = 12.dp))
                    .graphicsLayer { translationY = -4.dp.toPx() * f; alpha = dim },
                size = if (poster) 12 else 13, color = lerp(TextSecondary, TextPrimary, f), center = poster,
            )
            // Library movies: the title of the one in focus, on one line of small text under the year.
            if (libraryMovie) PosterTitle(remember(item.title, shownTitle) { shownTitle ?: shortTitle(item.title) }, width, f)
        } },
    ) { f ->
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High) }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient((if (poster) 0.8f else 0.6f) to Color.Transparent, 1f to Base.copy(alpha = 0.6f))
            )
        )
        if (!poster) {
            // The logo is the title. Only shows without one get text.
            val lift = Modifier.graphicsLayer { translationY = -4.dp.toPx() * f }
            val l = logo
            if (l != null) Image(
                l, item.title,
                Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 12.dp)
                    .size(ShowW * 0.55f, ShowH * 0.42f).then(lift),
                alignment = Alignment.BottomStart, contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
            )
            else if (!item.titleInArt) Txt(
                item.title,
                Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 18.dp).then(lift),
                size = 16, weight = 700, maxLines = 2,
            )
        }
        // On a poster the bar hugs the bottom edge, below the title printed in the artwork. A Library
        // movie that has not been started gets no bar at all.
        if (!(poster && !item.isShow) || item.progress > 0f) ProgressBar(
            item.progress, barColor,
            Modifier.align(Alignment.BottomCenter).padding(start = edge, end = edge, bottom = if (poster) 4.dp else 9.dp).fillMaxWidth(),
        )
        if (f > 0.02f && !poster) Pill(item.pill, Modifier.align(Alignment.TopEnd).padding(9.dp).graphicsLayer { alpha = f })
    }
}

/** Shown in place of an error when Kodi's web server can't be reached. */
@Composable
fun KodiDownTile(modifier: Modifier = Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
    HeroTile(ShowW, ShowH, null, onClick, modifier, onFocus = onFocus) {
        Column(
            Modifier.fillMaxSize().glass(TileShape), Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            Txt("Kodi isn't running", size = 16, weight = 500)
            Txt("Press OK to start it", size = 13, color = TextSecondary)
        }
    }
}

/**
 * Long-press sheet for a Continue Watching tile: season chips, the episode list, and
 * actions at the bottom. Movies only get the actions.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun EpisodeSheet(
    item: KodiItem,
    kodi: Kodi,
    snapshot: ImageBitmap?,
    onPlay: (isEpisode: Boolean, id: Int, resume: Boolean) -> Unit,
    alwaysIntro: Boolean,                   // "Always play intro" is on for this show
    onAlwaysIntro: (Boolean) -> Unit,
    onOpenShow: () -> Unit,
    onHide: () -> Unit,
    onChangeArt: () -> Unit,
    onChanged: () -> Unit,      // something was marked watched/unwatched - refresh the row
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Start from the copy fetched earlier (the home screen keeps one per show), so the sheet opens complete even
    // when Kodi is slow to answer, e.g. just after the Shield wakes. A fresh copy replaces it a moment later.
    var episodes by remember { mutableStateOf(if (item.isShow) kodi.cachedEpisodes(item.id) else null) }
    var season by remember { mutableStateOf(Kodi.nextUp(episodes.orEmpty())?.season ?: 1) }
    var error by remember { mutableStateOf("") }
    var choose by remember { mutableStateOf<Episode?>(null) }      // part-watched episode awaiting "resume or start over"
    val chooseFocus = remember { FocusRequester() }
    val seasonFocus = remember { FocusRequester() }               // first episode of the season on show
    var menu by remember { mutableStateOf(false) }                // show actions (behind the gear) are open
    var seasonDirection by remember { mutableStateOf(1) }
    var userSeason by remember { mutableStateOf(false) }          // the season on show was picked by hand (not the opening one)
    val park = remember { FocusRequester() }                      // holds focus for the instant one season is swapped for another
    var parking by remember { mutableStateOf(false) }
    val menuFocus = remember { FocusRequester() }
    var seasonJumps by remember { mutableStateOf(0) }             // counts Left/Right season changes
    val logo by produceState(kodi.cachedLogo(item), item.logo) { value = kodi.logo(item) }
    val startFocus = remember { FocusRequester() }
    val barColor = Images.tones(item.tonesKey)?.vibrant ?: LocalAccent.current.start

    suspend fun reload() {
        if (!item.isShow) return
        runCatching { kodi.episodes(item.id) }
            .onSuccess { episodes = it }
            .onFailure { error = "Kodi isn't answering" }
    }

    fun setWatched(isEpisode: Boolean, id: Int, watched: Boolean) = scope.launch {
        runCatching { kodi.setWatched(isEpisode, id, watched) }.onFailure { error = "Kodi isn't answering" }
        reload()
        onChanged()
    }

    val next = Kodi.nextUp(episodes.orEmpty())

    // Load, show the next-up episode's season, and focus that episode as soon as its row exists.
    var waitedEnough by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(700); waitedEnough = true }
    // Fetch a fresh list. The focus below does not wait for it when an earlier copy is already showing.
    LaunchedEffect(item.key) {
        reload()
        if (!userSeason) Kodi.nextUp(episodes.orEmpty())?.let { season = it.season }
    }
    val haveEpisodes = episodes != null
    LaunchedEffect(haveEpisodes, waitedEnough) {
        if (!haveEpisodes) return@LaunchedEffect
        repeat(40) {
            withFrameNanos { }
            if (runCatching { startFocus.requestFocus() }.isSuccess) return@LaunchedEffect
        }
        runCatching { seasonFocus.requestFocus() }      // everything watched: start on the first episode
    }

    // Shows: the sheet is taller and the episode list runs down to the screen edge, to show more episodes.
    // The sheet waits (briefly) for the episode list, so it slides in once, complete, instead of filling in after it opens.
    if (item.isShow && episodes == null && error.isEmpty() && !waitedEnough) return
    GlassSheet(snapshot, onClose, bottomPadding = if (item.isShow && choose == null) 0.dp else 14.dp) {
        // Header: logo (or title) and where you are.
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 12.dp).heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
            val l = logo
            if (l != null) Image(l, item.title, Modifier.height(54.dp).width(190.dp), alignment = Alignment.CenterStart, contentScale = ContentScale.Fit)
            else Txt(item.title, size = 28, weight = 600)
            Spacer(Modifier.weight(1f))
            if (item.isShow && menu) {
                // The gear was pressed: this show's actions, in place of the "where you are" text.
                LaunchedEffect(Unit) {
                    repeat(10) {
                        delay(40)
                        if (runCatching { menuFocus.requestFocus() }.isSuccess) return@LaunchedEffect
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val first = Modifier.focusRequester(menuFocus)
                    next?.let { Chip("Mark ${it.code} watched", first, small = true) { setWatched(true, it.id, true); menu = false } }
                    // Lit = on: this show's opening titles are never skipped unasked ("Skip intro" is still offered).
                    Chip("Always play intro", if (next == null) first else Modifier, active = alwaysIntro, small = true) { onAlwaysIntro(!alwaysIntro) }
                    Chip("Open in Kodi", small = true) { onClose(); onOpenShow() }
                    Chip("Change artwork", small = true) { onClose(); onChangeArt() }
                    Chip("Hide", small = true) { onClose(); onHide() }
                }
            } else {
                Txt(if (error.isEmpty()) item.subtitle else error, size = 15, color = TextSecondary)
            }
            // Shows: a small gear in the corner (Up from the season tabs reaches it) opens the actions above.
            if (item.isShow) {
                Spacer(Modifier.width(12.dp))
                IconChip(SETTINGS_PACKAGE) { menu = !menu }
            }
        }

        if (item.isShow) {
            // The same layout is used while the episodes load, so the sheet never changes size as it opens.
            val all = episodes.orEmpty()
            run {
                // The season tabs scroll sideways, so a long-running show's later seasons can be reached.
                // The row follows the season on show, whether it was picked here or with Left / Right below.
                val activeTab = remember { FocusRequester() }      // Up from the episodes lands on the season on show
                val tabScroll = rememberScrollState()
                val tabAt = remember { mutableStateMapOf<Int, Int>() }
                val tabLead = with(LocalDensity.current) { 120.dp.roundToPx() }
                LaunchedEffect(season, tabAt[season]) {
                    val x = tabAt[season] ?: return@LaunchedEffect
                    val to = (x - tabLead).coerceAtLeast(0)
                    if (userSeason) tabScroll.animateScrollTo(to) else tabScroll.scrollTo(to)
                }
                // Tabs running off either side fade out softly instead of being cut through.
                val tabFade = Modifier
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        val edge = 56.dp.toPx()
                        val left = (tabScroll.value / edge).coerceIn(0f, 1f)
                        val right = ((tabScroll.maxValue - tabScroll.value) / edge).coerceIn(0f, 1f)
                        if (left > 0f) drawRect(
                            Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 1f - left), Color.Black), 0f, edge),
                            size = Size(edge, size.height), blendMode = BlendMode.DstIn,
                        )
                        if (right > 0f) drawRect(
                            Brush.horizontalGradient(listOf(Color.Black, Color.Black.copy(alpha = 1f - right)), size.width - edge, size.width),
                            topLeft = Offset(size.width - edge, 0f), size = Size(edge, size.height), blendMode = BlendMode.DstIn,
                        )
                    }
                // The scrolling row clips what it draws. It is made a little taller than the space it takes
                // up, so the focused tab's enlarged outline is drawn whole instead of flattened top and bottom.
                val tabBleed = Modifier.layout { measurable, constraints ->
                    val extra = 5.dp.roundToPx()
                    val placed = measurable.measure(constraints)
                    layout(placed.width, placed.height - 2 * extra) { placed.place(0, -extra) }
                }
                // Invisible: focus rests here while the old season's rows are replaced, so it never falls
                // onto a season tab (which showed as a flash). It sits outside the scrolling tab row, or
                // parking focus on it would drag the row sideways. It takes up no room.
                Box(
                    Modifier.layout { m, c -> val p = m.measure(c); layout(p.width, 0) { p.place(0, 0) } }
                        .size(1.dp).focusRequester(park).focusProperties { canFocus = parking }.focusable()
                )
                Row(Modifier.padding(bottom = 10.dp).heightIn(min = 21.dp).then(tabBleed).then(tabFade).focusProperties { enter = { activeTab } }.focusGroup().horizontalScroll(tabScroll).padding(horizontal = 4.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    all.map { it.season }.distinct().forEach { n ->
                        Chip(if (n == 0) "Specials" else "Season $n", Modifier.onGloballyPositioned { tabAt[n] = it.positionInParent().x.toInt() }.then(if (n == season) Modifier.focusRequester(activeTab) else Modifier), active = n == season) { userSeason = true; seasonDirection = if (n < season) -1 else 1; season = n }
                    }
                }
                // Left / Right on any episode jumps to the previous / next season and lands on its first episode.
                val seasons = all.map { it.season }.distinct()
                fun jumpSeason(step: Int): Boolean {
                    val to = seasons.getOrNull(seasons.indexOf(season) + step) ?: return true      // already at the end: stay put
                    userSeason = true
                    parking = true
                    runCatching { park.requestFocus() }
                    seasonDirection = step
                    season = to
                    seasonJumps++
                    return true
                }
                LaunchedEffect(seasonJumps) {
                    if (seasonJumps == 0) return@LaunchedEffect
                    repeat(40) {
                        withFrameNanos { }
                        if (runCatching { seasonFocus.requestFocus() }.isSuccess) { parking = false; return@LaunchedEffect }
                    }
                    parking = false
                }
                val shownEpisodes = all.filter { it.season == season }
                // A season picked by hand starts at its top, invisible, and slides in. The opening season
                // starts already in place, scrolled to the next-up episode.
                val seasonIn = remember(season) { Animatable(if (userSeason) 0f else 1f) }
                LaunchedEffect(seasonIn) { seasonIn.animateTo(1f, tween(220)) }
                val listState = remember(season, all.isEmpty()) {
                    LazyListState(if (userSeason) 0 else (shownEpisodes.indexOfFirst { it.id == next?.id } - 1).coerceAtLeast(0))
                }
                LazyColumn(
                    Modifier.fillMaxWidth().height(if (choose == null) 360.dp else 297.dp)
                        // A new season slides and fades in from the side it was reached from.
                        .graphicsLayer {
                            alpha = seasonIn.value
                            translationX = (1f - seasonIn.value) * seasonDirection * 36.dp.toPx()
                        }
                        .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) false
                        else when (event.key) {
                            Key.DirectionRight -> jumpSeason(+1)
                            Key.DirectionLeft -> jumpSeason(-1)
                            else -> false
                        }
                    },
                    listState,
                ) {
                    itemsIndexed(shownEpisodes, key = { _, it -> it.id }) { i, e ->
                        EpisodeRow(
                            e, kodi, isNext = e.id == next?.id, barColor = barColor,
                            modifier = Modifier
                                // Glide the list so the focused episode sits second from the top, instead of the
                                // list snapping only when focus reaches an edge.
                                .onFocusChanged { if (it.isFocused) scope.launch { listState.animateScrollToItem((i - 1).coerceAtLeast(0)) } }
                                .then(if (e.id == next?.id) Modifier.focusRequester(startFocus) else Modifier)
                                .then(if (e.id == shownEpisodes.firstOrNull()?.id) Modifier.focusRequester(seasonFocus) else Modifier),
                            // OK plays straight away, carrying on from where it was left. Holding OK gives the other choices.
                            onClick = { onClose(); onPlay(true, e.id, true) },
                            onLongClick = { choose = e },
                        )
                    }
                }
            }
        }

        // Shows only get this row while an episode is held (its choices appear here); otherwise the list uses the space.
        if (!item.isShow || choose != null) Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            val picked = choose
            if (picked != null) {
                // An episode was held: start it over, or change its watched mark.
                LaunchedEffect(picked.id) {
                    repeat(10) {
                        delay(40)
                        if (runCatching { chooseFocus.requestFocus() }.isSuccess) return@LaunchedEffect
                    }
                }
                Txt("${picked.code}  ${picked.title}", Modifier.padding(end = 6.dp), size = 15, maxLines = 1)
                val started = picked.position > 0
                if (started) Chip("Start over", Modifier.focusRequester(chooseFocus), active = true) { onClose(); onPlay(true, picked.id, false) }
                Chip(
                    if (picked.watched) "Mark unwatched" else "Mark watched",
                    if (started) Modifier else Modifier.focusRequester(chooseFocus),
                ) { setWatched(true, picked.id, !picked.watched); choose = null }
                Chip("Cancel") { choose = null }
            } else if (item.isShow) {
                // A show's own actions live behind the gear at the top right of the sheet.
            } else {
                Chip(if (item.progress > 0f) "Resume" else "Play", Modifier.focusRequester(startFocus)) { onClose(); onPlay(false, item.id, item.progress > 0f) }
                if (item.progress > 0f) Chip("Start over") { onClose(); onPlay(false, item.id, false) }
                Chip("Mark watched") { setWatched(false, item.id, true); onClose() }
            }
            if (picked == null && !item.isShow) Chip("Change artwork") { onClose(); onChangeArt() }
            if (picked == null && !item.isShow) Chip("Hide") { onClose(); onHide() }
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun EpisodeRow(
    e: Episode,
    kodi: Kodi,
    isNext: Boolean,
    barColor: Color,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val thumb by produceState(kodi.cachedThumb(e), e.thumb) { value = kodi.thumb(e) }
    GlassRow(onClick, modifier, onLongClick) {
        Box(Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(10.dp)).background(GlassFill)) {
            thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Txt("${e.number}. ${e.title}", size = 18)
            val inProgress = e.position > 0 && !e.watched
            // Just the episode code: the bar underneath says how far in you are.
            Txt(e.code, size = 13, color = TextSecondary)
            // A few seconds in would be an invisible sliver, so a started episode always shows some bar.
            if (inProgress) ProgressBar(e.progress.coerceAtLeast(0.04f), barColor, Modifier.padding(top = 5.dp).width(180.dp))
        }
        if (isNext) Pill("Next up", color = Mint)
        if (e.watched) Txt("✓", Modifier.padding(start = 12.dp), size = 20, color = Mint.copy(alpha = 0.85f))
    }
}

/**
 * The title to print under a Library poster. A title too long for the line loses its subtitle
 * ("Star Harbor: The First Voyage of the Lantern" becomes "Star Harbor") rather
 * than being cut off with "…"; the poster and the year tell the films of a series apart.
 */
private const val TITLE_FITS_CHARS = 38
private val TitleOverhang = 12.dp      // a movie title may reach this far past each side of its poster; a longer one is shown a few words at a time

internal fun shortTitle(title: String): String {
    if (title.length <= TITLE_FITS_CHARS) return title
    val cut = listOf(": ", " - ", " – ", " — ").map { title.indexOf(it) }.filter { it > 0 }.minOrNull() ?: return title
    return title.substring(0, cut).trim()
}

/** The movies of one collection (a film series), in release order. OK plays, hold OK gives the options. */
@Composable
fun CollectionSheet(
    set: KodiItem,
    parts: List<KodiItem>,
    kodi: Kodi,
    snapshot: ImageBitmap?,
    onPlay: (KodiItem) -> Unit,
    onOptions: (KodiItem) -> Unit,
    onClose: () -> Unit,
) {
    val first = remember { FocusRequester() }
    val rowFocus = remember { mutableStateOf<String?>(null) }
    val names = remember(parts) { partNames(parts.map { it.title }) }
    LaunchedEffect(Unit) {
        repeat(10) {
            delay(40)
            if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
    GlassSheet(snapshot, onClose, bottomPadding = 6.dp) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(set.title, size = 28, weight = 600)
            Spacer(Modifier.weight(1f))
            Txt("${parts.size} movies", size = 15, color = TextSecondary)
        }
        LazyRow(
            // The row runs out to the edges of the panel (past the panel's own side padding), so the
            // title under the first or last poster has room to slide without being chopped off.
            Modifier.layout { measurable, constraints ->
                val extra = SheetSide.roundToPx()
                val placed = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * extra, maxWidth = constraints.maxWidth + 2 * extra))
                layout(constraints.maxWidth, placed.height) { placed.place(-extra, 0) }
            },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = SheetSide + 6.dp, end = SheetSide + 6.dp, top = 22.dp, bottom = 26.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),      // eight posters fit across without scrolling
        ) {
            itemsIndexed(parts, key = { _, it -> it.key }) { i, m ->
                KodiTile(
                    m, kodi, poster = true,
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                    onFocus = {}, onClick = { onPlay(m) }, onLongClick = { onOptions(m) }, rowFocus = rowFocus,
                    shownTitle = names?.getOrNull(i),
                )
            }
        }
    }
}


/**
 * Inside a collection every title starts the same way ("Moon Garden and the ..."), which the
 * panel's heading already says. Returns each title without that shared start ("Silver
 * Key"), or null when the titles share none, or when one of them would be left with nothing to
 * tell it by (as with "Driftwood" and "Driftwood II").
 */
internal fun partNames(titles: List<String>): List<String>? {
    if (titles.size < 2) return null
    var shared = titles.reduce { a, b -> a.commonPrefixWith(b) }
    shared = shared.substring(0, shared.lastIndexOf(' ') + 1)       // back to the end of a whole word
    if (shared.length < 4) return null
    val rest = titles.map { it.substring(shared.length).trim() }
    if (rest.any { it.length < 3 }) return null
    return rest.map { name -> name.replaceFirstChar { it.uppercase() } }
}

private val SheetSide = 22.dp          // the side padding GlassSheet gives its content
private val TitleSpeed = 50.dp         // how far a long title slides each second
private val TitleFadeTravel = 22.dp    // a group of words has faded out by the time it has slid this far

private fun mix(from: Float, to: Float, amount: Float) = from + (to - from) * amount

/**
 * Runs [frame] with 0..1 over [millis] of real time. Timed by hand because the Shield is set to
 * play system-timed animations at double speed (animator duration scale 0.5).
 */
private suspend fun overTime(millis: Int, frame: (Float) -> Unit) {
    val start = withFrameNanos { it }
    do {
        val amount = ((withFrameNanos { it } - start) / 1_000_000f / millis).coerceIn(0f, 1f)
        frame(amount)
    } while (amount < 1f)
}

/**
 * Splits a title that is too wide for its space into groups of whole words that each fit, as
 * evenly as possible: "The Lighthouse" | "at the Edge" | "of the Map". Each group is given as its
 * left and right edge along the single line of text.
 */
private fun wordGroups(title: String, text: TextLayoutResult, room: Float): List<Pair<Float, Float>> {
    val words = ArrayList<Pair<Float, Float>>()
    val pause = ArrayList<Boolean>()        // for each word: it ends with punctuation
    var i = 0
    while (i < title.length) {
        while (i < title.length && title[i] == ' ') i++
        if (i >= title.length) break
        var j = i
        while (j < title.length && title[j] != ' ') j++
        words += text.getHorizontalPosition(i, true) to
            (if (j < title.length) text.getHorizontalPosition(j, true) else text.size.width.toFloat())
        pause += title[j - 1] in ":;,-–—"       // the last two are the en and em dash
        i = j
    }
    if (words.isEmpty()) return listOf(0f to text.size.width.toFloat())
    fun pack(limit: Float): List<Pair<Float, Float>> {
        val groups = ArrayList<Pair<Float, Float>>()
        var left = words[0].first
        var right = words[0].second
        for (k in 1 until words.size) {
            if (words[k].second - left <= limit) right = words[k].second
            else { groups += left to right; left = words[k].first; right = words[k].second }
        }
        groups += left to right
        return groups
    }
    val count = pack(room).size
    // Break where the title itself pauses ("Deathly Hallows:" / "Part 1") when that takes no more groups.
    val phrases = ArrayList<Pair<Float, Float>>()
    var from = 0
    for (k in words.indices) if (pause[k] || k == words.lastIndex) { phrases += words[from].first to words[k].second; from = k + 1 }
    if (phrases.size in 2..count && phrases.all { it.second - it.first <= room }) return phrases
    // The narrowest width that needs no more groups than the full space does evens the groups out.
    val widths = words.indices.flatMap { a -> (a until words.size).map { b -> words[b].second - words[a].first } }
    val best = widths.filter { it <= room }.sorted().firstOrNull { pack(it).size <= count } ?: room
    return pack(best)
}

/**
 * The title under a focused Library movie: one line, centred on the poster, taking no height of
 * its own so nothing else on the screen moves to make room for it.
 *
 * A title that fits under the poster is simply shown. A longer one is shown a
 * few words at a time: it rests on its first words, slides along to the next ones, and so on to
 * the end, then fades and starts over. Each group of words fades in and out as a whole while it
 * slides, so no letter or word is ever cut off, and every rest is centred under the poster.
 */
@Composable
private fun PosterTitle(title: String, posterWidth: Dp, focus: Float) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val text = remember(title, density) {
        measurer.measure(
            title, TextStyle(color = TextSecondary, fontSize = 11.sp, fontFamily = Manrope, fontWeight = FontWeight(400)),
            softWrap = false, maxLines = 1,
        )
    }
    val width = text.size.width.toFloat()
    val room = with(density) { (posterWidth + TitleOverhang * 2).toPx() }
    val fits = width <= room
    val margin = with(density) { 56.dp.toPx() }         // spare drawing room either side of the space
    val speed = with(density) { TitleSpeed.toPx() }

    val groups = remember(text, room, fits) { if (fits) listOf(0f to width) else wordGroups(title, text, room) }
    val centres = remember(groups) { groups.map { (it.first + it.second) / 2 } }
    // How far a group may be from the middle before it has faded out completely. Kept short, so the
    // words leaving never reach the edge of a row or panel and get chopped there, and less than the
    // distance to the next group, so only one group shows while the title rests.
    val fadeTravel = with(density) { TitleFadeTravel.toPx() }
    val reach = remember(centres, fadeTravel) {
        centres.indices.map { i ->
            listOfNotNull(centres.getOrNull(i - 1), centres.getOrNull(i + 1)).minOfOrNull { abs(it - centres[i]) }
                ?.times(0.75f)?.coerceAtMost(fadeTravel) ?: 1f
        }
    }
    fun restAt(group: Int) = room / 2 - centres[group]      // text position that centres this group

    var x by remember(groups) { mutableFloatStateOf(restAt(0)) }
    var shown by remember { mutableFloatStateOf(1f) }       // dips to 0 for the jump back to the start
    val active = focus > 0.5f
    LaunchedEffect(active, groups) {
        if (!active) delay(300)                             // let it fade out where it is before putting it back
        x = restAt(0); shown = 1f
        if (!active || groups.size < 2) return@LaunchedEffect
        while (true) {
            for (next in 1 until groups.size) {
                delay(if (next == 1) 1300 else 1000)
                val from = restAt(next - 1)
                val to = restAt(next)
                overTime((abs(from - to) / speed * 1000).toInt().coerceIn(500, 850)) {
                    x = mix(from, to, it * it * (3 - 2 * it))       // eases away and eases in
                }
            }
            delay(1600)
            overTime(220) { shown = 1f - it }
            x = restAt(0)
            overTime(300) { shown = it }
        }
    }

    Box(
        Modifier
            .layout { measurable, constraints ->
                val placed = measurable.measure(Constraints.fixed((room + 2 * margin).roundToInt(), text.size.height))
                layout(constraints.maxWidth, 0) { placed.place((constraints.maxWidth - placed.width) / 2, 0) }
            }
            .graphicsLayer { alpha = focus * shown; translationY = -4.dp.toPx() * focus }
            .drawBehind {
                val pad = 1.dp.toPx()
                groups.forEachIndexed { i, (left, right) ->
                    val alpha = if (groups.size == 1) 1f else (1f - abs(x + centres[i] - room / 2) / reach[i]).coerceIn(0f, 1f)
                    if (alpha > 0.01f) clipRect(left = margin + x + left - pad, right = margin + x + right + pad) {
                        drawText(text, color = TextSecondary, topLeft = Offset(margin + x, 0f), alpha = alpha)
                    }
                }
            }
    )
}

/**
 * "Are you still watching?", on the home screen after several episodes in a row that nobody touched
 * (see StillWatching). "Continue watching" plays the next episode; "Not now" or Back just closes it.
 * Left unanswered it stays, and the Shield goes to sleep on its own timer; on coming back after more
 * than an hour it is gone.
 */
@Composable
fun StillWatchingSheet(
    ask: StillWatching.Ask,
    show: KodiItem?,
    kodi: Kodi,
    resumed: Boolean,
    onContinue: () -> Unit,
    onClose: () -> Unit,
) {
    LaunchedEffect(resumed) {
        if (resumed && android.os.SystemClock.elapsedRealtime() - ask.at > 3_600_000L) onClose()
    }
    val first = remember { FocusRequester() }
    val still by produceState<ImageBitmap?>(null, ask.next.thumb) { value = kodi.still(ask.next, 192f) }
    GlassSheet(null, onClose) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(192.dp, 108.dp).clip(RoundedCornerShape(12.dp)).background(GlassFill)) {
                still?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High) }
            }
            Spacer(Modifier.width(24.dp))
            Column(Modifier.weight(1f)) {
                Txt("Are you still watching?", size = 28, weight = 600)
                Spacer(Modifier.height(6.dp))
                Txt(
                    listOfNotNull(show?.title, ask.next.code, ask.next.title.takeIf { it.isNotEmpty() }).joinToString(" · "),
                    size = 16, color = TextSecondary,
                )
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Chip("Continue watching", Modifier.focusRequester(first), active = true, onClick = onContinue)
                    Chip("Not now", onClick = onClose)
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        repeat(20) {
            delay(40)
            if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
}

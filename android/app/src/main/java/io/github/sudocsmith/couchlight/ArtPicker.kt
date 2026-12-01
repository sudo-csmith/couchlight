package io.github.sudocsmith.couchlight

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Change artwork": a grid of alternative posters or backdrops from TMDB for one show or
 * movie. Choosing one tells Kodi to use it, then the home screen refreshes.
 *
 * Posters set Kodi's "poster" (the tall Library tiles); backdrops set "fanart" (the wide
 * Continue watching tiles).
 */
@Composable
fun ArtPicker(
    item: KodiItem,
    kodi: Kodi,
    tmdbKey: String,
    startWithBackdrops: Boolean,
    snapshot: ImageBitmap?,
    onApplied: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var backdrops by remember { mutableStateOf(startWithBackdrops) }
    var choices by remember { mutableStateOf<TmdbImages?>(null) }
    var message by remember { mutableStateOf("Looking up artwork…") }
    val firstTile = remember { FocusRequester() }
    val firstChip = remember { FocusRequester() }

    // Fetch the list as soon as the picker opens, then warm the previews in the background.
    LaunchedEffect(item.key) {
        if (tmdbKey.isBlank()) { message = "Add your TMDB API key in Settings first"; return@LaunchedEffect }
        runCatching {
            val id = kodi.tmdbId(item) ?: Tmdb.search(tmdbKey, item.isShow, item.title, kodi.year(item))
                ?: error("Couldn't find “${item.title}” on TMDB")
            Tmdb.images(tmdbKey, item.isShow, id)
        }.onSuccess { found ->
            choices = found
            message = ""
            launch { (found.posters + found.backdrops).forEach { Tmdb.thumb(it) } }
        }.onFailure { message = it.message ?: "Couldn't reach TMDB" }
    }
    // Put focus on the first picture once the grid exists (on the tabs until then).
    LaunchedEffect(choices, backdrops) {
        repeat(10) {
            delay(60)
            if (runCatching { (if (choices != null) firstTile else firstChip).requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }

    fun apply(path: String) = scope.launch {
        val url = Tmdb.fullUrl(path)
        runCatching {
            if (backdrops) kodi.setArt(item, mapOf("fanart" to url) + if (item.logo.isEmpty()) mapOf("landscape" to null) else emptyMap())
            else kodi.setArt(item, mapOf("poster" to url))
        }.onSuccess {
            Images.forgetTones(item.tonesKey)      // colours are picked again from the new picture
            onApplied()
            onClose()
        }.onFailure { message = "Kodi didn't accept the change" }
    }

    GlassSheet(snapshot, onClose) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Artwork · ${item.title}", Modifier.weight(1f), size = 24, weight = 600)
            if (message.isNotEmpty()) Txt(message, size = 15, color = TextSecondary)
        }
        Row(Modifier.padding(start = 4.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Posters", Modifier.focusRequester(firstChip), active = !backdrops) { backdrops = false }
            Chip("Backdrops", active = backdrops) { backdrops = true }
        }
        val shown = choices?.let { if (backdrops) it.backdrops else it.posters }.orEmpty()
        val tileW = if (backdrops) 148.dp else 86.dp
        val tileH = if (backdrops) 83.dp else 129.dp
        LazyVerticalGrid(
            GridCells.Fixed(if (backdrops) 5 else 8),
            Modifier.fillMaxWidth().height(318.dp),
            contentPadding = PaddingValues(10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(shown, key = { _, path -> path }) { i, path ->
                val image by produceState<ImageBitmap?>(null, path) { value = Tmdb.thumb(path) }
                HeroTile(
                    tileW, tileH, null,
                    onClick = { apply(path) },
                    modifier = if (i == 0) Modifier.focusRequester(firstTile) else Modifier,
                ) {
                    image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High) }
                }
            }
        }
        if (choices != null && shown.isEmpty()) Txt("TMDB has none of these for this title", Modifier.padding(14.dp), color = TextSecondary)
        // Required by TMDB's terms of use wherever their API is used.
        Txt("This product uses the TMDB API but is not endorsed or certified by TMDB.", Modifier.padding(start = 10.dp, top = 4.dp), color = TextSecondary)
    }
}

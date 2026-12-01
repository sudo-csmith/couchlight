package io.github.sudocsmith.couchlight

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The launcher's own settings, in the same glass style: look, Kodi connection, apps. */
@Composable
fun SettingsScreen(
    s: Settings,
    kodi: Kodi,
    update: ((Settings) -> Settings) -> Unit,
    onBack: () -> Unit,
) {
    val activity = LocalContext.current          // needed for the text-entry dialog
    val ctx = activity.applicationContext
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    var kodiStatus by remember { mutableStateOf("") }
    BackHandler(onBack = onBack)

    Column(
        Modifier.padding(start = 48.dp, top = 27.dp, bottom = 27.dp).width(560.dp).fillMaxHeight()
            .glass().background(Base.copy(alpha = 0.35f))
            .verticalScroll(rememberScrollState()).padding(18.dp)
    ) {
        Txt("Launcher settings", Modifier.padding(start = 16.dp, bottom = 4.dp), size = 28, weight = 600)

        TextRow("Android settings", Modifier.focusRequester(first)) { ctx.openAndroidSettings() }

        Section("Look")
        GlassRow({ update { it.copy(accent = (it.accent + 1) % Accents.size) } }) {
            Txt("Accent color", Modifier.weight(1f), size = 18)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Accents.forEachIndexed { i, a ->
                    Box(
                        Modifier.size(20.dp).clip(CircleShape).background(a.brush)
                            .border(2.dp, if (i == s.accent) TextPrimary else Color.Transparent, CircleShape)
                    )
                }
            }
        }
        TextRow(
            "Background color",
            value = when {
                s.background < 0 -> "From artwork"
                s.background == 0 -> "Changes every start"
                else -> Looks[(s.background - 1).coerceIn(Looks.indices)].name
            },
        ) {
            // cycles: changes every start -> each look -> from artwork -> back again
            update { it.copy(background = if (it.background < 0) 0 else if (it.background >= Looks.size) -1 else it.background + 1) }
        }
        SliderRow("Background blur", s.blur, 1, 5, 1, "${s.blur} of 5") { v -> update { it.copy(blur = v) } }
        SliderRow("Background dim", s.dim, 20, 70, 5, "${s.dim}%") { v -> update { it.copy(dim = v) } }
        TextRow("Selection style", value = if (s.minimalFocus) "Minimal" else "Color glow") {
            update { it.copy(minimalFocus = !it.minimalFocus) }
        }
        TextRow("Dark app tiles", value = if (s.darkTiles) "On" else "Off") {
            update { it.copy(darkTiles = !it.darkTiles) }
        }
        TextRow("Reduce motion", value = if (s.reduceMotion) "On" else "Off") {
            update { it.copy(reduceMotion = !it.reduceMotion) }
        }

        Section("Kodi on this device")
        TextRow("Port", value = s.kodiPort.toString()) {
            promptText(activity, "Kodi web server port", s.kodiPort.toString()) { text ->
                text.toIntOrNull()?.takeIf { it in 1..65535 }?.let { port -> update { it.copy(kodiPort = port) } }
            }
        }
        TextRow("Username", value = s.kodiUser.ifEmpty { "None" }) {
            promptText(activity, "Kodi username", s.kodiUser) { text -> update { it.copy(kodiUser = text.trim()) } }
        }
        TextRow("Password", value = if (s.kodiPass.isEmpty()) "None" else "••••••") {
            promptText(activity, "Kodi password", s.kodiPass, password = true) { text -> update { it.copy(kodiPass = text) } }
        }
        TextRow("Test connection", value = kodiStatus) {
            kodiStatus = "Testing…"
            scope.launch {
                kodiStatus = runCatching { kodi.call("JSONRPC.Ping") }
                    .fold({ "Connected" }, { "Failed: ${it.message ?: "no answer"}" })
            }
        }

        Section("Artwork")
        TextRow("TMDB API key", value = if (s.tmdbKey.isBlank()) "Not set" else "Set") {
            promptText(activity, "TMDB API key (for Change artwork)", s.tmdbKey) { text -> update { it.copy(tmdbKey = text.trim()) } }
        }

        Section("Apps")
        TextRow("Show non-TV apps", value = if (s.showNonTvApps) "On" else "Off") {
            update { it.copy(showNonTvApps = !it.showNonTvApps) }
        }
        TextRow("Unhide all apps", value = "${s.hiddenApps.size} hidden") { update { it.copy(hiddenApps = emptySet()) } }
        TextRow("Unhide all shows", value = "${s.hiddenKodi.size} hidden") { update { it.copy(hiddenKodi = emptySet()) } }
        TextRow("Back", onClick = onBack)
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

@Composable
private fun Section(title: String) =
    Txt(title, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), size = 14, weight = 500, color = TextSecondary)

/** Left / right on the remote change the value; OK steps forward and wraps. */
@Composable
private fun SliderRow(label: String, value: Int, min: Int, max: Int, step: Int, text: String, onChange: (Int) -> Unit) {
    val accent = LocalAccent.current
    GlassRow(
        onClick = { onChange(if (value + step > max) min else value + step) },
        modifier = Modifier.onPreviewKeyEvent { event ->
            val e = event.nativeKeyEvent
            val delta = when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -step
                KeyEvent.KEYCODE_DPAD_RIGHT -> step
                else -> return@onPreviewKeyEvent false
            }
            if (e.action == KeyEvent.ACTION_DOWN) onChange((value + delta).coerceIn(min, max))
            true
        },
    ) {
        Txt(label, Modifier.weight(1f), size = 18)
        ProgressBar((value - min).toFloat() / (max - min), accent.start, Modifier.width(140.dp))
        Txt(text, Modifier.padding(start = 14.dp).width(58.dp), size = 15, color = TextSecondary)
    }
}

package io.github.sudocsmith.couchlight

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Everything the launcher remembers. Stored in DataStore, never leaves the device. */
data class Settings(
    val hiddenApps: Set<String> = emptySet(),    // package names
    val hiddenKodi: Set<String> = emptySet(),    // KodiItem.key values, e.g. "show:12"
    val playIntros: Set<String> = emptySet(),    // shows ("show:12") with "Always play intro" on: their opening titles are never skipped unasked
    val showNonTvApps: Boolean = true,
    val kodiPort: Int = 8080,
    val kodiUser: String = "kodi",
    val kodiPass: String = "",
    val tmdbKey: String = "",                    // The Movie Database API key, used only by "Change artwork"
    val accent: Int = 0,                         // index into Accents
    val blur: Int = 4,                           // background blur, 1..5
    val dim: Int = 45,                           // background darkening, percent
    val reduceMotion: Boolean = false,
    val darkTiles: Boolean = false,              // recolour app banners to one dark shade
    val minimalFocus: Boolean = true,            // selected tile: thin white outline instead of a coloured glow
    val background: Int = 1,                     // 1..n = that look (1 = Ocean), 0 = a different one every start, -1 = from artwork
)

private val Context.store by preferencesDataStore("settings")

private val HIDDEN_APPS = stringSetPreferencesKey("hidden_apps")
private val HIDDEN_KODI = stringSetPreferencesKey("hidden_kodi")
private val PLAY_INTROS = stringSetPreferencesKey("play_intros")
private val SHOW_NON_TV = booleanPreferencesKey("show_non_tv")
private val KODI_PORT = intPreferencesKey("kodi_port")
private val KODI_USER = stringPreferencesKey("kodi_user")
private val KODI_PASS = stringPreferencesKey("kodi_pass")
private val TMDB_KEY = stringPreferencesKey("tmdb_key")
private val ACCENT = intPreferencesKey("accent")
private val BLUR = intPreferencesKey("blur")
private val DIM = intPreferencesKey("dim")
private val REDUCE_MOTION = booleanPreferencesKey("reduce_motion")
private val DARK_TILES = booleanPreferencesKey("dark_app_tiles")
private val MINIMAL_FOCUS = booleanPreferencesKey("minimal_focus")
private val BACKGROUND = intPreferencesKey("background_theme")

private fun Preferences.toSettings() = Settings(
    hiddenApps = this[HIDDEN_APPS] ?: emptySet(),
    hiddenKodi = this[HIDDEN_KODI] ?: emptySet(),
    playIntros = this[PLAY_INTROS] ?: emptySet(),
    showNonTvApps = this[SHOW_NON_TV] ?: true,
    kodiPort = this[KODI_PORT] ?: 8080,
    kodiUser = this[KODI_USER] ?: "kodi",
    kodiPass = this[KODI_PASS] ?: "",
    tmdbKey = this[TMDB_KEY] ?: "",
    accent = this[ACCENT] ?: 0,
    blur = this[BLUR] ?: 4,
    dim = this[DIM] ?: 45,
    reduceMotion = this[REDUCE_MOTION] ?: false,
    darkTiles = this[DARK_TILES] ?: false,
    minimalFocus = this[MINIMAL_FOCUS] ?: true,
    background = this[BACKGROUND] ?: 1,
)

val Context.settings: Flow<Settings> get() = store.data.map { it.toSettings() }

/** Read-modify-write, e.g. `ctx.updateSettings { it.copy(kodiPort = 8081) }`. */
suspend fun Context.updateSettings(change: (Settings) -> Settings) {
    store.edit { prefs ->
        val s = change(prefs.toSettings())
        prefs[HIDDEN_APPS] = s.hiddenApps
        prefs[HIDDEN_KODI] = s.hiddenKodi
        prefs[PLAY_INTROS] = s.playIntros
        prefs[SHOW_NON_TV] = s.showNonTvApps
        prefs[KODI_PORT] = s.kodiPort
        prefs[KODI_USER] = s.kodiUser
        prefs[KODI_PASS] = s.kodiPass
        prefs[TMDB_KEY] = s.tmdbKey
        prefs[ACCENT] = s.accent
        prefs[BLUR] = s.blur
        prefs[DIM] = s.dim
        prefs[REDUCE_MOTION] = s.reduceMotion
        prefs[DARK_TILES] = s.darkTiles
        prefs[MINIMAL_FOCUS] = s.minimalFocus
        prefs[BACKGROUND] = s.background
    }
}

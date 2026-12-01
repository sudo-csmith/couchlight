package io.github.sudocsmith.couchlight

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.ceil

/** One tile in the "Continue Watching" row. Art fields are Kodi "image://..." paths, "" if missing. */
data class KodiItem(
    val isShow: Boolean,
    val id: Int,            // tvshowid or movieid
    val title: String,
    val subtitle: String,   // "S01E09 · 12 min left" or "4 unwatched"
    val pill: String,       // "Resume" or "Next: S01E09"
    val progress: Float,    // 0..1
    val wide: String,       // 16:9 tile art (see Kodi.wideArt)
    val titleInArt: Boolean,// the tile art already has the title drawn on it
    val poster: String,
    val fanart: String,
    val logo: String,       // clearlogo
    val lastPlayed: String, // "2026-11-20 21:14:03" - sorts correctly as text
    val playId: Int,        // episodeid to play next (shows) or movieid (movies)
    val year: Int = 0,
    val setId: Int = 0,             // Kodi movie collection this movie belongs to (0 = none)
    val setTitle: String = "",
    val setPoster: String = "",
    val members: List<KodiItem> = emptyList(),   // not empty = this tile stands for a whole collection
) {
    val isSet get() = members.isNotEmpty()
    val key get() = if (isSet) "set:$setId" else (if (isShow) "show:" else "movie:") + id
    val tonesKey get() = "kodi:$key"
}

data class Episode(
    val id: Int,
    val title: String,
    val season: Int,
    val number: Int,
    val watched: Boolean,
    val position: Int,      // resume point in seconds, 0 if none
    val total: Int,         // length in seconds
    val lastPlayed: String,
    val thumb: String,
    val file: String = "",  // full path of the video file on the Shield
) {
    val code get() = "S%02dE%02d".format(season, number)
    val minutes get() = ceil(total / 60.0).toInt()
    val minutesLeft get() = ceil((total - position) / 60.0).toInt()
    val progress get() = if (total > 0) position.toFloat() / total else 0f
}

/** A file's size and last-modified time as Kodi lists them ("2026-11-22 09:59:23"). Either changing means the file was rewritten. */
data class FileStamp(val size: Long, val modified: String)

/**
 * Talks to Kodi's JSON-RPC API on this same device. This is the only network code in the app,
 * and the address is fixed to 127.0.0.1.
 */
private const val RESUME_FROM_SECONDS = 1      // anything you actually started counts as in progress
private const val MOVIE_STARTED_SECONDS = 15  // a movie opened for less than this does not count as started
private const val MIN_COLLECTION = 3           // a pair of films stays as two posters; three or more become one

// Following a video while it plays.
private const val TICK_MS = 250L               // how often the playing video is looked at
private const val NEAR_END_MS = 5_000L         // this close to the end it is looked at much more often...
private const val NEAR_END_TICK_MS = 80L
private const val SAVE_EVERY_MS = 10_000L      // how often the position is written to the library while playing
private const val ENDED_WITHIN_MS = 15_000L    // a video that closes by itself this close to its end has finished
private const val START_GRACE_MS = 4_000L      // right after starting, "nothing playing" and "not full screen" mean "not yet"
private const val WINDOWED_FOR_MS = 700L       // a playing video that is off full screen for this long has been left for Kodi's menus

/**
 * An episode that plays to its end is followed by the next one. After this many episodes in a row
 * have finished without a single button being pressed, the next one is not started: the home screen
 * comes back and asks "Are you still watching?" (see [StillWatching]). Nobody may be watching, and
 * the Shield should be able to go to sleep.
 */
private const val AUTO_NEXT_UNTOUCHED = 4

/**
 * The question the home screen asks after [AUTO_NEXT_UNTOUCHED] episodes in a row that nobody
 * touched: carry on with [Ask.next], or not. Set by Kodi.playAndShow, shown and cleared by the
 * home screen (StillWatchingSheet).
 */
object StillWatching {
    class Ask(val showId: Int, val next: Episode, val at: Long = SystemClock.elapsedRealtime())
    var ask by mutableStateOf<Ask?>(null)
}

private const val INTRO_PROMPT_ENDS_EARLY = 4  // "Skip intro" goes away this many seconds before the titles end
private const val INTRO_SKIP_PAST = 0.3        // seconds past the end of the titles that "Skip intro" jumps to
private const val NEXT_COUNTDOWN = 2           // the credits button counts down this many seconds before it acts by itself (the skin's couchcount timers and fill take the same)
private const val INTRO_AT_START = 3.0         // opening titles that begin within this many seconds open the episode
private const val PLAN_WAIT_MS = 600L          // how long starting an episode waits to learn whether it opens with titles to skip
private const val JUMP_CLOSE_IN_MS = 1500L     // this close to titles that are skipped by themselves, the moment to jump is timed exactly
private const val JUMP_LEAD_MS = 250L          // the jump is ordered this long before the titles' first picture: the order takes about 45 ms to reach Kodi's player, which plays on for another 200

// The dip to black over a jump inside an episode (see Kodi.jump).
private const val SCREEN_LAG_MS = 210L         // a change to the black sheet reaches the screen this long after it is made, with the TV at 24 Hz (measured 2026-11-30)
private const val DIP_IN_MS = 160L             // the picture fades to black over this...
private const val DIP_SEEK_AFTER_MS = 200L     // ...the order to jump goes this long after the fade starts (with the lag above and Kodi playing on for JUMP_LEAD_MS, the picture is black a frame or two before Kodi lets go of it)...
private const val DIP_OUT_MS = 280L            // ...and once the video plays at its new place, it fades back in over this

private const val PROMPT_LEAD_MS = 300L        // a button is switched on this long before it should be seen: Kodi takes about that long to open it
private const val TRACKS_EVERY_MS = 2_000L     // how often the audio track and subtitles in use are looked at (see Tracks)
private const val FAST_TICK_MS = 60L           // how often the video is looked at while a button is up, so OK on it is acted on at once
// Kodi's "Adjust display refresh rate" setting (see Kodi.leaveRateAtStop).
private const val RATE_SETTING = "videoplayer.adjustrefreshrate"
private const val RATE_START_STOP = 2          // switch for a video, switch back when it stops
private const val RATE_START = 3               // switch for a video, leave the display alone when it stops
private const val KEEP_RATE_MS = 20_000L       // this close to the end of an episode that has a next one, Kodi is told to leave the display alone

/** Where a movie was left, in seconds; 0 if it was only opened for a moment. */
private fun movieStarted(m: org.json.JSONObject): Double =
    (m.optJSONObject("resume")?.optDouble("position", 0.0) ?: 0.0).let { if (it <= MOVIE_STARTED_SECONDS) 0.0 else it }

class Kodi(private val ctx: Context, port: Int, user: String, pass: String) {
    private val base = "http://127.0.0.1:$port"
    private val auth = if (user.isEmpty()) null
    else "Basic " + Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)

    private fun connect(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 1500
        readTimeout = 8000
        auth?.let { setRequestProperty("Authorization", it) }
    }

    /** One JSON-RPC call. Throws if Kodi is unreachable or returns an error. */
    suspend fun call(method: String, params: JSONObject = JSONObject()): JSONObject =
        withContext(Dispatchers.IO) {
            val body = json("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to params)
            val c = connect("$base/jsonrpc")
            try {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                when (c.responseCode) {
                    200 -> Unit
                    401 -> throw IOException("wrong username or password")
                    else -> throw IOException("HTTP ${c.responseCode}")
                }
                val reply = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                reply.optJSONObject("error")?.let { throw IOException(it.optString("message")) }
                when (val result = reply.opt("result")) {
                    is JSONObject -> result
                    is JSONArray -> JSONObject().put("list", result)     // calls that answer with a bare list
                    else -> JSONObject()                                 // calls that just answer "OK"
                }
            } finally {
                c.disconnect()
            }
        }

    // --- Continue Watching ---------------------------------------------------

    /** Shows and movies with something stopped part-way through, most recently played first. */
    suspend fun continueWatching(): List<KodiItem> {
        val shows = call(
            "VideoLibrary.GetTVShows",
            json("properties" to list("title", "art", "lastplayed", "episode", "watchedepisodes")),
        ).optJSONArray("tvshows").objects()
            .filter { it.optString("lastplayed").isNotEmpty() }                // started...
            .filter { it.optInt("episode") > it.optInt("watchedepisodes") }    // ...and not finished
            .sortedByDescending { it.optString("lastplayed") }
            .take(MAX_SHOWS)
            .mapNotNull { show ->
                val next = nextUp(episodes(show.getInt("tvshowid"))) ?: return@mapNotNull null
                // Only shows with an episode that was stopped part-way belong here; the rest are in the Library.
                if (next.position <= 0) return@mapNotNull null
                val total = show.optInt("episode")
                val watched = show.optInt("watchedepisodes")
                val resuming = next.position > 0
                val art = show.optJSONObject("art")
                KodiItem(
                    isShow = true,
                    id = show.getInt("tvshowid"),
                    title = show.optString("title"),
                    subtitle = if (resuming) "${next.code} · ${next.minutesLeft} min left" else "${total - watched} unwatched",
                    pill = if (resuming) "Resume" else "Next: ${next.code}",
                    progress = if (resuming) next.progress else watched.toFloat() / total,
                    wide = wideArt(art),
                    titleInArt = titleInArt(art),
                    poster = art.first("poster"),
                    fanart = art.first("fanart", "landscape"),
                    logo = art.first("clearlogo"),
                    lastPlayed = show.optString("lastplayed"),
                    playId = next.id,
                )
            }

        // A problem with the movie query should not take the show row down with it.
        val movies = runCatching {
            call(
                "VideoLibrary.GetMovies",
                json(
                    "properties" to list("title", "art", "lastplayed", "resume", "runtime"),
                    "filter" to json("field" to "inprogress", "operator" to "true", "value" to ""),
                ),
            ).optJSONArray("movies").objects().filter { movieStarted(it) > 0 }.map { m ->
                val resume = m.optJSONObject("resume")
                val total = resume?.optDouble("total", 0.0)?.takeIf { it > 0 } ?: m.optDouble("runtime", 0.0)
                val position = movieStarted(m)
                val art = m.optJSONObject("art")
                KodiItem(
                    isShow = false,
                    id = m.getInt("movieid"),
                    title = m.optString("title"),
                    subtitle = "${ceil((total - position) / 60).toInt()} min left",
                    pill = "Resume",
                    progress = if (total > 0) (position / total).toFloat() else 0f,
                    wide = wideArt(art),
                    titleInArt = titleInArt(art),
                    poster = art.first("poster"),
                    fanart = art.first("fanart", "landscape"),
                    logo = art.first("clearlogo"),
                    lastPlayed = m.optString("lastplayed"),
                    playId = m.getInt("movieid"),
                )
            }
        }.getOrDefault(emptyList())

        return (shows + movies).sortedByDescending { it.lastPlayed }.also { saveCache(ctx, it) }
    }

    /**
     * Asks Kodi to pick up file changes: scan for new files, then remove entries whose files
     * are gone. Returns straight away; Kodi does the work in the background.
     * Removal is skipped unless every source folder can be listed, so an unplugged drive
     * never empties the library.
     */
    suspend fun refreshLibrary() {
        val sources = call("Files.GetSources", json("media" to "video")).optJSONArray("sources").objects()
        val allPresent = sources.isNotEmpty() && sources.all { source ->
            runCatching { call("Files.GetDirectory", json("directory" to source.optString("file"))) }.isSuccess
        }
        if (allPresent) call("VideoLibrary.Clean", json("showdialogs" to false))
        call("VideoLibrary.Scan", json("showdialogs" to false))
    }

    // --- Library -----------------------------------------------------------------

    /** Every TV show and every movie in the library, by title. Returned as (shows, movies). */
    suspend fun library(): Pair<List<KodiItem>, List<KodiItem>> {
        val byTitle = json("method" to "title", "ignorearticle" to true)
        val shows = call(
            "VideoLibrary.GetTVShows",
            json("properties" to list("title", "art", "lastplayed", "episode", "watchedepisodes", "year"), "sort" to byTitle),
        ).optJSONArray("tvshows").objects()
            .filter { it.optInt("episode") > 0 }
            .map { show ->
                val total = show.optInt("episode")
                val watched = show.optInt("watchedepisodes")
                val art = show.optJSONObject("art")
                KodiItem(
                    isShow = true,
                    id = show.getInt("tvshowid"),
                    title = show.optString("title"),
                    subtitle = if (watched >= total) "Watched" else "${total - watched} unwatched",
                    pill = "Episodes",
                    progress = watched.toFloat() / total,
                    wide = wideArt(art),
                    titleInArt = titleInArt(art),
                    poster = art.first("poster"),
                    fanart = art.first("fanart", "landscape"),
                    logo = art.first("clearlogo"),
                    lastPlayed = show.optString("lastplayed"),
                    playId = -1,            // library shows open the episode sheet instead of playing
                    year = show.optInt("year"),
                )
            }
        // Collection posters (a "... Collection" set), for movies that come in several parts.
        val setPosters = runCatching {
            call("VideoLibrary.GetMovieSets", json("properties" to list("art")))
                .optJSONArray("sets").objects().associate { it.getInt("setid") to it.optJSONObject("art").first("poster") }
        }.getOrDefault(emptyMap())
        val movies = runCatching {
            call(
                "VideoLibrary.GetMovies",
                json("properties" to list("title", "art", "lastplayed", "resume", "runtime", "playcount", "year", "set", "setid"), "sort" to byTitle),
            ).optJSONArray("movies").objects().map { m ->
                val resume = m.optJSONObject("resume")
                val total = resume?.optDouble("total", 0.0)?.takeIf { it > 0 } ?: m.optDouble("runtime", 0.0)
                val position = movieStarted(m)
                val art = m.optJSONObject("art")
                KodiItem(
                    isShow = false,
                    id = m.getInt("movieid"),
                    title = m.optString("title"),
                    subtitle = when {
                        // A part-watched movie keeps its year; the progress bar on the poster says the rest.
                        m.optInt("playcount") > 0 -> "Watched"
                        else -> m.optInt("year").takeIf { it > 0 }?.toString() ?: ""
                    },
                    pill = if (position > 0) "Resume" else "Play",
                    progress = if (total > 0) (position / total).toFloat() else 0f,
                    wide = wideArt(art),
                    titleInArt = titleInArt(art),
                    poster = art.first("poster"),
                    fanart = art.first("fanart", "landscape"),
                    logo = art.first("clearlogo"),
                    lastPlayed = m.optString("lastplayed"),
                    playId = m.getInt("movieid"),
                    year = m.optInt("year"),
                    setId = m.optInt("setid"),
                    setTitle = m.optString("set"),
                    setPoster = setPosters[m.optInt("setid")].orEmpty(),
                )
            }
        }.getOrDefault(emptyList())
        saveCache(ctx, shows, "kodi_shows")
        saveCache(ctx, movies, "kodi_movies")
        return shows to movies
    }

    /** All episodes of a show in season/episode order. */
    suspend fun episodes(showId: Int): List<Episode> = fetchEpisodes(showId).also { episodeCache[showId] = it }

    /** The episode list as last fetched, for showing at once while a fresh copy is on its way. Null if never fetched. */
    fun cachedEpisodes(showId: Int): List<Episode>? = episodeCache[showId]

    private suspend fun fetchEpisodes(showId: Int): List<Episode> = call(
        "VideoLibrary.GetEpisodes",
        json(
            "tvshowid" to showId,
            "properties" to list("title", "season", "episode", "playcount", "resume", "runtime", "streamdetails", "lastplayed", "art", "file"),
        ),
    ).optJSONArray("episodes").objects().map { e ->
        val resume = e.optJSONObject("resume")
        Episode(
            id = e.getInt("episodeid"),
            title = e.optString("title"),
            season = e.optInt("season"),
            number = e.optInt("episode"),
            watched = e.optInt("playcount") > 0,
            position = resume?.optDouble("position", 0.0)?.toInt() ?: 0,
            // Length: from the saved position if there is one, else what Kodi knows about the file.
            total = resume?.optDouble("total", 0.0)?.toInt()?.takeIf { it > 0 }
                ?: e.optInt("runtime").takeIf { it > 0 }
                ?: e.optJSONObject("streamdetails")?.optJSONArray("video")?.optJSONObject(0)?.optInt("duration") ?: 0,
            lastPlayed = e.optString("lastplayed"),
            thumb = e.optJSONObject("art").first("thumb"),
            file = e.optString("file"),
        )
    }.sortedWith(compareBy({ it.season }, { it.number })).let { all ->
        // Kodi only learns a file's length once it has looked inside it. Until then, show the
        // show's usual episode length rather than leaving that row without a time.
        val usual = all.map { it.total }.filter { it > 0 }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        all.map { if (it.total > 0) it else it.copy(total = usual) }
    }

    // --- Changing artwork ----------------------------------------------------------

    private suspend fun details(item: KodiItem): JSONObject =
        if (item.isShow) call("VideoLibrary.GetTVShowDetails", json("tvshowid" to item.id, "properties" to list("uniqueid", "year")))
            .optJSONObject("tvshowdetails") ?: JSONObject()
        else call("VideoLibrary.GetMovieDetails", json("movieid" to item.id, "properties" to list("uniqueid", "year")))
            .optJSONObject("moviedetails") ?: JSONObject()

    /** The TMDB id Kodi stored when it scraped this title, or null if it has none. */
    suspend fun tmdbId(item: KodiItem): Int? =
        details(item).optJSONObject("uniqueid")?.optString("tmdb")?.toIntOrNull()

    suspend fun year(item: KodiItem): Int = details(item).optInt("year")

    /** Sets (or, with a null value, removes) artwork of the given kinds: poster, fanart, landscape… */
    suspend fun setArt(item: KodiItem, art: Map<String, String?>) {
        val values = JSONObject()
        art.forEach { (kind, url) -> values.put(kind, url ?: JSONObject.NULL) }
        call(
            if (item.isShow) "VideoLibrary.SetTVShowDetails" else "VideoLibrary.SetMovieDetails",
            json((if (item.isShow) "tvshowid" else "movieid") to item.id, "art" to values),
        )
    }

    // --- Actions ---------------------------------------------------------------

    /** [from], in seconds, starts the video at that point instead of at its beginning or saved position. */
    suspend fun play(isEpisode: Boolean, id: Int, resume: Boolean = true, from: Double? = null) {
        val start: Any = if (from == null) resume else clock(from)
        call(
            "Player.Open",
            json(
                "item" to json((if (isEpisode) "episodeid" else "movieid") to id),
                "options" to json("resume" to start),
            ),
        )
    }

    /** A point in a video, in seconds, the way Kodi wants it. */
    private fun clock(seconds: Double) = (seconds * 1000).toLong().let { ms ->
        json("hours" to ms / 3_600_000, "minutes" to ms / 60_000 % 60, "seconds" to ms / 1000 % 60, "milliseconds" to ms % 1000)
    }

    suspend fun setWatched(isEpisode: Boolean, id: Int, watched: Boolean) {
        call(
            if (isEpisode) "VideoLibrary.SetEpisodeDetails" else "VideoLibrary.SetMovieDetails",
            json(
                (if (isEpisode) "episodeid" else "movieid") to id,
                "playcount" to if (watched) 1 else 0,
                "resume" to json("position" to 0, "total" to 0),
            ),
        )
    }

    /** Opens the show's season list inside Kodi's own UI. */
    suspend fun openShow(showId: Int) {
        call(
            "GUI.ActivateWindow",
            json("window" to "videos", "parameters" to list("videodb://tvshows/titles/$showId/", "return")),
        )
    }

    /**
     * Plays an episode or movie so that Kodi's own screens are never seen. A black curtain
     * drops at once, Kodi comes to the front behind it (it only runs at full speed when it is
     * in front) and starts the video; the curtain lifts when the picture is moving and Kodi's
     * loading icon and seek bar are gone. When the video ends or is left, the launcher returns.
     *
     * An episode that runs to its end is followed by the show's next one (see [AUTO_NEXT_UNTOUCHED]),
     * and Kodi is told where each episode's opening titles and closing credits are, so its skin can
     * offer "Skip intro" and "Next episode", or act on them by itself (see [Intros] and [Plan]).
     *
     * [resume] false starts from the beginning even if there is a saved position.
     */
    suspend fun playAndShow(isEpisode: Boolean, id: Int, resume: Boolean = true) {
        Curtain.drop(ctx)
        delay(60)                                   // let the curtain reach the screen first
        homeRate = refreshRate()
        differentRate = false
        // An episode that opens with titles which are skipped anyway is started just after them. That
        // has to be known before it is opened; it normally is by the time Kodi is in front.
        val early = if (isEpisode) appScope.async { runCatching { plan(id) }.getOrNull() } else null
        bringToFront()
        val known = early?.let { withTimeoutOrNull(PLAN_WAIT_MS) { it.await() } }
        val from = known?.startPast(resume)
        var started = runCatching { play(isEpisode, id, resume, from) }.isSuccess
        var tries = 0
        while (!started && tries++ < 60) {          // Kodi wasn't running: it is starting up now
            delay(500)
            if (tries % 4 == 0) Curtain.drop(ctx)   // keeps the curtain down while we wait
            started = runCatching { play(isEpisode, id, resume, from) }.isSuccess
        }
        if (!started) { Curtain.lift(); return }
        runCatching { setSkin("couch_watching", true) }     // from here until the home screen is back, Kodi shows black instead of its menus
        runCatching { leaveRateAtStop(false) }      // back to normal, if the last video was stopped with Kodi hidden
        if (awaitPicture(isEpisode, id) == null) { backToLauncher(); return }     // Back was pressed while it was starting
        // The show's audio track and subtitles, as last chosen for it, while the curtain is still down.
        known?.let { runCatching { applyTracks(it.showId) } }
        // The skin is told about the episode's prompts once the picture is moving (see planAsync).
        val first = if (isEpisode) planAsync(id, ready = early) else null
        if (first != null && known == null) {
            // What is known about the episode came too late to start it in the right place. If it has
            // started inside titles that are skipped, the skin jumps now: wait for that behind the curtain.
            if (withTimeoutOrNull(1500) { first.await() }?.startedInTitles == true) { delay(250); awaitPicture(true, id) }
        }
        var plan = first
        Curtain.lift()

        // Watch until the video is over, one episode after another.
        var current = id
        var untouched = 0           // episodes in a row that finished without a button being pressed
        var over: Over
        while (true) {
            val since = SystemClock.elapsedRealtime()
            var episode = plan?.let { withTimeoutOrNull(4000) { it.await() } }
            episode?.file?.takeIf { it.isNotEmpty() }?.let { file ->
                runCatching { playing() }.getOrNull()?.let { Intros.check(ctx, file, it.totalSeconds) }
            }
            over = watch(isEpisode, current, episode)
            val pressed = over == Over.NextPressed          // "Next episode" was chosen during the closing credits...
            val moved = pressed || over == Over.NextAuto    // ...or its countdown ran out
            if (over != Over.Ended && !moved) break
            if (moved && episode?.next == null) {
                // The prompt was on screen before this side knew what follows: find out now.
                episode = plan?.let { withTimeoutOrNull(3000) { it.await() } }
                if (episode?.next == null) { runCatching { clearNext() }; continue }
            }
            val next = episode?.next

            // The episode is over. Carry on with the next one, unless nobody seems to be watching.
            val seconds = (SystemClock.elapsedRealtime() - since) / 1000 - 20
            untouched = if (!pressed && seconds > 120 && runCatching { nothingPressedFor(seconds) }.getOrDefault(false)) untouched + 1 else 0
            android.util.Log.i("Couchlight", "episode $current over ($over), next ${next?.id}, $untouched in a row untouched")
            if (next == null || untouched >= AUTO_NEXT_UNTOUCHED) {
                if (moved) { Curtain.drop(ctx); runCatching { stopVideo() }; over = Over.Stopped }      // its credits are still running
                // Nobody has pressed a button for several episodes: the home screen asks before going on.
                if (next != null) StillWatching.ask = StillWatching.Ask(episode?.showId ?: 0, next)
                break
            }
            if (moved) {
                // From the credits the picture fades to black, and stays black until the next episode plays.
                // Kodi is only told to change files once the fade has reached the screen: it stops the
                // picture at once.
                Curtain.fadeDown(ctx, DIP_IN_MS)
                delay(DIP_IN_MS + SCREEN_LAG_MS)
                runCatching { clearNext() }
            } else {
                Curtain.drop(ctx)
                awaitMenu()                             // it closed by itself: let Kodi finish with it first
            }
            runCatching { leaveRateAtStop(true) }       // one episode makes way for the next: the display stays as it is
            // An episode that opens with its titles starts after them if this show's titles are skipped
            // without asking, and also for whoever pressed "Next episode": skipping the credits by hand
            // says the opening titles are not wanted either. (Titles that come after a first scene are
            // dealt with while the episode plays.)
            val ended = episode
            val pastTitles = ended?.nextIntro
                ?.takeIf { it.from <= INTRO_AT_START && it.to - it.from >= 10 }
                ?.takeIf { (ended.skipsNextIntro && it.sure) || (pressed && !ended.alwaysIntro) }
                ?.let { it.to + INTRO_SKIP_PAST }
            if (!openNext(next.id, pastTitles)) { over = Over.Stopped; break }
            if (awaitPicture(true, next.id) == null) { over = Over.Back; break }
            if (ended != null) runCatching { applyTracks(ended.showId) }      // same show: same audio and subtitles
            runCatching { clearNext() }                 // in case OK was pressed again while the episodes changed over
            Curtain.lift()
            runCatching { leaveRateAtStop(false) }
            // Only now is the skin told about the new episode's prompts. While the player changes files
            // it reports the new episode with the old one's clock for a moment, and "Next episode"
            // would be on offer (and could be pressed) before the episode has begun.
            // After several episodes that nobody touched, the credits are not cut short by a countdown
            // any more: the next one to end untouched is the last (see AUTO_NEXT_UNTOUCHED).
            plan = planAsync(next.id, justWatched = current, countDown = untouched < AUTO_NEXT_UNTOUCHED - 1)
            if (moved) countAsWatched(current, episode?.playcount ?: 0)
            current = next.id
        }

        if (over == Over.Home || launcherInFront) {         // the home screen is already showing: nothing to cover
            Curtain.lift()
            endSession()
            return
        }
        backToLauncher()
    }

    /**
     * Tells Kodi's skin that the launcher is no longer running a video, so Kodi shows its own menus
     * again when it is opened by itself. Also called each time the home screen comes to the front.
     */
    suspend fun endSession() {
        runCatching { setSkin("couch_watching", false) }
        // Nothing is skipped or moved on from by itself in a video that Kodi was told to play some other way.
        runCatching { setSkin("couch_intro_auto", false) }
        runCatching { setSkin("couch_next_auto", false) }
        runCatching { setSkin("couch_jump", "") }
    }

    /**
     * The way from Kodi's player back to the home screen: after Back, after the last episode, or when
     * playback stopped some other way. Kodi is left alone until it has finished with the video: only
     * while it is on screen can it put the display back to its normal refresh rate. Hidden before
     * that, it starts the next video with many seconds of black while it sorts the display out.
     */
    private suspend fun backToLauncher() {
        Curtain.drop(ctx)                               // hides Kodi's menu while the launcher comes back
        val done = awaitMenu()
        ctx.showLauncher()
        delay(150)
        runCatching { setSkin("couch_leave", false) }
        runCatching { clearNext() }
        endSession()
        if (done) runCatching { leaveRateAtStop(false) }
        Curtain.lift()
    }

    /**
     * Opens the episode that follows and makes sure Kodi took it. An order to open a file that arrives
     * while the player is busy closing the one before is silently lost, and without a second try the
     * screen stays black until the wait for a picture runs out.
     */
    private suspend fun openNext(id: Int, from: Double?): Boolean {
        for (attempt in 1..3) {
            if (runCatching { play(true, id, resume = false, from = from) }.isFailure) return false
            for (look in 1..16) {                   // about two and a half seconds
                if (runCatching { isShowing(true, id) }.getOrDefault(false)) return true
                if (runCatching { screen().leaving }.getOrDefault(false)) return true     // Back: awaitPicture sees to that
                delay(100)
            }
            android.util.Log.i("Couchlight", "episode $id did not open: asking Kodi again")
        }
        return false
    }

    /** How watching a video came to an end (see [watch]). */
    private enum class Over {
        Back,       // Back was pressed in the player: Kodi's skin has stopped the video and blacked the screen
        Home,       // the home screen came to the front (Home button); it stops the video itself
        Ended,      // the video ran to its end and Kodi closed it
        NextPressed,// "Next episode" was chosen during the closing credits: Kodi's skin has blacked the screen
        NextAuto,   // the countdown on "Next episode" ran out: the same, without a button being pressed
        Stopped,    // anything else: the screen went off, Kodi's menus were opened, playback failed
    }

    private class Playing(val timeMs: Long, val totalMs: Long, val speed: Int) {
        val leftMs get() = totalMs - timeMs
        val seconds get() = (timeMs / 1000).toInt()
        val totalSeconds get() = (totalMs / 1000).toInt()
        val atEnd get() = totalMs > 0 && (leftMs <= ENDED_WITHIN_MS || timeMs >= totalMs * 0.97)
    }

    /** Where the video in Kodi's player has got to. Null when no video is open. Throws if Kodi does not answer. */
    private suspend fun playing(): Playing? {
        val player = videoPlayerId() ?: return null
        val p = runCatching {
            call("Player.GetProperties", json("playerid" to player, "properties" to list("time", "totaltime", "speed")))
        }.getOrElse { return if (videoPlayerId() == null) null else throw it }      // it closed between the two questions
        fun ms(name: String) = p.optJSONObject(name)?.let {
            ((it.optInt("hours") * 60L + it.optInt("minutes")) * 60 + it.optInt("seconds")) * 1000 + it.optInt("milliseconds")
        } ?: 0L
        return Playing(ms("time"), ms("totaltime"), p.optInt("speed", 1))
    }

    /**
     * Follows the playing video until it is over, and says how it ended. While it plays, the position
     * is written to Kodi's library every few seconds, so the resume point survives the TV or Shield
     * being switched off mid-episode.
     *
     * [plan] is what is known about an episode. If another one follows it, Kodi is told near the end
     * to leave the display's refresh rate alone when the video closes (see [leaveRateAtStop]).
     *
     * The end itself is always waited for. Opening the next episode a moment early, inside the running
     * player, was tried (2026-11-29) and dropped: many files end a second or so before the length they
     * state, and an order that arrives while the player is closing is lost.
     */
    private suspend fun watch(isEpisode: Boolean, id: Int, plan: Plan?): Over {
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        val wantNext = plan?.next != null
        val playedBefore = plan?.playcount
        // Opening titles that are skipped by themselves are skipped once, here (see jumpPast). After
        // that the skin is told to only offer it: whoever goes back into the titles wants to see them.
        val titles = plan?.intro?.takeIf { plan.introByItself }
        var titlesAhead = titles != null
        // The buttons are switched on from here at the moment the titles or credits begin: Kodi's skin
        // only knows whole seconds, and on its own shows them up to a second late.
        val introButton = plan?.introPrompt
        var introButtonDue = introButton != null
        val creditsButton = plan?.creditsPrompt
        var creditsButtonDue = creditsButton != null
        var jumpedAt = 0L
        // The audio track and subtitles in use: a change made while the episode plays is remembered
        // for the show (see Tracks).
        var tracksSeen: Tracks.Choice? = null
        var tracksLookedAt = 0L
        var last: Playing? = null
        val began = SystemClock.elapsedRealtime()
        var saved = began
        var failures = 0
        var leaving = 0
        var keepingRate = false
        var windowedSince = 0L          // since when the video has not been filling the screen (0 = it is)
        while (true) {
            if (launcherInFront) return Over.Home
            val settling = SystemClock.elapsedRealtime() - began < START_GRACE_MS      // Kodi may still be opening the video
            val now = try { playing() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (++failures < 4) { delay(TICK_MS); continue }        // Kodi was just slow to answer
                null
            }
            if (now == null) {
                val back = runCatching { screen().leaving }.getOrDefault(false)
                if (last == null && settling && !back) { delay(TICK_MS); continue }
                // The player has closed while Kodi is still in front.
                Curtain.drop(ctx)
                val seen = last
                android.util.Log.i("Couchlight", "video $id closed at ${seen?.seconds} of ${seen?.totalSeconds} s" + if (back) " (Back)" else "")
                if (!back && (seen?.atEnd == true || (isEpisode && playedBefore != null && finished(id, playedBefore)))) return Over.Ended
                if (seen != null) keepPosition(isEpisode, id, maxOf(seen.seconds, 1), seen.totalSeconds)
                return if (back) Over.Back else Over.Stopped
            }
            failures = 0
            // A player that is just closing can still be there but report no position and no length:
            // that must not replace the last real reading (the resume point is written from it).
            if (now.totalMs > 0 || last == null) last = now
            noteRate()
            val screen = runCatching { screen() }.getOrNull()
            // Back was pressed but the video is still going: the skin that should have stopped it is not in use.
            if (screen?.leaving == true && ++leaving >= 4) {
                Curtain.drop(ctx)
                runCatching { stopVideo() }
                return Over.Back
            }
            // Leaving the full-screen video for Kodi's menus, or the screen going off, counts as "stop",
            // so the way out always lands on the home screen. A video that has just reached its end
            // is also "not full screen" for a moment before its player is gone, so that has to last.
            if (screen?.fullscreen != false || settling) windowedSince = 0L
            else if (windowedSince == 0L) windowedSince = SystemClock.elapsedRealtime()
            if ((windowedSince != 0L && SystemClock.elapsedRealtime() - windowedSince >= WINDOWED_FOR_MS) || !power.isInteractive) {
                android.util.Log.i("Couchlight", "video $id stopped: " + if (power.isInteractive) "no longer full screen" else "screen off")
                Curtain.drop(ctx)
                runCatching { stopVideo() }
                return Over.Stopped
            }
            if (screen?.next == true) return if (screen.byItself) Over.NextAuto else Over.NextPressed
            // "Skip intro" or "Skip" was chosen, or the credits button's countdown ran out (the skin's
            // VideoOSD.xml and Timers.xml): the jump is made from here, behind a dip to black.
            val asked = screen?.jump
            if (asked != null && SystemClock.elapsedRealtime() - jumpedAt > 1500) {
                val to = if (asked == Jump.Intro) plan?.intro?.to else plan?.credits?.takeIf { it.sceneAfter }?.to
                if (to != null) {
                    runCatching { setSkin("couch_jump", "") }
                    runCatching { jump(to + INTRO_SKIP_PAST, from = to) }
                    jumpedAt = SystemClock.elapsedRealtime()
                    if (asked == Jump.Intro && titlesAhead) { titlesAhead = false; runCatching { setSkin("couch_intro_auto", false) } }
                    android.util.Log.i("Couchlight", "video $id: jumped past its ${if (asked == Jump.Intro) "opening titles" else "closing credits"} (asked for)")
                }
            }
            if (introButtonDue && introButton != null) {
                introButtonDue = showButtonAt(now, introButton.from, "couch_intro_from")
            }
            if (creditsButtonDue && creditsButton != null) {
                creditsButtonDue = showButtonAt(now, creditsButton.from, "couch_next_from")
            }
            if (titlesAhead && titles != null) {
                val left = (titles.from * 1000).toLong() - now.timeMs
                val jumped = left in 0..JUMP_CLOSE_IN_MS && now.speed == 1 && runCatching { jumpPast(titles) }.getOrDefault(false)
                if (jumped || now.timeMs >= (titles.to * 1000).toLong() - 1000) {       // skipped, or wound past by hand
                    titlesAhead = false
                    runCatching { setSkin("couch_intro_auto", false) }
                }
                if (jumped) android.util.Log.i("Couchlight", "video $id: jumped over its opening titles")
            }
            // Coming up to the end of an episode that has a next one: when this one closes, Kodi is not
            // to switch the display back to the home screen's refresh rate only to switch it again a
            // second later for the next episode. (Each switch blanks the TV for a few seconds.)
            if (wantNext && now.totalMs > 120_000 && (now.leftMs <= KEEP_RATE_MS) != keepingRate) {
                val keep = now.leftMs <= KEEP_RATE_MS
                if (keep || now.leftMs > 2 * KEEP_RATE_MS) {        // skipped back out of the ending: as before
                    runCatching { leaveRateAtStop(keep) }
                    keepingRate = keep
                }
            }
            if (SystemClock.elapsedRealtime() - saved >= SAVE_EVERY_MS) {
                saved = SystemClock.elapsedRealtime()
                runCatching { writeResumePoint(isEpisode, id, now.seconds, now.totalSeconds) }
            }
            val showId = plan?.showId ?: 0
            if (showId > 0 && SystemClock.elapsedRealtime() - tracksLookedAt >= TRACKS_EVERY_MS) {
                tracksLookedAt = SystemClock.elapsedRealtime()
                val nowTracks = runCatching { currentTracks() }.getOrNull()
                if (nowTracks != null) {
                    val before = tracksSeen
                    // Changed since the last look, and not by applyTracks just now: chosen in Kodi's menus.
                    if (before != null && !nowTracks.sameAs(before) && SystemClock.elapsedRealtime() - tracksAppliedAt > 3_000) {
                        Tracks.remember(ctx, showId, nowTracks)
                        android.util.Log.i("Couchlight", "show $showId: audio and subtitles remembered (${nowTracks.describe()})")
                    }
                    tracksSeen = nowTracks
                }
            }
            // While a button is up, OK on it is to be acted on at once, and the black sheet for the dip
            // is kept ready (see Curtain.prepare).
            val buttonUp = (introButton != null && now.timeMs >= introButton.from * 1000 - PROMPT_LEAD_MS && now.timeMs < (introButton.to - INTRO_PROMPT_ENDS_EARLY) * 1000) ||
                (creditsButton != null && now.timeMs >= creditsButton.from * 1000 - PROMPT_LEAD_MS && now.timeMs < creditsButton.to * 1000 + 15_000)
            if (buttonUp) Curtain.prepare(ctx, keepMs = 1500)
            delay(if (now.leftMs < NEAR_END_MS) NEAR_END_TICK_MS else if (buttonUp) FAST_TICK_MS else TICK_MS)
        }
    }

    /**
     * Switches a button on (the skin setting [setting], one of the couch_*_from seconds) so that it is
     * seen [atSeconds] into the video, if that is just ahead: a second or so before, the player's clock
     * is followed to the moment (see waitForPlayerTime), and the setting is lowered to the second the
     * player is in. Returns false once nothing more is to be done (switched on, or the moment passed).
     */
    private suspend fun showButtonAt(now: Playing, atSeconds: Double, setting: String): Boolean {
        val atMs = (atSeconds * 1000).toLong() - PROMPT_LEAD_MS
        val left = atMs - now.timeMs
        if (left < -1000) return false                      // already past: the skin's own second has it
        if (left > JUMP_CLOSE_IN_MS || now.speed != 1) return true
        if (runCatching { waitForPlayerTime(atMs) }.getOrDefault(false)) runCatching { setSkin(setting, (atMs / 1000).toString()) }
        return false
    }

    /**
     * Jumps over opening titles that are skipped without asking, so that it looks like a cut in the
     * episode itself: called when the titles are a second or so ahead, it follows the player's own
     * clock and orders the jump [JUMP_LEAD_MS] before their first picture (Kodi plays on for about
     * that long after the order, measured 2026-11-29). The dip to black that covers it is timed so the
     * picture is black exactly where the titles would begin (see [jump]). Kodi's skin could make the
     * jump too, and does if this does not happen, but it only knows whole seconds: a second or two of
     * the titles would show first. False if nothing was done: the video was paused, wound or moved
     * elsewhere in the meantime.
     */
    private suspend fun jumpPast(titles: Intro): Boolean {
        runCatching { setSkin("couch_skipping", true) }     // no seek bar for this jump
        // The fade starts this far ahead of the titles' first picture, so it is black on screen just before it.
        val at = (titles.from * 1000).toLong() - JUMP_LEAD_MS - DIP_SEEK_AFTER_MS
        if (!waitForPlayerTime(at, soonMs = 500) { Curtain.prepare(ctx) }) { Curtain.unprepare(); return false }
        jump(titles.to + INTRO_SKIP_PAST, from = titles.to)
        return true
    }

    /**
     * Jumps within the playing video to [seconds], behind a short dip to black: the picture fades
     * out, stays black while Kodi's player finds the new place, and fades back in once it plays there
     * (at or past [from], the end of what is skipped). Without the dip the picture stops dead for a
     * quarter of a second, goes black, and then shows a few pictures from just before the place asked
     * for (Kodi cannot land exactly), which for opening titles is their last picture: the show's name.
     * Finding the new place takes Kodi from half a second to over a second, depending on the file.
     * The seek bar is kept away afterwards (the skin's couchskipped timer, started through couch_skipping).
     */
    private suspend fun jump(seconds: Double, from: Double) {
        val player = videoPlayerId() ?: return
        Curtain.fadeDown(ctx, DIP_IN_MS, maxMs = 4000)
        delay(DIP_SEEK_AFTER_MS)
        call("Player.Seek", json("playerid" to player, "value" to json("time" to clock(seconds))))
        runCatching { setSkin("couch_skipping", true) }
        awaitPlayingFrom(player, (from * 1000).toLong(), maxMs = 3000)
        Curtain.lift(DIP_OUT_MS)
    }

    /**
     * Waits (up to [maxMs]) after a jump until Kodi plays at or past [fromMs]. Straight after the order
     * Kodi's clock reads the place asked for; then it reads where the player really landed, and from
     * there it runs on. Playing means: the clock has left the first reading, reads [fromMs] or more,
     * and has moved on since the reading before.
     */
    private suspend fun awaitPlayingFrom(player: Int, fromMs: Long, maxMs: Long): Boolean {
        val until = SystemClock.elapsedRealtime() + maxMs
        var first: Long? = null
        var last = -1L
        var moved = false
        while (SystemClock.elapsedRealtime() < until) {
            val t = runCatching { call("Player.GetProperties", json("playerid" to player, "properties" to list("time"))).optJSONObject("time") }.getOrNull()
            if (t != null) {
                val now = ((t.optInt("hours") * 60L + t.optInt("minutes")) * 60 + t.optInt("seconds")) * 1000 + t.optInt("milliseconds")
                if (first == null) first = now else if (now != first) moved = true
                if (moved && now > last && now >= fromMs) return true
                last = now
            }
            delay(25)
        }
        return false
    }

    /**
     * Waits until the playing video's own clock reaches [atMs], to within a few milliseconds, and says
     * whether it did. Kodi only moves the clock it reports five times a second: it is read again and
     * again until it moves, which gives one fresh reading, and from there the time is counted here.
     * [soon] is run [soonMs] before the moment. False if the moment will not come that way: the video
     * was paused, wound or moved elsewhere, or the moment is more than about two seconds away.
     */
    private suspend fun waitForPlayerTime(atMs: Long, soonMs: Long = 0, soon: () -> Unit = {}): Boolean {
        val player = videoPlayerId() ?: return false
        /** The player's clock in ms, or null if it is not playing at normal speed. */
        suspend fun clockMs(): Long? {
            val p = call("Player.GetProperties", json("playerid" to player, "properties" to list("time", "speed")))
            val t = p.optJSONObject("time") ?: return null
            if (p.optInt("speed", 1) != 1) return null
            return ((t.optInt("hours") * 60L + t.optInt("minutes")) * 60 + t.optInt("seconds")) * 1000 + t.optInt("milliseconds")
        }
        var before = clockMs() ?: return false
        var fresh: Long
        var freshAt: Long
        val giveUp = SystemClock.elapsedRealtime() + 600
        while (true) {
            delay(12)
            val asked = SystemClock.elapsedRealtime()
            val now = clockMs() ?: return false
            val got = SystemClock.elapsedRealtime()
            if (now != before) { fresh = now; freshAt = (asked + got) / 2; break }
            if (got > giveUp) return false                  // the clock stands still: paused after all
            before = now
        }
        fun left() = atMs - fresh - (SystemClock.elapsedRealtime() - freshAt)
        if (left() > JUMP_CLOSE_IN_MS + 500 || left() < -300) return false      // it has been moved elsewhere
        var soonDue = soonMs > 0
        if (left() > 250) {
            if (soonDue && left() > soonMs) { delay(left() - soonMs); soon(); soonDue = false }
            // A last look shortly before, in case it was paused or wound in the meantime.
            if (left() > 150) delay(left() - 150)
            val now = clockMs() ?: return false
            if (abs((atMs - now) - left()) > 450) return false
        }
        if (soonDue) soon()
        left().let { if (it > 0) delay(it) }
        return true
    }

    /** A jump the skin asks for (skin string couch_jump): past the opening titles, or past closing credits that more of the episode follows. */
    private enum class Jump { Intro, Credits }

    private class Screen(val fullscreen: Boolean, val leaving: Boolean, val next: Boolean, val byItself: Boolean, val jump: Jump?)

    /**
     * Whether the video still fills the screen, whether Back has been pressed in the player (see the
     * keymap), whether it is time for the next episode: because "Next episode" was chosen during
     * the credits (see the skin's VideoOSD.xml), or [byItself], because its countdown ran out (the
     * skin's couchcountnext timer; a press switches couch_next_auto off first), and whether a jump
     * has been asked for.
     */
    private suspend fun screen(): Screen {
        val intro = "String.IsEqual(Skin.String(couch_jump),intro)"
        val credits = "String.IsEqual(Skin.String(couch_jump),credits)"
        val names = list("VideoPlayer.IsFullscreen", "Skin.HasSetting(couch_leave)", "Skin.HasSetting(couch_next)", "Skin.HasSetting(couch_next_auto)", intro, credits)
        val flags = call("XBMC.GetInfoBooleans", json("booleans" to names))
        return Screen(
            flags.optBoolean("VideoPlayer.IsFullscreen", true),
            flags.optBoolean("Skin.HasSetting(couch_leave)"),
            flags.optBoolean("Skin.HasSetting(couch_next)"),
            flags.optBoolean("Skin.HasSetting(couch_next_auto)"),
            if (flags.optBoolean(intro)) Jump.Intro else if (flags.optBoolean(credits)) Jump.Credits else null,
        )
    }

    /** Changes one of the player look's settings (they are how the launcher and the skin talk to each other). */
    private suspend fun setSkin(name: String, value: Any) {
        call("Settings.SetSkinSettingValue", json("setting" to name, "value" to value))
    }

    /** Takes back "time for the next episode" (see [screen]), and with it the skin's black sheet. The countdown goes first, or it would fire again. */
    private suspend fun clearNext() {
        runCatching { setSkin("couch_next_auto", false) }
        setSkin("couch_next", false)
    }

    /** When [applyTracks] last switched a track: what [watch] sees change just after is not someone's choice. */
    @Volatile private var tracksAppliedAt = 0L

    private suspend fun trackState(player: Int): JSONObject = call(
        "Player.GetProperties",
        json("playerid" to player, "properties" to list("currentaudiostream", "audiostreams", "currentsubtitle", "subtitles", "subtitleenabled")),
    )

    /** The audio track and subtitles in use in the playing video, or null if none is playing. */
    private suspend fun currentTracks(): Tracks.Choice? = videoPlayerId()?.let { Tracks.Choice.of(trackState(it)) }

    /**
     * Switches the playing episode to the audio track and subtitles last chosen for its show (see
     * [Tracks]), where they differ. Nothing happens for a show nothing was ever chosen for. Switching
     * the audio makes Kodi start its sound again, so this is done as the episode starts, behind the
     * curtain where possible.
     */
    private suspend fun applyTracks(showId: Int) {
        val want = Tracks.get(ctx, showId) ?: return
        val player = videoPlayerId() ?: return
        val now = trackState(player)
        want.audio?.find(Tracks.list(now.optJSONArray("audiostreams")))?.let { i ->
            if (i != now.optJSONObject("currentaudiostream")?.optInt("index", -1)) {
                tracksAppliedAt = SystemClock.elapsedRealtime()
                call("Player.SetAudioStream", json("playerid" to player, "stream" to i))
            }
        }
        val on = now.optBoolean("subtitleenabled")
        if (!want.subtitlesOn) {
            if (on) {
                tracksAppliedAt = SystemClock.elapsedRealtime()
                call("Player.SetSubtitle", json("playerid" to player, "subtitle" to "off"))
            }
        } else want.subtitle?.find(Tracks.list(now.optJSONArray("subtitles")))?.let { i ->
            if (!on || i != now.optJSONObject("currentsubtitle")?.optInt("index", -1)) {
                tracksAppliedAt = SystemClock.elapsedRealtime()
                call("Player.SetSubtitle", json("playerid" to player, "subtitle" to i, "enable" to true))
            }
        }
    }

    /**
     * Kodi switches the display to a video's own rate (24 Hz for most films and shows) and back when
     * the video stops. [leave] true tells it to leave the display alone at the next stop; false is the
     * normal state. Leaving it alone is right in two cases:
     *
     *  - one episode making way for the next: switching back and forth again within a second blanks
     *    the TV twice and takes Kodi five seconds or more to recover from;
     *  - a stop while Kodi is hidden (Home button, the Shield going to sleep): Kodi can only switch
     *    while it is on screen, and trying without leaves it confused (see [displayLeftWrong]).
     *    Android puts the display right by itself as soon as the home screen is in front.
     *
     * Returns false, and changes nothing, if refresh-rate switching in Kodi is off or set to "always".
     */
    private suspend fun leaveRateAtStop(leave: Boolean): Boolean {
        val mode = call("Settings.GetSettingValue", json("setting" to RATE_SETTING)).optInt("value", -1)
        if (mode != RATE_START_STOP && mode != RATE_START) return false
        val want = if (leave) RATE_START else RATE_START_STOP
        if (mode != want) call("Settings.SetSettingValue", json("setting" to RATE_SETTING, "value" to want))
        return true
    }

    /**
     * Counts an episode as watched after "Next episode" was chosen in its credits. Kodi only does
     * that by itself from 90 % of the way through, and otherwise keeps it as "stopped part-way".
     * Written twice: Kodi does its own bookkeeping for the file it has just closed at about the same time.
     */
    private fun countAsWatched(episodeId: Int, playedBefore: Int) {
        appScope.launch {
            for (wait in longArrayOf(400, 2500)) {
                delay(wait)
                runCatching {
                    val now = call("VideoLibrary.GetEpisodeDetails", json("episodeid" to episodeId, "properties" to list("playcount")))
                        .optJSONObject("episodedetails")?.optInt("playcount") ?: 0
                    call(
                        "VideoLibrary.SetEpisodeDetails",
                        json("episodeid" to episodeId, "playcount" to maxOf(now, playedBefore + 1), "resume" to json("position" to 0, "total" to 0)),
                    )
                }
            }
        }
    }

    /**
     * True if Kodi has just counted the episode as watched. Catches the end being reached by
     * skipping forward (through the closing credits, say) rather than by playing up to it.
     */
    private suspend fun finished(episodeId: Int, playedBefore: Int): Boolean {
        repeat(4) {
            val count = runCatching {
                call("VideoLibrary.GetEpisodeDetails", json("episodeid" to episodeId, "properties" to list("playcount")))
                    .optJSONObject("episodedetails")?.optInt("playcount")
            }.getOrNull()
            if (count != null && count > playedBefore) return true
            delay(150)
        }
        return false
    }

    /** True if no button has been pressed in Kodi for this many seconds. */
    private suspend fun nothingPressedFor(seconds: Long): Boolean {
        val idle = "System.IdleTime($seconds)"
        return call("XBMC.GetInfoBooleans", json("booleans" to list(idle))).optBoolean(idle)
    }

    /**
     * Waits (up to ~6 s) until the wanted video is on screen and moving, with nothing of Kodi's drawn
     * over it. True if it is, false if the wait ran out, null if Back was pressed in the meantime.
     */
    private suspend fun awaitPicture(isEpisode: Boolean, id: Int): Boolean? {
        var first = -1L
        repeat(60) {
            if (runCatching { screen().leaving }.getOrDefault(false)) return null
            noteRate()
            val now = runCatching { if (isShowing(isEpisode, id)) playTimeMs() else null }.getOrNull()
            if (now != null && first >= 0 && now != first && pictureIsClean()) return true
            if (now != null && first < 0) first = now
            delay(100)
        }
        return false
    }

    private suspend fun isShowing(isEpisode: Boolean, id: Int): Boolean {
        val player = videoPlayerId() ?: return false
        val item = call("Player.GetItem", json("playerid" to player)).optJSONObject("item") ?: return false
        return item.optInt("id") == id && item.optString("type") == (if (isEpisode) "episode" else "movie")
    }

    /**
     * Waits (up to ~3 s) until Kodi has closed the video and its full-screen window, and with that
     * reset the display. False if the wait ran out.
     */
    private suspend fun awaitMenu(): Boolean {
        val names = list("Window.IsActive(fullscreenvideo)", "Player.HasMedia")
        repeat(40) {
            val flags = runCatching { call("XBMC.GetInfoBooleans", json("booleans" to names)) }.getOrNull()
            if (flags != null && !flags.optBoolean("Window.IsActive(fullscreenvideo)") && !flags.optBoolean("Player.HasMedia")) return true
            delay(75)
        }
        return false
    }

    /** Notes whether the video has the display running at another refresh rate than the home screen (see [displayLeftWrong]). */
    private fun noteRate() {
        if (!differentRate && abs(refreshRate() - homeRate) > 0.5f) differentRate = true
    }

    /** The display's refresh rate right now, in Hz. */
    private fun refreshRate(): Float =
        ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f

    /**
     * Brings Kodi to the front, restarting it first if the last video left its display handling in a
     * broken state (see [displayLeftWrong]). [prepare] is run when Kodi is able to take orders.
     */
    suspend fun bringToFront(prepare: suspend () -> Unit = {}) {
        if (!displayLeftWrong) {
            runCatching { prepare() }
            ctx.launchPackage(KODI_PACKAGE)
            return
        }
        displayLeftWrong = false
        android.util.Log.i("Couchlight", "restarting Kodi before showing it")
        // Kodi is asked to close itself: Android does not let the launcher close it on this Shield.
        runCatching { call("Application.Quit") }
        var waited = 0
        while (waited++ < 40 && answers()) delay(100)          // it goes quiet after about a second...
        // ...but needs a few seconds more to be gone, and there is no way to see when. Started before
        // that, the new Kodi is taken down together with the old one, and Android puts the home
        // screen back in front. That is the sign: start it, and start it again if the home screen
        // comes back.
        var launchedAt = 0L
        repeat(80) { n ->                                       // up to ~20 s
            if (launcherInFront && SystemClock.elapsedRealtime() - launchedAt > 1000) {
                launchedAt = SystemClock.elapsedRealtime()
                ctx.launchPackage(KODI_PACKAGE)
            } else if (!launcherInFront && answers()) {
                runCatching { prepare() }
                return
            }
            if (n % 8 == 0) Curtain.drop(ctx)                   // stays down for as long as this takes
            delay(250)
        }
    }

    /** True if Kodi is running and answering. */
    suspend fun answers() = runCatching { call("JSONRPC.Ping") }.isSuccess

    // --- Next episode, "Skip intro" and "Next episode" ---------------------------------------

    /**
     * What is known about the episode being played: its opening titles, where its closing credits
     * start, what follows it, how often it has been watched.
     */
    private class Plan(
        val intro: Intro?,
        val next: Episode?,
        val playcount: Int,
        val file: String = "",
        val credits: Credits? = null,
        val nextIntro: Intro? = null,       // the opening titles of [next]
        val resumeAt: Double = 0.0,         // where the episode was left, in seconds; 0 if it was not
        val alwaysIntro: Boolean = false,   // "Always play intro" is on for this show
        val skipsIntro: Boolean = false,    // this show's opening titles are skipped without asking: in this episode...
        val skipsNextIntro: Boolean = false,// ...and in the one after it, once this one is over
        val showId: Int = 0,
    ) {
        /**
         * True if this episode's opening titles are skipped without asking. That takes the show's
         * first episode having been watched (the titles have been seen once), "Always play intro"
         * being off for the show, and both ends of the titles being known exactly.
         */
        val introByItself get() = skipsIntro && intro != null && intro.sure && intro.length > 0 && intro.to - intro.from >= 10

        /** Set once the skin has been told: the episode was inside titles that are skipped by themselves at that moment. */
        @Volatile var startedInTitles = false

        /** Set once the skin has been told: the titles "Skip intro" is offered for, and the credits the credits button is offered for. */
        @Volatile var introPrompt: Intro? = null
        @Volatile var creditsPrompt: Credits? = null

        /**
         * Where to start the episode, in seconds, instead of at its beginning or at the place it was
         * left at: just past titles that are skipped anyway, if it would otherwise start inside them
         * (or with them). Null to start as usual.
         */
        fun startPast(resume: Boolean): Double? {
            val titles = intro?.takeIf { introByItself } ?: return null
            val at = if (resume) resumeAt else 0.0
            val opensWithThem = titles.from <= INTRO_AT_START && at <= titles.from
            return if (opensWithThem || (at >= titles.from && at < titles.to)) titles.to + INTRO_SKIP_PAST else null
        }
    }

    /**
     * Works out the [Plan] for an episode (or takes the one made [ready] beforehand) and tells Kodi's
     * skin about the episode's prompts, without holding up playback. To be called once the episode's
     * picture is moving: what is switched on depends on where the episode has started.
     * [justWatched] is the episode that has just finished, if one has; [countDown] false leaves
     * "Next episode" without its countdown.
     */
    private fun planAsync(episodeId: Int, justWatched: Int = 0, countDown: Boolean = true, ready: Deferred<Plan?>? = null): Deferred<Plan> = appScope.async {
        val plan = ready?.await() ?: runCatching { plan(episodeId, justWatched) }.getOrDefault(Plan(null, null, 0))
        val at = runCatching { playTimeMs() }.getOrNull()?.let { it / 1000.0 }
        // Skipped without asking only if the titles are still ahead, or just under way.
        val titles = plan.intro?.takeIf { plan.introByItself && at != null && at < it.to - INTRO_PROMPT_ENDS_EARLY - 1 }
        plan.startedInTitles = titles != null && at != null && at >= titles.from - 1
        if (runCatching { showIntroPrompt(episodeId, plan.intro, byItself = titles != null) }.getOrDefault(false) && titles == null) plan.introPrompt = plan.intro
        runCatching { showNextPrompt(episodeId, plan, at, countDown) }
        // Usually done already, behind the curtain; if what is known about the episode came too late for that, now.
        if (plan.showId > 0) runCatching { applyTracks(plan.showId) }
        plan
    }

    private suspend fun plan(episodeId: Int, justWatched: Int = 0): Plan {
        val details = call("VideoLibrary.GetEpisodeDetails", json("episodeid" to episodeId, "properties" to list("tvshowid", "playcount", "resume")))
            .optJSONObject("episodedetails") ?: return Plan(null, null, 0)
        val playcount = details.optInt("playcount")
        val showId = details.optInt("tvshowid")
        val all = cachedEpisodes(showId)?.takeIf { eps -> eps.any { it.id == episodeId } } ?: episodes(showId)
        val me = all.firstOrNull { it.id == episodeId } ?: return Plan(null, null, playcount)
        // What follows: the next episode in order. Specials (season 0) only follow other specials.
        val inOrder = all.filter { it.season > 0 || me.season == 0 }
        val next = inOrder.getOrNull(inOrder.indexOf(me) + 1)
        // Opening titles are skipped without asking once the show's first episode has been watched,
        // unless "Always play intro" is on for the show. (The list of episodes may be a little old:
        // an episode that has only just finished is asked about again.)
        val always = "show:$showId" in ctx.settings.first().playIntros
        val first = all.firstOrNull { it.season > 0 } ?: all.firstOrNull()
        val seenFirst = first != null && (first.watched || first.id == justWatched || (if (first.id == episodeId) playcount else playcount(first.id)) > 0)
        // The home screen normally has the whole show's files looked at already; make sure of this season,
        // including files changed since (a file's chapters can be edited after it was added).
        runCatching { Intros.learn(ctx, this, all.filter { it.season == me.season }, recheckMs = 0) }
        val intros = Intros.find(all)
        return Plan(
            intros[episodeId], next, playcount, me.file, Intros.credits(all)[episodeId], next?.let { intros[it.id] },
            resumeAt = details.optJSONObject("resume")?.optDouble("position", 0.0) ?: 0.0,
            alwaysIntro = always,
            skipsIntro = seenFirst && !always,
            skipsNextIntro = !always && (seenFirst || first?.id == episodeId),
            showId = showId,
        )
    }

    private suspend fun playcount(episodeId: Int): Int = runCatching {
        call("VideoLibrary.GetEpisodeDetails", json("episodeid" to episodeId, "properties" to list("playcount")))
            .optJSONObject("episodedetails")?.optInt("playcount")
    }.getOrNull() ?: 0

    /**
     * Tells Kodi's skin about the button in this episode's closing credits. It appears as they begin
     * (switched on at that moment from [watch]; on its own the skin would show it at the next whole
     * second) and is one of two things:
     *
     *  - "Next episode", when the episode is over where the credits start and another one follows.
     *    OK switches the skin setting couch_next on, which [watch] acts on.
     *  - "Skip", when more of the episode follows the credits. OK asks for the jump to it (couch_jump),
     *    which [watch] makes.
     *
     * If the credits were found for certain ([Credits.sure]) and are still ahead ([at] is where the
     * episode is now), the button counts down ([NEXT_COUNTDOWN] seconds, shown as a fill) and then acts
     * by itself; any button other than OK calls that off (the skin's couchnextcancel timer).
     * [countDown] false leaves "Next episode" without it. Credits that were not found, or nothing to
     * go on to, take the button away. What the skin does with all this is in its Includes.xml
     * (CouchNextNow), VideoOSD.xml, Timers.xml and Custom_1122_CouchNextEpisode.xml.
     */
    private suspend fun showNextPrompt(episodeId: Int, plan: Plan, at: Double?, countDown: Boolean) {
        setSkin("couch_next_id", "0")
        setSkin("couch_next_auto", false)
        plan.creditsPrompt = null
        val credits = plan.credits ?: return
        if (credits.length <= 0 || (!credits.sceneAfter && plan.next == null)) return
        val from = ceil(credits.from).toInt()
        // "Skip" goes away a little before the credits end, like "Skip intro"; "Next episode" stays to the end.
        val until = if (credits.sceneAfter) credits.to.toInt() - INTRO_PROMPT_ENDS_EARLY else 999_999
        if (until <= from + NEXT_COUNTDOWN + 2) return
        setSkin("couch_next_from", from.toString())
        setSkin("couch_next_to", until.toString())
        // Where "Skip" jumps to if the skin has to make the jump itself; 0 makes the button "Next episode".
        setSkin("couch_next_pct", if (credits.sceneAfter) percent(credits.to + INTRO_SKIP_PAST, credits.length) else "0")
        // The card above "Next episode": the next episode's still, code and length, and title.
        plan.next?.takeIf { !credits.sceneAfter }?.let { next ->
            setSkin("couch_next_thumb", next.thumb)
            setSkin("couch_next_code", "${next.code} · ${next.minutes} min")
            setSkin("couch_next_title", next.title)
        }
        setSkin("couch_next_id", episodeId.toString())
        if (credits.sure && (countDown || credits.sceneAfter) && at != null && at < credits.from - 1) setSkin("couch_next_auto", true)
        plan.creditsPrompt = credits
    }

    /**
     * Tells Kodi's skin when to offer "Skip intro" for this episode, and where to jump to if it has to
     * make the jump itself. The skin follows the player's own clock (see CouchIntroNow in the skin's
     * Includes.xml); [watch] switches the button on at the exact moment the titles begin. The id goes
     * in last, so the button can never show with half the numbers. False if there is nothing to offer.
     *
     * [byItself] says the titles are skipped without asking. "Skip intro" is then not shown, and the
     * jump is made from here, exactly as the titles begin (see [jumpPast]). The skin asks for it too,
     * once (its couchintroauto timer), a second or two into the titles: that is for an episode that
     * starts inside its titles, and in case the jump from here does not happen.
     */
    private suspend fun showIntroPrompt(episodeId: Int, intro: Intro?, byItself: Boolean): Boolean {
        suspend fun set(name: String, value: String) = setSkin(name, value)
        set("couch_intro_id", "0")
        setSkin("couch_intro_auto", false)
        if (intro == null || intro.length <= 0 || intro.to - intro.from < 10) return false
        set("couch_intro_from", (ceil(intro.from).toInt() + if (byItself) 1 else 0).toString())
        set("couch_intro_to", (intro.to.toInt() - INTRO_PROMPT_ENDS_EARLY).toString())
        // A touch past the mark: aimed exactly at it, the jump can land on the last frame of the titles.
        set("couch_intro_pct", percent(intro.to + INTRO_SKIP_PAST, intro.length))
        set("couch_intro_id", episodeId.toString())
        if (byItself) setSkin("couch_intro_auto", true)
        return true
    }

    /** A point in a video as the skin wants it for a jump: in percent of the video's length. */
    private fun percent(seconds: Double, length: Double) = String.format(java.util.Locale.US, "%.5f", seconds / length * 100)

    /** True when Kodi isn't drawing its loading icon or seek bar over the video. */
    private suspend fun pictureIsClean(): Boolean = runCatching {
        val flags = call(
            "XBMC.GetInfoBooleans",
            json("booleans" to list("Player.Caching", "Player.Seeking", "Player.DisplayAfterSeek", "Window.IsVisible(busydialog)")),
        )
        flags.keys().asSequence().none { flags.optBoolean(it) }
    }.getOrDefault(true)

    private suspend fun videoPlayerId(): Int? =
        call("Player.GetActivePlayers").optJSONArray("list").objects()
            .firstOrNull { it.optString("type") == "video" }?.optInt("playerid")

    /** True while Kodi has a video playing or paused. False if Kodi can't be reached. */
    suspend fun isPlayingVideo(): Boolean = runCatching { videoPlayerId() != null }.getOrDefault(false)

    /**
     * Stops video playback (Kodi remembers the position). Returns true if something was playing.
     * This is the way out when the home screen is already in front (Home button) and as a fallback;
     * Back in the player is dealt with inside Kodi (see [watch]).
     */
    suspend fun stopVideo(): Boolean {
        val id = videoPlayerId() ?: return false
        // Kodi itself forgets the position if you stop in the first three minutes. Note where
        // we are and write it after stopping, so even a few seconds in counts as "in progress".
        val playing = runCatching {
            call("Player.GetItem", json("playerid" to id)).optJSONObject("item")
        }.getOrNull()
        val at = runCatching { position(id) }.getOrNull()
        // Behind the home screen, or with the Shield going to sleep, Kodi has no window left to put the
        // display back with, so it is told not to try. (That is undone once Kodi is seen to have
        // finished with the video, or else when the next video starts.) If it cannot be told, Kodi is
        // restarted before it is next shown.
        val hidden = launcherInFront || !ctx.getSystemService(android.os.PowerManager::class.java).isInteractive
        if (hidden && !runCatching { leaveRateAtStop(true) }.getOrDefault(false) && differentRate) {
            android.util.Log.i("Couchlight", "video stopped with Kodi hidden and the display at its own rate")
            displayLeftWrong = true
        }
        call("Player.Stop", json("playerid" to id))
        val type = playing?.optString("type")
        val itemId = playing?.optInt("id") ?: 0
        if (at != null && itemId > 0 && (type == "episode" || type == "movie")) {
            delay(600)
            val isEpisode = type == "episode"
            val position = maxOf(at.first, 1)
            runCatching { writeResumePoint(isEpisode, itemId, position, at.second) }
            keepPosition(isEpisode, itemId, position, at.second)
        }
        return true
    }

    /**
     * Writes where a video was left to the library a few times over the next seconds. Kodi does its
     * own bookkeeping after a stop and wipes any position under three minutes; when Kodi is hidden
     * that can happen seconds later. Writing the same value more than once is harmless.
     */
    private fun keepPosition(isEpisode: Boolean, id: Int, position: Int, total: Int) {
        appScope.launch {
            for (wait in longArrayOf(1500, 3000, 5000)) {
                delay(wait)
                if (isPlayingVideo()) break            // something new has started: leave it alone
                runCatching { writeResumePoint(isEpisode, id, position, total) }
            }
        }
    }

    /** Position and length of the playing video, in seconds. */
    private suspend fun position(player: Int): Pair<Int, Int> {
        val now = call("Player.GetProperties", json("playerid" to player, "properties" to list("time", "totaltime")))
        fun seconds(name: String) =
            now.optJSONObject(name)?.let { it.optInt("hours") * 3600 + it.optInt("minutes") * 60 + it.optInt("seconds") } ?: 0
        return seconds("time") to seconds("totaltime")
    }

    private suspend fun playTimeMs(): Long? {
        val player = videoPlayerId() ?: return null
        val t = call("Player.GetProperties", json("playerid" to player, "properties" to list("time"))).optJSONObject("time") ?: return null
        return ((t.optInt("hours") * 60L + t.optInt("minutes")) * 60 + t.optInt("seconds")) * 1000 + t.optInt("milliseconds")
    }

    private suspend fun writeResumePoint(isEpisode: Boolean, id: Int, position: Int, total: Int) {
        if (position < RESUME_FROM_SECONDS || total <= 0 || position > total * 0.92) return     // barely started, or in the credits
        call(
            if (isEpisode) "VideoLibrary.SetEpisodeDetails" else "VideoLibrary.SetMovieDetails",
            json(
                (if (isEpisode) "episodeid" else "movieid") to id,
                "resume" to json("position" to position, "total" to total),
                // Stamp it as watched just now, so the episode started most recently is the one
                // Continue watching offers, even if it only ran for a second.
                "lastplayed" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()),
            ),
        )
    }

    /** Size and modified time of each file in a folder, by full path: one Files.GetDirectory call. */
    suspend fun fileStamps(folder: String): Map<String, FileStamp> =
        call("Files.GetDirectory", json("directory" to folder, "media" to "files", "properties" to list("size", "lastmodified")))
            .optJSONArray("files").objects()
            .filter { it.optString("filetype") == "file" }
            .associate { it.optString("file") to FileStamp(it.optLong("size", -1), it.optString("lastmodified")) }

    /** A piece of a media file, read through Kodi's web server (it only serves files inside the library's folders). */
    suspend fun fileBytes(path: String, from: Long, count: Int): ByteArray = withContext(Dispatchers.IO) {
        // Kodi wants spaces as %20; URLEncoder writes them as "+".
        val c = connect("$base/vfs/" + URLEncoder.encode(path, "UTF-8").replace("+", "%20"))
        try {
            c.setRequestProperty("Range", "bytes=$from-${from + count - 1}")
            // 206 = just the piece asked for. A plain 200 would be the whole file from its start.
            if (c.responseCode != 206 && !(c.responseCode == 200 && from == 0L)) throw IOException("HTTP ${c.responseCode}")
            val piece = ByteArray(count)
            var got = 0
            c.inputStream.use { stream ->
                while (got < count) {
                    val n = stream.read(piece, got, count - got)
                    if (n < 0) break
                    got += n
                }
            }
            piece.copyOf(got)
        } finally {
            c.disconnect()
        }
    }

    // --- Artwork (all cached on disk by Images, so it also works while Kodi is down) -----

    /** Downloads artwork and crops it to exactly w x h pixels. */
    private fun download(path: String, w: Int, h: Int): Bitmap? {
        val c = connect("$base/image/" + URLEncoder.encode(path, "UTF-8"))
        val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        return Images.decodeCover(bytes, w, h)
    }

    private fun download(path: String, width: Int): Bitmap? {
        val c = connect("$base/image/" + URLEncoder.encode(path, "UTF-8"))
        val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        return Images.decode(bytes, width)
    }

    // Where each picture below is kept in the image cache. A tile asks for the cached copy first
    // (the cached* functions), so a picture already in memory is there on the tile's very first
    // frame, instead of an empty box for a frame or two (seen switching the Library row's tabs).
    private fun tileKey(item: KodiItem) = "tile${drawnPx(ShowW.value)}:${item.wide}|${item.poster}"
    private fun posterPath(item: KodiItem) = item.poster.ifEmpty { item.wide }
    private fun posterKey(item: KodiItem, compact: Boolean) = "poster${drawnPx(if (compact) CompactPosterW.value else PosterW.value)}:${posterPath(item)}"
    private fun logoKey(item: KodiItem) = "logo:${item.logo}"
    private fun thumbKey(e: Episode) = "ep${drawnPx(96f, grow = 1f)}:${e.thumb}"

    fun cachedTile(item: KodiItem): ImageBitmap? = Images.inMemory(tileKey(item))
    fun cachedPosterTile(item: KodiItem, compact: Boolean): ImageBitmap? = if (posterPath(item).isEmpty()) null else Images.inMemory(posterKey(item, compact))
    fun cachedLogo(item: KodiItem): ImageBitmap? = if (item.logo.isEmpty()) null else Images.inMemory(logoKey(item))
    fun cachedThumb(e: Episode): ImageBitmap? = if (e.thumb.isEmpty()) null else Images.inMemory(thumbKey(e))

    /** 16:9 tile image. Without wide art: the poster centred over a blurred copy of itself. */
    suspend fun tile(item: KodiItem): ImageBitmap? {
        val tw = drawnPx(ShowW.value)
        val th = drawnPx(ShowH.value)
        return Images.get(tileKey(item), item.tonesKey) {
            if (item.wide.isNotEmpty()) download(item.wide, tw, th)
            else if (item.poster.isNotEmpty()) download(item.poster, tw)?.let { poster ->
                val out = Images.blur(Images.cover(poster, tw, th), 20 * tw / 640).copy(Bitmap.Config.ARGB_8888, true)
                val w = th * poster.width / poster.height
                Canvas(out).drawBitmap(Images.cover(poster, w, th), (tw - w) / 2f, 0f, null)
                out.apply { setHasAlpha(false) }
            }
            else null
        }
    }

    /** Upright 2:3 poster for the poster tile style (falls back to the wide art, cropped). */
    suspend fun posterTile(item: KodiItem, compact: Boolean): ImageBitmap? {
        val path = posterPath(item)
        if (path.isEmpty()) return null
        val w = drawnPx(if (compact) CompactPosterW.value else PosterW.value)
        val h = drawnPx(if (compact) CompactPosterH.value else PosterH.value)
        return Images.get(posterKey(item, compact), item.tonesKey) { download(path, w, h) }
    }

    /** Clearlogo with a soft drop shadow baked in, so the tile can draw it as one image. */
    suspend fun logo(item: KodiItem): ImageBitmap? =
        if (item.logo.isEmpty()) null else Images.get(logoKey(item)) {
            download(item.logo, 640)?.let { logo ->
                val pad = 28
                val out = Bitmap.createBitmap(logo.width + 2 * pad, logo.height + 2 * pad, Bitmap.Config.ARGB_8888)
                val offset = IntArray(2)
                val blurred = Paint().apply { maskFilter = BlurMaskFilter(16f, BlurMaskFilter.Blur.NORMAL) }
                val shadow = logo.extractAlpha(blurred, offset)
                Canvas(out).apply {
                    drawBitmap(shadow, pad + offset[0].toFloat(), pad + offset[1] + 6f, Paint().apply { color = 0x990A0D14.toInt() })
                    drawBitmap(logo, pad.toFloat(), pad.toFloat(), null)
                }
                out
            }
        }

    /** Full-screen background: fanart shrunk to 320 px wide and blurred once, then cached. */
    suspend fun backdrop(item: KodiItem, blurLevel: Int): ImageBitmap? {
        val path = item.fanart.ifEmpty { item.poster }
        if (path.isEmpty()) return null
        return Images.get("blur$blurLevel:$path") {
            download(path, 320)?.let { Images.capBrightness(Images.blur(Images.cover(it, 320, 180), 3 * blurLevel), 140) }
        }
    }

    /** An episode's still at [widthDp] wide (16:9): a larger picture than [thumb]. */
    suspend fun still(e: Episode, widthDp: Float): ImageBitmap? =
        if (e.thumb.isEmpty()) null
        else drawnPx(widthDp, grow = 1f).let { w -> Images.get("ep$w:${e.thumb}") { download(e.thumb, w, w * 9 / 16) } }

    suspend fun thumb(e: Episode): ImageBitmap? =
        if (e.thumb.isEmpty()) null
        else drawnPx(96f, grow = 1f).let { w -> Images.get(thumbKey(e)) { download(e.thumb, w, w * 9 / 16) } }

    /**
     * Artwork is stored at exactly the number of screen pixels it is drawn at (its focused,
     * slightly enlarged size). Shrinking a bigger picture on the fly made edges look jagged.
     */
    private fun drawnPx(dp: Float, grow: Float = FOCUS_GROW) = Math.round(dp * Images.density * grow)

    companion object {
        private val episodeCache = java.util.concurrent.ConcurrentHashMap<Int, List<Episode>>()

        /**
         * Most films and shows run at 24 pictures a second, and Kodi switches the display to that rate
         * for them and back to 60 afterwards. It can only switch back while it has the screen. If a
         * video is stopped after Kodi was hidden (Home button during the video, or the Shield going
         * to sleep in the middle of one) and Kodi tries anyway, it is left with the wrong idea of what
         * the display is doing: the next time it comes to the front it freezes for five seconds,
         * starts the next video with 10 to 20 seconds of black, and now and then locks up for good.
         *
         * So for such a stop Kodi is first told to leave the display alone (see leaveRateAtStop), and
         * Android puts it right. Only if that cannot be done is the case noted here, and Kodi restarted
         * before it is next shown (see bringToFront): about ten seconds, and a clean slate. Back never
         * gets here: there the video is stopped while Kodi is still on screen.
         *
         * Tried and dropped (2026-11-29): stopping the video the instant the home screen appears (Kodi
         * loses its window about 0.4 s after Home; it made it only two times in three), making the
         * launcher see-through so that Kodi keeps its window (Kodi then waits five seconds for a
         * change of refresh rate that Android has already made), and restarting Kodi after every such
         * stop (that includes the Shield going to sleep with a video paused, and it made the next
         * video take ten seconds to start).
         */
        @Volatile private var displayLeftWrong = false

        /** Has Kodi restarted before it is next brought to the front. */
        fun restartBeforeNextUse() {
            android.util.Log.i("Couchlight", "Kodi does not answer: it will be restarted before it is next shown")
            displayLeftWrong = true
        }
        @Volatile private var differentRate = false     // the video being watched has the display at another rate than the home screen
        @Volatile private var homeRate = 0f             // the display's refresh rate while the home screen is showing

        private const val MAX_SHOWS = 20
        private const val FOCUS_GROW = 1.08f    // how much a focused tile is enlarged (see HeroTile)

        /** The in-progress episode if there is one, otherwise the first unwatched one. */
        fun nextUp(all: List<Episode>): Episode? {
            // Ignore specials (season 0) unless the show has nothing else.
            val eps = all.filter { it.season > 0 }.ifEmpty { all }
            return eps.filter { it.position > 0 && !it.watched }.maxByOrNull { it.lastPlayed }
                ?: eps.firstOrNull { !it.watched }
        }

        // The last rows we showed, so the home screen can draw instantly on the next start.
        private fun cacheFile(ctx: Context, name: String) = File(ctx.filesDir, "$name.json")

        private fun saveCache(ctx: Context, items: List<KodiItem>, name: String = "kodi_row") {
            val arr = JSONArray()
            items.forEach {
                arr.put(
                    json(
                        "isShow" to it.isShow, "id" to it.id, "title" to it.title, "subtitle" to it.subtitle,
                        "pill" to it.pill, "progress" to it.progress.toDouble(), "wide" to it.wide, "titleInArt" to it.titleInArt,
                        "poster" to it.poster, "fanart" to it.fanart, "logo" to it.logo,
                        "lastPlayed" to it.lastPlayed, "playId" to it.playId,
                        "year" to it.year, "setId" to it.setId, "setTitle" to it.setTitle, "setPoster" to it.setPoster,
                    )
                )
            }
            runCatching { cacheFile(ctx, name).writeText(arr.toString()) }
        }

        fun loadCache(ctx: Context, name: String = "kodi_row"): List<KodiItem> = runCatching {
            JSONArray(cacheFile(ctx, name).readText()).objects().map {
                KodiItem(
                    it.getBoolean("isShow"), it.getInt("id"), it.getString("title"), it.getString("subtitle"),
                    it.getString("pill"), it.getDouble("progress").toFloat(), it.getString("wide"), it.getBoolean("titleInArt"),
                    it.getString("poster"), it.getString("fanart"), it.getString("logo"),
                    it.getString("lastPlayed"), it.getInt("playId"),
                    it.optInt("year"), it.optInt("setId"), it.optString("setTitle"), it.optString("setPoster"),
                )
            }
        }.getOrDefault(emptyList())

        /**
         * Movies that belong to the same collection (MIN_COLLECTION or more of them in the library) are shown
         * as one tile, placed where the first of them would have been. Opening it lists the parts.
         */
        fun groupCollections(movies: List<KodiItem>): List<KodiItem> {
            val sets = movies.filter { it.setId > 0 }.groupBy { it.setId }.filterValues { it.size >= MIN_COLLECTION }
            val done = HashSet<Int>()
            return movies.mapNotNull { m ->
                val parts = sets[m.setId] ?: return@mapNotNull m
                if (!done.add(m.setId)) return@mapNotNull null
                val inOrder = parts.sortedBy { it.year }
                m.copy(
                    title = m.setTitle.removeSuffix(" Collection"),
                    subtitle = "${parts.size} movies",
                    pill = "", progress = 0f,
                    poster = m.setPoster.ifEmpty { inOrder.first().poster },
                    members = inOrder,
                )
            }
        }
    }
}

// --- Small JSON helpers ------------------------------------------------------

private fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }
private fun list(vararg items: Any) = JSONArray(items.toList())
private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else List(length()) { getJSONObject(it) }

/** First non-empty art path among the given kinds, e.g. art.first("landscape", "fanart"). */
private fun JSONObject?.first(vararg kinds: String): String =
    if (this == null) "" else kinds.firstNotNullOfOrNull { k -> optString(k).takeIf { it.isNotEmpty() } } ?: ""

/**
 * Which image fills the tile. "Landscape" art normally has the show's title painted on it,
 * so it is only used when there is no clearlogo to overlay; with a clearlogo we use clean
 * fanart and let the logo be the title. This avoids showing the title twice.
 */
private fun wideArt(art: JSONObject?): String =
    if (art.first("clearlogo").isNotEmpty()) art.first("fanart", "landscape", "thumb")
    else art.first("landscape", "fanart", "thumb")

private fun titleInArt(art: JSONObject?): Boolean =
    art.first("clearlogo").isEmpty() && art.first("landscape").isNotEmpty()

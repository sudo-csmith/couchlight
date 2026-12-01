package io.github.sudocsmith.couchlight

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Alternative artwork for one show or movie. Each entry is a TMDB "file_path" such as "/abc.jpg". */
class TmdbImages(val posters: List<String>, val backdrops: List<String>)

/**
 * The only part of the launcher that talks to the internet: The Movie Database (TMDB),
 * used by "Change artwork" and nothing else. Needs the user's own API key (Settings).
 */
object Tmdb {
    private const val API = "https://api.themoviedb.org/3"
    private const val MAX_CHOICES = 24

    fun thumbUrl(path: String) = "https://image.tmdb.org/t/p/w500$path"
    fun fullUrl(path: String) = "https://image.tmdb.org/t/p/original$path"

    private fun fetch(url: String): ByteArray {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 6000; readTimeout = 15000 }
        try {
            if (c.responseCode == 401) throw IllegalStateException("TMDB rejected the API key")
            if (c.responseCode != 200) throw IllegalStateException("TMDB answered ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private suspend fun getJson(url: String): JSONObject = withContext(Dispatchers.IO) { JSONObject(String(fetch(url))) }

    /** Posters and backdrops for a show (isShow) or movie. English and text-free images only. */
    suspend fun images(key: String, isShow: Boolean, tmdbId: Int): TmdbImages {
        val kind = if (isShow) "tv" else "movie"
        val reply = getJson("$API/$kind/$tmdbId/images?api_key=$key&include_image_language=en,null")
        fun paths(name: String): List<String> {
            val arr = reply.optJSONArray(name) ?: return emptyList()
            return List(arr.length()) { arr.getJSONObject(it).optString("file_path") }.filter { it.isNotEmpty() }.take(MAX_CHOICES)
        }
        return TmdbImages(paths("posters"), paths("backdrops"))
    }

    /** Finds the TMDB id by title when Kodi doesn't have one stored. */
    suspend fun search(key: String, isShow: Boolean, title: String, year: Int): Int? {
        val kind = if (isShow) "tv" else "movie"
        val yearParam = if (year <= 0) "" else if (isShow) "&first_air_date_year=$year" else "&year=$year"
        val reply = getJson("$API/search/$kind?api_key=$key&query=${URLEncoder.encode(title, "UTF-8")}$yearParam")
        return reply.optJSONArray("results")?.optJSONObject(0)?.optInt("id")?.takeIf { it > 0 }
    }

    /** Small preview for the picker grid, cached on disk like every other image. */
    suspend fun thumb(path: String): ImageBitmap? = Images.get("tmdb:$path") {
        Images.decode(fetch(thumbUrl(path)), 400)
    }
}

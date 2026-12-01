package io.github.sudocsmith.couchlight

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The audio track and subtitles chosen for each show, so that its next episode plays the same way,
 * as on the streaming services. A choice is taken from what is in use whenever it is changed in
 * Kodi's menus during an episode (Kodi.watch), and put back when one of the show's episodes starts
 * (Kodi.applyTracks). Nothing is done for a show until something has been changed in it once.
 * Kept in files/tracks.json, by show id.
 *
 * A track is recognised by its name (the title the file gives it), then by its place in the list if
 * the list is as long as before, then by its language: these files call every track "eng", the
 * Japanese ones too, so the language alone says little.
 */
object Tracks {
    class Pick(val index: Int, val name: String, val language: String, val count: Int) {
        /** The index of this track among [list] (Kodi's audiostreams or subtitles), or null if it is not there. */
        fun find(list: List<JSONObject>): Int? {
            fun idx(o: JSONObject) = o.optInt("index", -1)
            val named = if (name.isNotEmpty()) list.filter { it.optString("name") == name } else emptyList()
            if (named.size == 1) return idx(named[0])
            if (named.size > 1) return idx(named.firstOrNull { idx(it) == index } ?: named[0])
            if (list.size == count) list.firstOrNull { idx(it) == index }?.let { return idx(it) }
            val sameLanguage = if (language.isEmpty()) emptyList() else list.filter { it.optString("language") == language }
            return if (sameLanguage.size == 1) idx(sameLanguage[0]) else null
        }

        fun toJson(): JSONObject = JSONObject().put("i", index).put("n", name).put("l", language).put("c", count)

        companion object {
            fun of(o: JSONObject?, count: Int): Pick? =
                o?.takeIf { it.optInt("index", -1) >= 0 }?.let { Pick(it.optInt("index"), it.optString("name"), it.optString("language"), count) }

            fun fromJson(o: JSONObject?): Pick? =
                o?.let { Pick(it.optInt("i", -1), it.optString("n"), it.optString("l"), it.optInt("c")) }
        }
    }

    class Choice(val audio: Pick?, val subtitle: Pick?, val subtitlesOn: Boolean) {
        fun sameAs(o: Choice) = audio?.index == o.audio?.index && subtitle?.index == o.subtitle?.index && subtitlesOn == o.subtitlesOn

        fun describe() = "audio " + (audio?.let { "${it.index} \"${it.name}\"" } ?: "-") +
            ", subtitles " + (if (!subtitlesOn) "off" else subtitle?.let { "${it.index} \"${it.name}\"" } ?: "-")

        fun toJson(): JSONObject = JSONObject().put("on", subtitlesOn).put("a", audio?.toJson() ?: JSONObject.NULL).put("s", subtitle?.toJson() ?: JSONObject.NULL)

        companion object {
            /** From Kodi's Player.GetProperties answer (currentaudiostream, audiostreams, currentsubtitle, subtitles, subtitleenabled). */
            fun of(p: JSONObject) = Choice(
                Pick.of(p.optJSONObject("currentaudiostream"), p.optJSONArray("audiostreams")?.length() ?: 0),
                Pick.of(p.optJSONObject("currentsubtitle"), p.optJSONArray("subtitles")?.length() ?: 0),
                p.optBoolean("subtitleenabled"),
            )

            fun fromJson(o: JSONObject) = Choice(Pick.fromJson(o.optJSONObject("a")), Pick.fromJson(o.optJSONObject("s")), o.optBoolean("on"))
        }
    }

    private var known: MutableMap<Int, Choice>? = null

    private fun file(ctx: Context) = File(ctx.filesDir, "tracks.json")

    private fun load(ctx: Context): MutableMap<Int, Choice> = known ?: HashMap<Int, Choice>().also { map ->
        runCatching {
            val all = JSONObject(file(ctx).readText())
            for (k in all.keys()) map[k.toInt()] = Choice.fromJson(all.getJSONObject(k))
        }
        known = map
    }

    /** What was last chosen for the show, or null if nothing ever was. */
    suspend fun get(ctx: Context, showId: Int): Choice? = withContext(Dispatchers.IO) { synchronized(this@Tracks) { load(ctx)[showId] } }

    suspend fun remember(ctx: Context, showId: Int, choice: Choice) = withContext(Dispatchers.IO) {
        synchronized(this@Tracks) {
            val map = load(ctx)
            map[showId] = choice
            val all = JSONObject()
            for ((k, v) in map) all.put(k.toString(), v.toJson())
            runCatching { file(ctx).writeText(all.toString()) }
        }
    }

    /** Kodi's lists as plain lists. */
    fun list(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else List(a.length()) { a.getJSONObject(it) }
}

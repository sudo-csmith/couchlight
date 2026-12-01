package io.github.sudocsmith.couchlight

import android.content.Context
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

/**
 * An episode's opening titles, in seconds from the start of the file. [length] is the whole episode's.
 * [sure] says that both ends are chapter marks (rules 0 and 1 in [Intros]). Otherwise where the titles
 * start is an estimate: good enough to offer "Skip intro" at, not good enough to skip without asking.
 */
class Intro(val from: Double, val to: Double, val length: Double, val sure: Boolean = true)

/**
 * An episode's closing credits, in seconds from the start of the file. [length] is the whole episode's.
 * [sure] says they were found by rule 0 or 1 of [Intros.credits]: a named chapter, or a clip that is
 * the same every week. [sceneAfter] says that more of the episode follows them (only ever true when [sure]).
 */
class Credits(val from: Double, val to: Double, val length: Double, val sure: Boolean, val sceneAfter: Boolean)

/**
 * Finds each episode's opening titles for "Skip intro", and its closing credits for "Next episode"
 * (see [credits]), from the chapter marks inside the video files. Nothing is looked up online and
 * no audio or picture is examined.
 *
 *  0. Named: a chapter called "Intro" is the opening titles and one called "Credits" the closing
 *     credits, exactly (some tools and releases name chapters this way). An episode with such names
 *     but no "Intro" has no opening titles, and rules 1 and 2 are not tried on it.
 *
 * Most video files have chapter marks around the opening titles but do not name the chapters (or
 * call them "Chapter 01" and so on). What gives the opening away is that it is the same clip every week:
 *
 *  1. Exact: within a season, an early chapter whose LENGTH is the same in most episodes is the
 *     opening (the scenes around it differ in length from episode to episode).
 *  2. Estimate: some files have no mark where the opening starts, only where it ends, so the first
 *     chapter is "scene before the titles + titles". The opening is then taken to be the end of
 *     that first chapter, as long as it is in the show's other seasons (rule 1) or, failing that,
 *     as long as the shortest first chapter that keeps turning up. Where it ends is still exact.
 *
 * The files are read through Kodi's own web server, a few kilobytes of each (MKV only). What was
 * found is kept in a small file (chapters.json) with each file's size and modified time: a file is
 * looked at again when either changes (for example when a file is replaced or its chapters are
 * edited).
 */
object Intros {
    /**
     * One file's chapter marks: where each chapter starts and its name, if it has one. [size] and
     * [modified] are the file's when it was read (-1 and "" in entries saved before these were kept,
     * which therefore count as out of date).
     */
    private class Marks(
        val starts: List<Double>,
        val length: Double,
        val names: List<String?> = emptyList(),
        val size: Long = -1,
        val modified: String = "",
    ) {
        fun matches(stamp: FileStamp) = size == stamp.size && modified == stamp.modified
        fun stamped(stamp: FileStamp) = Marks(starts, length, names, stamp.size, stamp.modified)

        /** Whether the chapters carry the names of rule 0. */
        val named get() = names.any { n -> n != null && NAMES.any { it.equals(n, ignoreCase = true) } }
    }

    private class Chapter(val index: Int, val from: Double, val to: Double, val name: String? = null) {
        val length get() = to - from
        fun isCalled(n: String) = name.equals(n, ignoreCase = true)
    }

    private const val INTRO = "Intro"
    private const val CREDITS = "Credits"
    private val NAMES = listOf(INTRO, CREDITS)    // the chapter names of rule 0

    private const val MIN_LEN = 20.0            // opening titles are at least this long, in seconds...
    private const val MAX_LEN = 180.0           // ...and at most this
    private const val SAME = 1.5                // two chapters this close in length count as the same length
    private const val MIN_AGREE = 3             // how many episodes have to agree before anything is believed
    private const val LATE = 0.6                // closing credits start after this share of the episode
    private const val TAIL = 10.0               // a mark this close to the end of the file does not start a chapter
    private const val LAST_MIN = 15.0           // the last chapter is taken for the credits if it is at least this long...
    private const val LAST_MAX = 120.0          // ...and at most this
    private const val HEAD = 64 * 1024          // an MKV's index, track list and (usually) chapters are in here
    private const val CHAPTER_BLOCK = 128 * 1024
    private const val INDEX_BLOCK = 4 * 1024
    private const val RECHECK_MS = 30 * 60_000L // see [learn]

    // Matroska element ids (https://www.matroska.org/technical/elements.html)
    private const val SEGMENT = 0x18538067L
    private const val SEEK_HEAD = 0x114D9B74L
    private const val SEEK = 0x4DBBL
    private const val SEEK_ID = 0x53ABL
    private const val SEEK_POSITION = 0x53ACL
    private const val INFO = 0x1549A966L
    private const val TIMESTAMP_SCALE = 0x2AD7B1L
    private const val DURATION = 0x4489L
    private const val CHAPTERS = 0x1043A770L
    private const val EDITION = 0x45B9L
    private const val CHAPTER_ATOM = 0xB6L
    private const val CHAPTER_START = 0x91L
    private const val CHAPTER_DISPLAY = 0x80L
    private const val CHAP_STRING = 0x85L
    private const val CLUSTER = 0x1F43B675L

    private val known = ConcurrentHashMap<String, Marks>()       // by file path
    private val listed = ConcurrentHashMap<String, Long>()       // folder -> when Kodi last listed it (elapsedRealtime)
    @Volatile private var loaded = false

    private fun key(e: Episode) = e.file
    private fun store(ctx: Context) = File(ctx.filesDir, "chapters.json")

    private fun load(ctx: Context) {
        if (loaded) return
        runCatching {
            val all = JSONObject(store(ctx).readText())
            for (k in all.keys()) {
                val m = all.getJSONObject(k)
                val c = m.getJSONArray("c")
                val n = m.optJSONArray("n")
                known[k] = Marks(
                    List(c.length()) { c.getDouble(it) },
                    m.getDouble("d"),
                    if (n == null) emptyList() else List(n.length()) { n.optString(it).ifEmpty { null } },
                    m.optLong("s", -1),
                    m.optString("t"),
                )
            }
        }
        loaded = true
    }

    private fun save(ctx: Context) {
        val all = JSONObject()
        for ((k, m) in known) {
            val entry = JSONObject().put("d", m.length).put("c", JSONArray(m.starts)).put("s", m.size).put("t", m.modified)
            if (m.names.any { it != null }) entry.put("n", JSONArray(m.names.map { it ?: "" }))
            all.put(k, entry)
        }
        runCatching { store(ctx).writeText(all.toString()) }
    }

    /**
     * Reads the chapter marks of the given episodes' files: the ones not looked at yet, and the ones
     * whose size or modified time is not what it was when they were read. Kodi lists each folder once
     * for that. A folder listed less than [recheckMs] ago is not listed again unless it holds a file
     * not looked at yet: the home screen passes over every show each minute with the default (half
     * an hour), an episode about to play passes 0. Safe to cancel part-way: what was read is kept.
     */
    suspend fun learn(ctx: Context, kodi: Kodi, episodes: List<Episode>, recheckMs: Long = RECHECK_MS) {
        load(ctx)
        var read = 0
        var named = 0
        var failed = 0
        try {
            val files = episodes.map { key(it) }.filter { it.endsWith(".mkv", ignoreCase = true) }
            for ((folder, inFolder) in files.groupBy { it.substringBeforeLast('/') + "/" }) {
                val last = listed[folder]
                if (last != null && SystemClock.elapsedRealtime() - last < recheckMs && inFolder.all { known.containsKey(it) }) continue
                val stamps = try {
                    kodi.fileStamps(folder)
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (x: Exception) {
                    if (++failed >= 3) return
                    continue
                }
                listed[folder] = SystemClock.elapsedRealtime()
                for (file in inFolder) {
                    val stamp = stamps[file] ?: continue        // not in Kodi's listing (moved, drive not answering): left as it is
                    if (known[file]?.matches(stamp) == true) continue
                    val marks = try {
                        read(kodi, file)
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (x: Exception) {
                        // Can't be read just now (Kodi busy, the Shield falling asleep): tried again next time.
                        if (++failed >= 3) return
                        continue
                    }
                    known[file] = marks.stamped(stamp)
                    read++
                    if (marks.named) named++
                }
            }
        } finally {
            if (read > 0) {
                save(ctx)
                Log.i("Couchlight", "chapter marks read from $read file(s), $named with named chapters")
            }
        }
    }

    /**
     * Called with the length Kodi's player reports for a file. If that is not the length noted when
     * the file was looked at, the file has been replaced: forget it, so it is looked at again.
     */
    fun check(ctx: Context, file: String, seconds: Int) {
        val marks = known[file] ?: return
        if (marks.length > 0 && abs(marks.length - seconds) > 3) { known.remove(file); save(ctx) }
    }

    /** The opening titles of every episode that has them, by episode id. [episodes] is one whole show. */
    fun find(episodes: List<Episode>): Map<Int, Intro> {
        val out = HashMap<Int, Intro>()
        val marked = episodes.mapNotNull { e -> known[key(e)]?.takeIf { it.starts.size >= 2 }?.let { e to it } }
        val seasons = marked.groupBy { it.first.season }
        val lengths = HashMap<Int, Double>()        // season -> how long its opening titles run

        // 1. Exact: the early chapter that is the same length in most of the season's episodes.
        for ((season, eps) in seasons) {
            if (eps.size < MIN_AGREE) continue
            val early = eps.associate { (e, m) ->
                e.id to chapters(m).filter { it.length in MIN_LEN..MAX_LEN && it.from < min(m.length * 0.45, 600.0) }
            }
            var best = 0.0
            var agree = 0
            for (c in early.values.flatten()) {
                val n = early.values.count { cs -> cs.any { abs(it.length - c.length) <= SAME } }
                if (n > agree) { agree = n; best = c.length }
            }
            if (agree < maxOf(MIN_AGREE, ceil(eps.size * 0.5).toInt())) continue
            val matching = early.mapValues { (_, cs) -> cs.filter { abs(it.length - best) <= SAME } }
            // If two chapters of an episode fit, take the one in the place the opening usually has.
            val usual = matching.values.filter { it.size == 1 }.groupingBy { it[0].index }.eachCount().maxByOrNull { it.value }?.key ?: 0
            for ((e, m) in eps) {
                val fits = matching[e.id].orEmpty()
                val pick = fits.firstOrNull { it.index == usual } ?: fits.firstOrNull() ?: continue
                out[e.id] = Intro(pick.from, pick.to, m.length, sure = true)
            }
            lengths[season] = best
        }

        // 2. Estimate, for seasons where rule 1 found nothing: the opening is the end of the first chapter.
        val rest = seasons.filterKeys { it !in lengths }
        if (rest.isNotEmpty()) {
            val repeated = shortestRepeated(rest.values.flatten().map { (_, m) -> m.starts[1] - m.starts[0] })
            for ((season, eps) in rest) {
                val length = lengths.minByOrNull { abs(it.key - season) }?.value ?: repeated ?: continue
                for ((e, m) in eps) {
                    val end = m.starts[1]
                    if (m.starts[0] > 1.0 || end - m.starts[0] < length - SAME || end > min(m.length * 0.45, 900.0)) continue
                    out[e.id] = Intro(maxOf(m.starts[0], end - length), end, m.length, sure = false)
                }
            }
        }

        // 0. Named chapters overrule rules 1 and 2 (which still learn from these files' marks for the
        // others): the "Intro" chapter is the opening titles, and without one there are none.
        for ((e, m) in marked) {
            if (!m.named) continue
            val intro = chapters(m).firstOrNull { it.isCalled(INTRO) && it.length >= 1.0 }
            if (intro != null) out[e.id] = Intro(intro.from, intro.to, m.length, sure = true) else out.remove(e.id)
        }
        return out
    }

    /**
     * Each episode's closing credits, by episode id (for the "Next episode" prompt). [episodes] is
     * one whole show. Found the same way as the opening titles:
     *
     *  0. Named: the chapter called "Credits". A file with these names but no "Credits"
     *     chapter has no closing credits; nothing is guessed for it.
     *  1. Exact: within a season, a chapter near the end whose length is the same in most episodes
     *     is the closing titles. If two are (ending song, then a preview of next week), the earlier.
     *  2. Otherwise the chapter in the place the closing titles usually have, or else the last
     *     chapter if it is short: for shows whose credits differ in length from week to
     *     week, that is the credits. These are guesses ([Credits.sure] is false).
     *
     * For rules 0 and 1 it is also worked out what comes after the credits.
     * Nothing, or a piece that is the same length in most of the season's episodes (a look
     * at next week): the episode is over where the credits start. Anything else is taken to be more of
     * the episode ([Credits.sceneAfter]).
     */
    fun credits(episodes: List<Episode>): Map<Int, Credits> {
        val out = HashMap<Int, Credits>()
        val marked = episodes.mapNotNull { e -> known[key(e)]?.takeIf { it.starts.size >= 2 && it.length > 0 }?.let { e to it } }
        for ((_, eps) in marked.groupBy { it.first.season }) {
            // Each episode's chapters near its end, numbered from the end (1 = last). A mark in the
            // last few seconds is an end marker, not a chapter.
            fun fromEnd(m: Marks) = chapters(m).filter { m.length - it.from > TAIL }
                .let { all -> all.mapIndexed { i, c -> Chapter(all.size - i, c.from, c.to, c.name) } }
            val late = eps.associate { (e, m) ->
                e.id to fromEnd(m).filter { it.from > m.length * LATE && it.length in MIN_LEN..MAX_LEN }
            }
            val constant = ArrayList<Double>()      // chapter lengths that keep turning up
            if (eps.size >= MIN_AGREE) {
                val need = maxOf(MIN_AGREE, ceil(eps.size * 0.5).toInt())
                for (c in late.values.flatten()) {
                    if (constant.any { abs(it - c.length) <= SAME }) continue
                    if (late.values.count { cs -> cs.any { abs(it.length - c.length) <= SAME } } >= need) constant.add(c.length)
                }
            }
            val exact = HashMap<Int, Chapter>()
            val after = HashMap<Int, Double>()      // how much of the episode is left when its credits are over
            for ((e, m) in eps) {
                val credits = if (m.named) {
                    fromEnd(m).firstOrNull { it.isCalled(CREDITS) }
                } else {
                    late[e.id].orEmpty().filter { c -> constant.any { abs(it - c.length) <= SAME } }.minByOrNull { it.from }
                } ?: continue
                exact[e.id] = credits
                after[e.id] = (fromEnd(m).lastOrNull()?.to ?: credits.to) - credits.to
            }
            val usual = exact.values.groupingBy { it.index }.eachCount().maxByOrNull { it.value }?.key
            val most = maxOf(MIN_AGREE, ceil(exact.size * 0.5).toInt())
            for ((e, m) in eps) {
                val sure = exact[e.id]
                if (sure != null) {
                    val left = after[e.id] ?: 0.0
                    val everyWeek = left <= TAIL || after.values.count { abs(it - left) <= SAME } >= most
                    out[e.id] = Credits(sure.from, sure.to, m.length, sure = true, sceneAfter = !everyWeek)
                    continue
                }
                if (m.named) continue
                val guess = late[e.id].orEmpty().firstOrNull { it.index == usual }
                    ?: fromEnd(m).lastOrNull()?.takeIf { it.from > m.length * LATE && m.length - it.from in LAST_MIN..LAST_MAX }
                    ?: continue
                out[e.id] = Credits(guess.from, guess.to, m.length, sure = false, sceneAfter = false)
            }
        }
        return out
    }

    /** The shortest first-chapter length, if several episodes share it (see rule 2). */
    private fun shortestRepeated(firsts: List<Double>): Double? {
        val shortest = firsts.filter { it >= MIN_LEN }.minOrNull() ?: return null
        val same = firsts.filter { it >= shortest && it <= shortest + 2 * SAME }
        return if (shortest <= MAX_LEN && same.size >= MIN_AGREE) same.sorted()[same.size / 2] else null
    }

    private fun chapters(m: Marks): List<Chapter> {
        val marks = if (m.length > m.starts.last()) m.starts + m.length else m.starts
        return marks.zipWithNext().mapIndexed { i, (a, b) -> Chapter(i, a, b, m.names.getOrNull(i)) }
    }

    // --- Reading an MKV file's chapter list ------------------------------------------

    private class Element(val id: Long, val at: Int, val size: Long) {      // at: where its content starts
        fun end(data: ByteArray) = min(at + size, data.size.toLong()).toInt()
    }

    private suspend fun read(kodi: Kodi, path: String): Marks {
        val head = kodi.fileBytes(path, 0, HEAD)
        val segment = elements(head, 0, head.size).firstOrNull { it.id == SEGMENT } ?: return Marks(emptyList(), 0.0)
        val index = HashMap<Long, Long>()       // element id -> where it is, from the start of the segment's content
        var list: List<Pair<Double, String?>>? = null
        var scale = 1_000_000L
        var ticks = 0.0
        for (e in elements(head, segment.at, head.size)) {
            when (e.id) {
                SEEK_HEAD -> seekEntries(head, e).forEach { (id, where) -> index.putIfAbsent(id, where) }
                INFO -> for (i in elements(head, e.at, e.end(head))) when (i.id) {
                    TIMESTAMP_SCALE -> scale = uint(head, i.at, i.size.toInt())
                    DURATION -> ticks = float(head, i.at, i.size.toInt())
                }
                CHAPTERS -> if (e.at + e.size <= head.size) list = chapterList(head, e.at, e.end(head))
            }
            if (e.id == CLUSTER) break          // the picture and sound start here: nothing more to find
        }
        // A file edited after it was made can have a second index further on, which the first points to.
        if (list == null && CHAPTERS !in index) index[SEEK_HEAD]?.let { where ->
            val block = kodi.fileBytes(path, segment.at + where, INDEX_BLOCK)
            val second = elements(block, 0, min(block.size, 16)).firstOrNull()
            if (second != null && second.id == SEEK_HEAD) seekEntries(block, second).forEach { (id, at) -> index.putIfAbsent(id, at) }
        }
        // The chapter list is not at the front of this file; the index says where it is.
        if (list == null) index[CHAPTERS]?.let { where ->
            val block = kodi.fileBytes(path, segment.at + where, CHAPTER_BLOCK)
            val first = elements(block, 0, min(block.size, 16)).firstOrNull()
            if (first != null && first.id == CHAPTERS) list = chapterList(block, first.at, first.end(block))
        }
        // Marks less than a second apart are one mark (files often have two at the very start). A name on
        // the later one is kept: the chapter before it would be under a second long.
        val starts = ArrayList<Double>()
        val names = ArrayList<String?>()
        for ((s, n) in list.orEmpty().sortedBy { it.first }) {
            if (starts.isNotEmpty() && s - starts.last() < 1.0) {
                if (n != null) names[names.size - 1] = n
                continue
            }
            starts.add(s)
            names.add(n)
        }
        return Marks(starts, ticks * scale / 1e9, names)
    }

    /** The entries of an index (SeekHead): element id -> position from the start of the segment's content. */
    private fun seekEntries(data: ByteArray, seekHead: Element): List<Pair<Long, Long>> =
        elements(data, seekHead.at, seekHead.end(data)).filter { it.id == SEEK }.mapNotNull { seek ->
            var target = 0L
            var where = -1L
            for (x in elements(data, seek.at, seek.end(data))) when (x.id) {
                SEEK_ID -> target = uint(data, x.at, x.size.toInt())
                SEEK_POSITION -> where = uint(data, x.at, x.size.toInt())
            }
            if (where >= 0) target to where else null
        }.toList()

    /** Start time (in seconds) and name of each chapter in the file's first chapter list. */
    private fun chapterList(data: ByteArray, from: Int, to: Int): List<Pair<Double, String?>> {
        val edition = elements(data, from, to).firstOrNull { it.id == EDITION } ?: return emptyList()
        return elements(data, edition.at, edition.end(data)).filter { it.id == CHAPTER_ATOM }.mapNotNull { atom ->
            var start: Double? = null
            var name: String? = null
            for (x in elements(data, atom.at, atom.end(data))) when (x.id) {
                CHAPTER_START -> start = uint(data, x.at, x.size.toInt()) / 1e9
                CHAPTER_DISPLAY -> if (name == null) {
                    name = elements(data, x.at, x.end(data)).firstOrNull { it.id == CHAP_STRING }
                        ?.let { String(data, it.at, it.end(data) - it.at, Charsets.UTF_8).trim('\u0000', ' ') }
                        ?.ifEmpty { null }
                }
            }
            start?.let { it to name }
        }.toList()
    }

    /** The elements laid end to end in data[from, to). Stops quietly at anything cut off or malformed. */
    private fun elements(data: ByteArray, from: Int, to: Int): Sequence<Element> = sequence {
        var pos = from
        while (pos < to - 2) {
            val (id, afterId) = number(data, pos, keepMarker = true) ?: return@sequence
            val (size, at) = number(data, afterId, keepMarker = false) ?: return@sequence
            yield(Element(id, at, size))
            if (at + size >= to) return@sequence
            pos = (at + size).toInt()
        }
    }

    /** One of the format's variable-length numbers: the count of leading zero bits says how many bytes it takes. */
    private fun number(data: ByteArray, pos: Int, keepMarker: Boolean): Pair<Long, Int>? {
        if (pos >= data.size) return null
        val first = data[pos].toInt() and 0xFF
        var bytes = 1
        var mask = 0x80
        while (bytes <= 8 && first and mask == 0) { bytes++; mask = mask shr 1 }
        if (bytes > 8 || pos + bytes > data.size) return null
        var value = (if (keepMarker) first else first and (mask - 1)).toLong()
        for (i in 1 until bytes) value = (value shl 8) or (data[pos + i].toLong() and 0xFF)
        return value to pos + bytes
    }

    private fun uint(data: ByteArray, at: Int, size: Int): Long {
        var value = 0L
        for (i in at until min(at + min(size, 8), data.size)) value = (value shl 8) or (data[i].toLong() and 0xFF)
        return value
    }

    private fun float(data: ByteArray, at: Int, size: Int): Double = when (size) {
        4 -> java.lang.Float.intBitsToFloat(uint(data, at, 4).toInt()).toDouble()
        8 -> java.lang.Double.longBitsToDouble(uint(data, at, 8))
        else -> 0.0
    }
}

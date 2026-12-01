
























package io.github.sudocsmith.couchlight

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The two colours picked from a piece of artwork. Null means "use the accent / default". */
class Tones(val vibrant: Color?, val muted: Color?)

/**
 * Every image the launcher shows goes through here: memory cache, then disk cache, then `make`.
 * Images are stored already resized (and, for backgrounds, already blurred), so drawing the
 * home screen never decodes anything large and never blurs in real time.
 */
object Images {
    private lateinit var dir: File
    private val memory = LruCache<String, ImageBitmap>(160)
    private val tones = ConcurrentHashMap<String, Tones>()

    /** Screen pixels per dp, so artwork can be stored at exactly the size it is drawn. */
    var density = 2f
        private set

    fun init(ctx: Context) {
        density = ctx.resources.displayMetrics.density
        if (::dir.isInitialized) return
        dir = File(ctx.cacheDir, "images").apply { mkdirs() }
        runCatching {
            val json = JSONObject(tonesFile().readText())
            json.keys().forEach { k ->
                val pair = json.getJSONArray(k)
                tones[k] = Tones(
                    pair.optInt(0).takeIf { it != 0 }?.let { Color(it) },
                    pair.optInt(1).takeIf { it != 0 }?.let { Color(it) },
                )
            }
        }
    }

    // Bump CACHE_VERSION when the way images are generated changes, to discard old files.
    private const val CACHE_VERSION = 5
    private fun file(key: String) = File(dir, "$CACHE_VERSION-" + key.hashCode().toUInt().toString(16))
    private fun tonesFile() = File(dir, "tones.json")

    fun inMemory(key: String): ImageBitmap? = memory.get(key)
    fun tones(key: String): Tones? = tones[key]

    /**
     * @param tonesKey when given, the image's vibrant and muted colours are picked and remembered under it.
     * @param make produces the image when it isn't cached (may download); null = unavailable.
     */
    suspend fun get(key: String, tonesKey: String? = null, make: suspend () -> Bitmap?): ImageBitmap? {
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val file = file(key)
                val bitmap = (if (file.exists()) BitmapFactory.decodeFile(file.path) else null)
                    ?: make()?.also { made ->
                        val format = if (made.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                        file.outputStream().use { made.compress(format, 96, it) }
                    }
                    ?: return@runCatching null
                if (tonesKey != null && !tones.containsKey(tonesKey)) pickTones(tonesKey, bitmap)
                bitmap.asImageBitmap().also { memory.put(key, it) }
            }.getOrNull()
        }
    }

    fun forget(key: String, tonesKey: String? = null) {
        memory.remove(key)
        file(key).delete()
        tonesKey?.let { tones.remove(it) }
    }

    /** Drops the remembered colours for one item, so they are picked again from its next image. */
    fun forgetTones(key: String) { tones.remove(key) }

    private fun pickTones(key: String, bitmap: Bitmap) {
        val p = Palette.from(bitmap).generate()
        val vibrant = p.vibrantSwatch ?: p.lightVibrantSwatch ?: p.darkVibrantSwatch ?: p.dominantSwatch
        val muted = p.darkMutedSwatch ?: p.mutedSwatch ?: p.darkVibrantSwatch ?: p.dominantSwatch
        tones[key] = Tones(vibrant?.let { glowColor(it.rgb) }, muted?.let { washColor(it.rgb) })
        val json = JSONObject()
        tones.forEach { (k, t) ->
            json.put(k, org.json.JSONArray(listOf(t.vibrant?.toArgb() ?: 0, t.muted?.toArgb() ?: 0)))
        }
        runCatching { tonesFile().writeText(json.toString()) }
    }

    // --- Bitmap helpers ----------------------------------------------------------

    /** Decodes image bytes at roughly `width` pixels wide, without loading the full-size image. */
    fun decode(bytes: ByteArray, width: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = (bounds.outWidth / width).coerceAtLeast(1) }
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return if (full.width <= width) full
        else Bitmap.createScaledBitmap(full, width, (full.height.toLong() * width / full.width).toInt().coerceAtLeast(1), true)
    }

    /** Decodes image bytes and crops them to exactly w x h, keeping as much detail as the size allows. */
    fun decodeCover(bytes: ByteArray, w: Int, h: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val scale = maxOf(w.toFloat() / bounds.outWidth, h.toFloat() / bounds.outHeight)
        // Decode at no less than twice the needed size, then let cover() do the careful shrinking.
        val opts = BitmapFactory.Options().apply { inSampleSize = (0.5f / scale).toInt().coerceAtLeast(1) }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let { cover(it, w, h) }
    }

    /** Crops to the given size (scaling as needed). verticalBias 0 keeps the top, 0.5 the middle. */
    fun cover(source: Bitmap, w: Int, h: Int, verticalBias: Float = 0.5f): Bitmap {
        // Halve in steps first: one big shrink skips pixels and leaves jagged edges.
        var src = source
        while (src.width >= w * 2 && src.height >= h * 2 && src.width > 3 && src.height > 3) {
            src = Bitmap.createScaledBitmap(src, src.width / 2, src.height / 2, true)
        }
        val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
        val sw = (src.width * scale).toInt().coerceAtLeast(w)
        val sh = (src.height * scale).toInt().coerceAtLeast(h)
        val scaled = Bitmap.createScaledBitmap(src, sw, sh, true)
        return Bitmap.createBitmap(scaled, (sw - w) / 2, ((sh - h) * verticalBias).toInt(), w, h)
    }

    /** Three box-blur passes (close to a Gaussian). Meant for small bitmaps (~320 px wide). */
    fun blur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        var a = IntArray(w * h)
        var b = IntArray(w * h)
        src.getPixels(a, 0, w, 0, 0, w, h)
        repeat(3) {
            boxPass(a, b, w, h, radius, horizontal = true)
            boxPass(b, a, w, h, radius, horizontal = false)
        }
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
    }



    /**
     * Dark-mode version of an app banner, so all tiles share one background shade. A light
     * banner has its lightness flipped first (black text becomes white, a red logo stays red);
     * then the banner's flat background colour is swapped for the launcher's card colour.
     */
    fun darkened(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        fun luma(p: Int) = ((p shr 16 and 0xFF) * 54 + (p shr 8 and 0xFF) * 183 + (p and 0xFF) * 19) shr 8

        // 1. Light banner: flip lightness (keeps hue), so white becomes black and black text white.
        if (px.sumOf { luma(it).toLong() } / px.size >= 150) {
            for (i in px.indices) {
                val p = px[i]
                val r = p shr 16 and 0xFF
                val g = p shr 8 and 0xFF
                val b = p and 0xFF
                val shift = 255 - maxOf(r, g, b) - minOf(r, g, b)
                px[i] = (p and (0xFF shl 24)) or (r + shift shl 16) or (g + shift shl 8) or (b + shift)
            }
        }

        // 2. Replace the banner's own background colour with the launcher's card colour, so every
        //    tile has the same shade. Only done when the four corners agree on what that colour is.
        fun distance(a: Int, b: Int) = maxOf(
            kotlin.math.abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)),
            kotlin.math.abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)),
            kotlin.math.abs((a and 0xFF) - (b and 0xFF)),
        )
        val inset = 6
        val corners = listOf(
            px[inset * w + inset], px[inset * w + w - 1 - inset],
            px[(h - 1 - inset) * w + inset], px[(h - 1 - inset) * w + w - 1 - inset],
        )
        val bg = corners[0]
        if (corners.all { distance(it, bg) < 40 }) {
            for (i in px.indices) {
                val p = px[i]
                // 0 = this pixel is background, 256 = it is clearly part of the logo
                val keep = ((minOf(distance(p, bg), corners.minOf { distance(p, it) }) - 12) * 256 / 56).coerceIn(0, 256)
                fun mix(c: Int, base: Int) = (base * (256 - keep) + c * keep) shr 8
                px[i] = (p and (0xFF shl 24)) or
                    (mix(p shr 16 and 0xFF, 0x15) shl 16) or (mix(p shr 8 and 0xFF, 0x1A) shl 8) or mix(p and 0xFF, 0x24)
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
    /**
     * Scales a (blurred) background down so its brightest area is no brighter than `cap` (0..255).
     * Dark images are left alone. This is what keeps text readable over bright artwork.
     */
    fun capBrightness(src: Bitmap, cap: Int): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        fun luma(p: Int) = ((p shr 16 and 0xFF) * 54 + (p shr 8 and 0xFF) * 183 + (p and 0xFF) * 19) shr 8
        val brightest = px.maxOf { luma(it) }
        if (brightest <= cap) return src
        for (i in px.indices) {
            val p = px[i]
            px[i] = (0xFF shl 24) or
                ((p shr 16 and 0xFF) * cap / brightest shl 16) or
                ((p shr 8 and 0xFF) * cap / brightest shl 8) or
                ((p and 0xFF) * cap / brightest)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
    }

    private fun boxPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val length = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val step = if (horizontal) 1 else w
        val window = 2 * r + 1
        for (line in 0 until lines) {
            val start = if (horizontal) line * w else line
            var red = 0; var green = 0; var blue = 0
            for (i in -r..r) {
                val p = src[start + i.coerceIn(0, length - 1) * step]
                red += p shr 16 and 0xFF; green += p shr 8 and 0xFF; blue += p and 0xFF
            }
            for (i in 0 until length) {
                dst[start + i * step] =
                    (0xFF shl 24) or (red / window shl 16) or (green / window shl 8) or (blue / window)
                val leaving = src[start + (i - r).coerceIn(0, length - 1) * step]
                val entering = src[start + (i + r + 1).coerceIn(0, length - 1) * step]
                red += (entering shr 16 and 0xFF) - (leaving shr 16 and 0xFF)
                green += (entering shr 8 and 0xFF) - (leaving shr 8 and 0xFF)
                blue += (entering and 0xFF) - (leaving and 0xFF)
            }
        }
    }
}

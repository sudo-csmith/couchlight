package io.github.sudocsmith.couchlight

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.ExifInterface
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import java.io.File
import kotlin.random.Random

/**
 * The photo tile: one picture from a folder on the Shield, a different one each time the
 * launcher starts (so after every boot). Pressing OK on the tile opens it full screen, where
 * left / right step through the other pictures.
 *
 * Put .jpg / .png / .webp / .heic files in:
 *   /sdcard/Android/data/io.github.sudocsmith.couchlight/files/photos
 * The tile only appears when that folder has pictures in it.
 */
object Photos {
    /** Chosen once per launcher start; decides which picture comes first. */
    val startIndex = Random.nextInt(0, 1_000_000)

    private val types = setOf("jpg", "jpeg", "png", "webp", "heic", "heif")   // heic = iPhone photos

    fun list(ctx: Context): List<File> {
        val dir = File(ctx.getExternalFilesDir(null), "photos").apply { mkdirs() }
        return dir.listFiles { f -> f.isFile && f.extension.lowercase() in types }?.sortedBy { it.name } ?: emptyList()
    }

    fun tonesKey(file: File) = "photo:${file.name}"

    /** The picture cropped to the tile shape, turned upright, cached like all other images. */
    suspend fun load(file: File, w: Int, h: Int): ImageBitmap? =
        Images.get("photo4:${file.name}:${file.lastModified()}:${w}x$h", tonesKey(file)) {
            val bitmap = Images.decode(file.readBytes(), maxOf(w, h) * 2) ?: return@get null
            Images.cover(upright(bitmap, file), w, h, verticalBias = 0.3f)   // favour the upper part
        }


    /** The whole picture, upright and uncropped, for the full-screen view. Not cached (it is big). */
    suspend fun full(file: File): ImageBitmap? = withContext(Dispatchers.IO) {
        runCatching { Images.decode(file.readBytes(), 1600)?.let { upright(it, file).asImageBitmap() } }.getOrNull()
    }

    /** Phone cameras store "which way is up" separately; apply it so photos aren't sideways. */
    private fun upright(bitmap: Bitmap, file: File): Bitmap {
        val degrees = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    }
}

/** Same size and focus treatment as the show tiles next to it. */
@Composable
fun PhotoTile(file: File, width: Dp, height: Dp, onFocus: () -> Unit, onClick: () -> Unit) {

    val wide = width > height
    val image by produceState<ImageBitmap?>(null, file, wide) {
        value = if (wide) Photos.load(file, 640, 360) else Photos.load(file, 320, 480)
    }
    HeroTile(width, height, Images.tones(Photos.tonesKey(file))?.vibrant, onClick, onFocus = onFocus) {
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High) }
    }
}

/**
 * Full-screen view of one picture. Left / right step through the folder, OK or Back closes.
 * `onStep` is told which way the viewer moved so the tile on the home screen follows along.
 */
@Composable
fun PhotoViewer(file: File, onStep: (Int) -> Unit, onClose: () -> Unit) {
    val image by produceState<ImageBitmap?>(null, file) { value = Photos.full(file) }
    val focus = remember { FocusRequester() }
    var pressed by remember { mutableStateOf(false) }      // ignore the key-up left over from opening
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Base)
                .focusRequester(focus)
                .onKeyEvent { event ->
                    val e = event.nativeKeyEvent
                    val down = e.action == KeyEvent.ACTION_DOWN
                    when (e.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (down) onStep(-1)
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) onStep(1)
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                            if (down && e.repeatCount == 0) pressed = true else if (!down && pressed) onClose()
                        else -> return@onKeyEvent false
                    }
                    true
                }
                .focusable(),
        ) {
            image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.High) }
        }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }
}

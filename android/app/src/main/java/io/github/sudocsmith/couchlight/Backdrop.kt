package io.github.sudocsmith.couchlight

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * What fills the screen behind everything.
 * With an image: that (pre-blurred) artwork, washed with `wash` and darkened.
 * Without: large soft colour blobs in shades of `wash`, drifting slowly.
 */
data class Scene(val image: ImageBitmap? = null, val wash: Color = DefaultWash)

/**
 * A colour theme for the background. `first`, `second` and `third` are the three drifting
 * colour blobs; `top` / `bottom` tint blurred artwork; `glow` is the soft band of light.
 */
class Look(
    val name: String,
    val top: Color, val bottom: Color,
    val first: Color, val second: Color, val third: Color,
    val glow: Color,
)

val Looks = listOf(
    // The default: bright blue and teal, softly blurred.
    Look("Ocean", Color(0xFF0A2350), Color(0xFF0B3D52), Color(0xFF12408C), Color(0xFF127A9C), Color(0xFF2A2F9A), Color(0xFF6FD6FF)),
    // Very dark navy with a faint steel-blue light.
    Look("Midnight", Color(0xFF050A18), Color(0xFF0A1428), Color(0xFF0D1C42), Color(0xFF0F1830), Color(0xFF14234A), Color(0xFF4C6FA8)),
    Look("Ember", Color(0xFF4A0F1C), Color(0xFF55163F), Color(0xFFB0182A), Color(0xFFD9701C), Color(0xFF8A1E78), Color(0xFFFFA24A)),
    Look("Violet", Color(0xFF28104F), Color(0xFF45145A), Color(0xFF5B2BC4), Color(0xFFB0288A), Color(0xFF2A3CB0), Color(0xFFFF8ADB)),
    Look("Aurora", Color(0xFF0A3A30), Color(0xFF0D3550), Color(0xFF0F8A62), Color(0xFF1466A8), Color(0xFF5A2A9A), Color(0xFF7CFFCB)),
    Look("Sunset", Color(0xFF50240C), Color(0xFF4E1038), Color(0xFFC8561A), Color(0xFFB81E4A), Color(0xFFD9A01C), Color(0xFFFFD36A)),
)

/** Which look "changes every start" lands on; picked once each time the launcher starts. */
val lookForThisStart = kotlin.random.Random.nextInt(Looks.size)

/**
 * @param look the colour theme, or null to take colours from the focused artwork instead.
 */
@Composable
fun Backdrop(scene: Scene, dim: Float, look: Look?) {
    val reduce = LocalReduceMotion.current
    // The colour blobs are fixed in place: the background never moves on its own.
    val drift: State<Float> = remember { mutableFloatStateOf(0.15f) }

    Crossfade(scene, Modifier.fillMaxSize(), tween(if (reduce) 150 else 400), label = "backdrop") { s ->
        Box(Modifier.fillMaxSize().background(Base)) {
            if (look != null) {
                // Themed: the colour blobs are always there; focused artwork is blended softly on top.
                Blobs(listOf(look.first, look.second, look.third), drift)
                if (s.image != null) {
                    Image(s.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.30f)
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(listOf(look.top.copy(alpha = 0.30f), look.bottom.copy(alpha = 0.30f)))
                        )
                    )
                }
                Box(Modifier.fillMaxSize().background(Base.copy(alpha = dim * 0.45f)))
                Light(look.glow)
            } else if (s.image != null) {
                Image(s.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(s.wash.copy(alpha = 0.30f), s.wash.copy(alpha = 0.55f)))
                    )
                )
                Box(Modifier.fillMaxSize().background(Base.copy(alpha = dim)))
            } else {
                Blobs(listOf(s.wash, s.wash.shiftHue(38f), s.wash.shiftHue(-32f)), drift)
            }
        }
    }
}

/** A faint band of light low on the screen and darker corners. */
@Composable
private fun Light(glow: Color) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0.30f to Color.Transparent, 0.66f to glow.copy(alpha = 0.10f), 0.92f to Color.Transparent)
        )
    )
    Box(
        Modifier.fillMaxSize().background(
            Brush.radialGradient(0.55f to Color.Transparent, 1f to Base.copy(alpha = 0.55f), radius = 2200f)
        )
    )
}

@Composable
private fun Blobs(colors: List<Color>, drift: State<Float>) {
    Canvas(Modifier.fillMaxSize()) {
        val t = drift.value * 2f * PI.toFloat()
        // Each blob: home position (fraction of the screen), drift phase, radius (fraction of width).
        blob(colors[0], 0.22f, 0.30f, t, 0.50f)
        blob(colors[1], 0.80f, 0.22f, t + 2.1f, 0.42f)
        blob(colors[2], 0.58f, 0.88f, t + 4.2f, 0.52f)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.blob(
    color: Color, x: Float, y: Float, phase: Float, radius: Float,
) {
    val center = Offset(
        size.width * (x + 0.07f * cos(phase)),
        size.height * (y + 0.09f * sin(phase)),
    )
    val r = size.width * radius
    drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.85f), Color.Transparent), center, r), r, center)
}


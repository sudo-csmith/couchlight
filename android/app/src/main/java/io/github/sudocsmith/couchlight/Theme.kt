package io.github.sudocsmith.couchlight

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils

// --- Palette: no pure white, no pure black ------------------------------------

val Base = Color(0xFF0A0D14)
val CardBase = Color(0xFF151A24)
val TextPrimary = Color(0xFFF2F5FA)
val TextSecondary = Color(0xFFA8B3C7)
val Mint = Color(0xFF5CE1C6)
val DefaultWash = Color(0xFF2A2F7A)         // deep blue-violet for the idle background

val GlassFill = Color.White.copy(alpha = 0.10f)
val GlassFocus = Color.White.copy(alpha = 0.16f)
private val GlassEdge = Color.White.copy(alpha = 0.14f)
private val GlassHighlight = Color.White.copy(alpha = 0.25f)

val CardShape = RoundedCornerShape(20.dp)        // glass panels
val TileRadius = 8.dp                               // show and app tiles: rectangles, lightly rounded
val TileShape = RoundedCornerShape(TileRadius)
val SheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
val RowShape = RoundedCornerShape(14.dp)
val PillShape = RoundedCornerShape(50)

/** Frosted panel: translucent fill, hairline border, brighter top edge. */
fun Modifier.glass(shape: Shape = CardShape) = clip(shape)
    .background(GlassFill)
    .border(1.dp, Brush.verticalGradient(0f to GlassHighlight, 0.12f to GlassEdge, 1f to GlassEdge), shape)

// --- Accent (user-selectable in settings) ---------------------------------------

class Accent(val name: String, val start: Color, val end: Color) {
    val brush get() = Brush.horizontalGradient(listOf(start, end))
}

val Accents = listOf(
    Accent("Blue violet", Color(0xFF6C8CFF), Color(0xFF9B6CFF)),
    Accent("Mint", Color(0xFF5CE1C6), Color(0xFF4FA8FF)),
    Accent("Rose", Color(0xFFFF7AA8), Color(0xFFB06CFF)),
    Accent("Amber", Color(0xFFFFB65C), Color(0xFFFF7A6C)),
)

val LocalAccent = compositionLocalOf { Accents[0] }
val LocalReduceMotion = compositionLocalOf { false }

/** Selection style: true = thin white outline only, false = glow and border in the artwork's colour. */
val LocalMinimalFocus = compositionLocalOf { true }

/** Optional override: when set, every focused tile glows in this one colour instead of its artwork's. Not used at the moment. */
val LocalFocusColor = compositionLocalOf<Color?> { null }

// --- Type: Manrope (SIL Open Font License), one variable font file ------------------

@OptIn(ExperimentalTextApi::class)
private fun manrope(weight: Int) =
    Font(R.font.manrope, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val Manrope = FontFamily(manrope(200), manrope(400), manrope(500), manrope(600), manrope(700))

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 16,
    color: Color = TextPrimary,
    weight: Int = 400,
    maxLines: Int = 1,
    center: Boolean = false,
) = BasicText(
    text, modifier,
    style = TextStyle(
        color = color, fontSize = size.sp, fontFamily = Manrope, fontWeight = FontWeight(weight),
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
    ),
    maxLines = maxLines, overflow = TextOverflow.Ellipsis,
)

// --- Per-artwork colours ------------------------------------------------------------

/** Makes a picked colour usable as a glow: saturated enough and bright enough. Null if it is grey. */
fun glowColor(argb: Int): Color? {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(argb, hsl)
    if (hsl[1] < 0.12f) return null
    hsl[1] = hsl[1].coerceAtLeast(0.55f)
    hsl[2] = hsl[2].coerceIn(0.55f, 0.70f)
    return Color(ColorUtils.HSLToColor(hsl))
}

/** Makes a picked colour usable as a dark background tint. */
fun washColor(argb: Int): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(argb, hsl)
    hsl[1] = hsl[1].coerceIn(0.25f, 0.65f)
    hsl[2] = hsl[2].coerceIn(0.20f, 0.32f)
    return Color(ColorUtils.HSLToColor(hsl))
}

/** Same colour with its hue rotated, for the secondary background blobs. */
fun Color.shiftHue(degrees: Float): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    hsl[0] = (hsl[0] + degrees + 360f) % 360f
    return Color(ColorUtils.HSLToColor(hsl))
}

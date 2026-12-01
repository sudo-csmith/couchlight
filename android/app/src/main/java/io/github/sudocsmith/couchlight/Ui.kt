package io.github.sudocsmith.couchlight

import android.app.AlertDialog
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.text.InputType
import android.text.format.DateFormat
import android.view.KeyEvent
import android.widget.EditText
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import java.util.Date

/**
 * Remote-control click handling: OK = click, hold OK (or press Menu) = long click.
 * Only reacts to a press that started on this element, so the key-up that follows a
 * long-press does not "click" whatever a newly opened sheet focused.
 */
fun Modifier.dpadClickable(onClick: () -> Unit, onLongClick: (() -> Unit)? = null) = composed {
    var pressed by remember { mutableStateOf(false) }
    var longFired by remember { mutableStateOf(false) }
    onKeyEvent { event ->
        val e = event.nativeKeyEvent
        when (e.keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                if (onLongClick == null) return@onKeyEvent false
                if (e.action == KeyEvent.ACTION_UP) onLongClick()
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                if (e.action == KeyEvent.ACTION_DOWN) {
                    if (e.repeatCount == 0) {
                        pressed = true
                        longFired = false
                    } else if (pressed && !longFired && onLongClick != null) {
                        // Any auto-repeat means the key is being held (first repeat comes after ~0.5 s).
                        longFired = true
                        onLongClick()
                    }
                } else if (e.action == KeyEvent.ACTION_UP) {
                    if (pressed && !longFired) onClick()
                    pressed = false
                }
                true
            }
            else -> false
        }
    }
}

/** 0 → 1 as an element gains focus. Springy, or a short fade when "Reduce motion" is on. */
@Composable
fun focusAmount(focused: Boolean): Float {
    val reduce = LocalReduceMotion.current
    val f by animateFloatAsState(
        if (focused) 1f else 0f,
        if (reduce) tween(80) else spring(dampingRatio = 0.62f, stiffness = 380f),
        label = "focus",
    )
    return f
}

/**
 * The one focus treatment used by every tile (shows and apps):
 * focused = scale 1.08, a soft glow in ONE colour (30 % opacity) and a solid 2 dp border
 * in that same colour.
 * Unfocused = flat, no border, artwork at 85 % brightness.
 *
 * @param glow the tile's own colour; null falls back to the accent colour.
 * @param caption drawn under the tile and not scaled with it.
 */
@Composable
fun HeroTile(
    width: Dp,
    height: Dp,
    glow: Color?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocus: () -> Unit = {},
    radius: Dp = TileRadius,          // corner rounding; the Continue watching row uses a larger one
    ambient: Float = 0f,              // 0..1: how much of the glow stays on while NOT focused
    outer: Modifier = Modifier,       // for the tile as a whole, picture and caption (a row's own item animation)
    caption: (@Composable (focus: Float) -> Unit)? = null,
    content: @Composable BoxScope.(focus: Float) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val raw = focusAmount(focused)
    val f = raw.coerceIn(0f, 1f)               // the spring overshoots; alphas must not
    val color = LocalFocusColor.current ?: glow ?: LocalAccent.current.start
    val minimal = LocalMinimalFocus.current
    val glowPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val shape = RoundedCornerShape(radius)

    Column(outer.width(width).zIndex(if (focused) 1f else 0f)) {
        Box(
            Modifier
                .size(width, height)
                .graphicsLayer {
                    val grow = if (minimal) 0.05f else 0.08f
                    scaleX = 1f + grow * raw; scaleY = 1f + grow * raw
                }
                .drawBehind {
                    val r = radius.toPx()
                    // Glow. In the minimal style, focusing a tile adds no glow of its own.
                    val glowAmount = if (minimal) ambient else maxOf(f, ambient)
                    if (glowAmount >= 0.02f) {
                        glowPaint.color = color.copy(alpha = 0.30f * glowAmount).toArgb()
                        glowPaint.maskFilter = BlurMaskFilter(30.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                        val dy = 8.dp.toPx()
                        drawIntoCanvas { it.nativeCanvas.drawRoundRect(0f, dy, size.width, size.height + dy, r, r, glowPaint) }
                    }
                    // Selected tile. Minimal style: a hairline white edge with a soft white halo around it.
                    // Glow style: a 2 dp edge in the artwork's colour. Both sit outside the artwork.
                    if (f >= 0.02f) {
                        if (minimal) {
                            val spread = 3.dp.toPx()
                            glowPaint.color = TextPrimary.copy(alpha = 0.38f * f).toArgb()
                            glowPaint.maskFilter = BlurMaskFilter(11.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                            drawIntoCanvas {
                                it.nativeCanvas.drawRoundRect(
                                    -spread, -spread, size.width + spread, size.height + spread, r + spread, r + spread, glowPaint,
                                )
                            }
                        }
                        val w = (if (minimal) 1.dp else 2.dp).toPx()
                        drawRoundRect(
                            if (minimal) TextPrimary.copy(alpha = 0.95f * f) else color.copy(alpha = f),
                            Offset(-w / 2, -w / 2), Size(size.width + w, size.height + w),
                            CornerRadius(r + w / 2), style = Stroke(w),
                        )
                    }
                }
                .then(modifier)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
                .dpadClickable(onClick, onLongClick)
                .focusable(),
        ) {
            Box(
                Modifier.fillMaxSize().clip(shape).background(CardBase)
            ) {
                content(f)
                Box(Modifier.fillMaxSize().background(Base.copy(alpha = 0.15f * (1f - f))))
            }
        }
        caption?.invoke(f)
    }
}

/** Small translucent label, e.g. "Resume" or an app's name. */
@Composable
fun Pill(text: String, modifier: Modifier = Modifier, color: Color = TextPrimary) {
    Box(modifier.clip(PillShape).background(Base.copy(alpha = 0.62f)).padding(horizontal = 9.dp, vertical = 3.dp)) {
        Txt(text, size = 11, weight = 600, color = color)
    }
}

@Composable
fun ProgressBar(progress: Float, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.height(3.dp).clip(PillShape).background(TextPrimary.copy(alpha = 0.22f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(color))
    }
}

@Composable
fun Divider() = Box(
    Modifier.padding(horizontal = 48.dp).fillMaxWidth().height(1.dp).background(TextPrimary.copy(alpha = 0.08f))
)

/** A focusable row in a sheet or settings list. Focus = glass highlight + accent bar on the left. */
@Composable
fun GlassRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    content: @Composable RowScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = focusAmount(focused).coerceIn(0f, 1f)
    val accent = LocalAccent.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(GlassFocus.copy(alpha = 0.16f * f))
            .drawBehind {
                if (f > 0.02f) drawRect(accent.brush, alpha = f, size = size.copy(width = 3.dp.toPx()))
            }
            .onFocusChanged { focused = it.isFocused }
            .dpadClickable(onClick, onLongClick)
            .focusable()
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content(focused) }
}

/** GlassRow with a title and an optional value/detail on the right. */
@Composable
fun TextRow(label: String, modifier: Modifier = Modifier, value: String = "", onClick: () -> Unit) {
    GlassRow(onClick, modifier) {
        Txt(label, Modifier.weight(1f), size = 18)
        if (value.isNotEmpty()) Txt(value, size = 15, color = TextSecondary)
    }
}

/** Pill-shaped button: season selector or sheet action. `active` fills it with the accent. */
@Composable
fun Chip(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    small: Boolean = false,       // compact size for the top bar
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = focusAmount(focused)
    val accent = LocalAccent.current
    Box(
        modifier
            .graphicsLayer { scaleX = 1f + 0.06f * f; scaleY = 1f + 0.06f * f }
            .clip(PillShape)
            // The selected chip is a deeper shade of the accent, so light text reads clearly on it.
            .then(
                if (active) Modifier.background(
                    Brush.horizontalGradient(listOf(lerp(accent.start, Base, 0.38f), lerp(accent.end, Base, 0.38f)))
                ) else Modifier.background(GlassFill)
            )
            .border(1.5.dp, TextPrimary.copy(alpha = (0.9f * f).coerceIn(0f, 1f)), PillShape)
            .onFocusChanged { focused = it.isFocused }
            .dpadClickable(onClick)
            .focusable()
            .padding(horizontal = if (small) 11.dp else 16.dp, vertical = if (small) 5.dp else 7.dp),
    ) { Txt(text, size = if (small) 13 else 15, weight = if (active) 700 else 500, color = TextPrimary) }
}

/**
 * Glass bottom sheet over a dimmed, blurred snapshot of the screen behind it.
 * Runs in its own window, so focus stays inside it and Back closes it.
 */
@Composable
fun GlassSheet(
    snapshot: ImageBitmap?,
    onClose: () -> Unit,
    bottomPadding: Dp = 27.dp,          // space under the content; lists that should run to the screen edge pass less
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        (LocalView.current.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
        val reduce = LocalReduceMotion.current
        val hidden = remember { Animatable(1f) }      // 1 = below the screen, 0 = in place
        LaunchedEffect(Unit) {
            hidden.animateTo(0f, if (reduce) tween(100) else spring(dampingRatio = 0.82f, stiffness = 320f))
        }
        Box(Modifier.fillMaxSize()) {
            snapshot?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            Box(Modifier.fillMaxSize().background(Base.copy(alpha = if (snapshot != null) 0.50f else 0.80f)))
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 48.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = hidden.value * 160.dp.toPx()
                        alpha = (1f - hidden.value).coerceIn(0f, 1f)
                    }
                    .glass(SheetShape)
                    .background(Base.copy(alpha = 0.45f))
                    .padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = bottomPadding),
                content = content,
            )
        }
    }
}

/** Text entry using the system dialog + on-screen keyboard, which behaves well with a remote. */
fun promptText(ctx: Context, title: String, current: String, password: Boolean = false, onDone: (String) -> Unit) {
    val input = EditText(ctx).apply {
        setText(current)
        setSingleLine()
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        setSelection(text.length)
    }
    AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title)
        .setView(input)
        .setPositiveButton("OK") { _, _ -> onDone(input.text.toString()) }
        .setNegativeButton("Cancel", null)
        .show()
}

/** Large, thin clock. */
@Composable
fun Clock(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000)   // wake exactly on the minute
            now = System.currentTimeMillis()
        }
    }
    Txt(DateFormat.getTimeFormat(ctx).format(Date(now)), modifier, size = 30, weight = 200)
}

/**
 * Small round button showing an app's own icon, for the top bar.
 * `dot` adds a status light in the corner (used for Kodi: green = reachable).
 */
@Composable
fun IconChip(pkg: String, dot: Color? = null, onClick: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    val icon by produceState<ImageBitmap?>(null, pkg) { value = packageIcon(ctx, pkg) }
    var focused by remember { mutableStateOf(false) }
    val f = focusAmount(focused)
    Box(
        Modifier
            .size(30.dp)
            .graphicsLayer { scaleX = 1f + 0.12f * f; scaleY = 1f + 0.12f * f }
            .onFocusChanged { focused = it.isFocused }
            .dpadClickable(onClick)
            .focusable(),
    ) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape).background(GlassFill)
                .border(1.5.dp, TextPrimary.copy(alpha = (0.9f * f).coerceIn(0f, 1f)), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (pkg == SETTINGS_PACKAGE) SettingsGlyph()
            else icon?.let { Image(it, null, Modifier.size(20.dp).clip(CircleShape), filterQuality = FilterQuality.High) }
        }
        if (dot != null) Box(
            Modifier.align(Alignment.BottomEnd).size(9.dp).clip(CircleShape).background(Base).padding(1.5.dp)
                .clip(CircleShape).background(dot)
        )
    }
}

/** Settings symbol drawn by the launcher: a solid one-colour gear with a round hole. */
@Composable
private fun SettingsGlyph() = Canvas(Modifier.size(17.dp)) {
    val outer = 7.6.dp.toPx()      // tip of the teeth
    val root = 5.7.dp.toPx()       // body of the gear
    val gear = Path().apply {
        fillType = PathFillType.EvenOdd
        fun point(radius: Float, angle: Double) =
            center + Offset((radius * kotlin.math.cos(angle)).toFloat(), (radius * kotlin.math.sin(angle)).toFloat())
        repeat(8) { i ->
            val a = i * Math.PI / 4
            // each tooth: wide at the body, narrower at the tip
            listOf(point(root, a - 0.30), point(outer, a - 0.16), point(outer, a + 0.16), point(root, a + 0.30))
                .forEachIndexed { n, p -> if (i == 0 && n == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
        }
        close()
        addOval(Rect(center, 2.5.dp.toPx()))      // the hole
    }
    val color = TextPrimary.copy(alpha = 0.92f)
    drawPath(gear, color)
    drawPath(gear, color, style = Stroke(0.9.dp.toPx(), join = StrokeJoin.Round))   // soften the corners
}

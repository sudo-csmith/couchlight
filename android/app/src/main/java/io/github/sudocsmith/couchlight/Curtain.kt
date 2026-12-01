package io.github.sudocsmith.couchlight

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager

/**
 * A plain black sheet drawn over everything for the moment it takes Kodi to get a video on
 * screen (or to hand back to the home screen), so none of Kodi's own screens are ever seen:
 * home screen, black, video.
 *
 * It also covers jumps inside a video with a short dip to black ([fadeDown], then [lift] once the
 * video plays again at its new place): Kodi's own skin cannot darken the picture on this Shield
 * (black drawn by the skin over a playing video is not seen), so the dip has to come from here.
 *
 * It takes no key presses, lifts by itself after a few seconds whatever happens, and needs the
 * "display over other apps" permission (adb: appops set io.github.sudocsmith.couchlight SYSTEM_ALERT_WINDOW allow).
 * Without the permission it simply doesn't appear.
 */
object Curtain {
    private const val MAX_MS = 12_000L
    private const val FADE_MS = 220L
    private const val PREPARED_MS = 3_000L      // a sheet put up ahead of a dip that does not come is taken away after this
    private const val FRESH_MS = 100L           // a sheet that has only just been put up takes this long to reach the screen

    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var prepared = false                // the sheet is up but still invisible, waiting for a dip
    private val giveUp: Runnable = Runnable { lift() }
    private val coverDone: Runnable = Runnable { liftNow() }
    private val unprepareNow: Runnable = Runnable { if (prepared) liftNow(0) }

    fun drop(ctx: Context) { main.post { dropNow(ctx) } }

    /**
     * Black for a moment while another app opens, then a fade into it. Hides the blank grey
     * placeholder screens Android shows before an app has drawn anything.
     */
    fun cover(ctx: Context, ms: Long) {
        main.post { dropNow(ctx); main.postDelayed(coverDone, ms) }
    }

    /**
     * Like [drop], but the picture fades to black over [fadeMs] instead of cutting to it. It stays
     * black until [lift], or [maxMs] at most. The fade is seen [fadeMs] plus about a fifth of a second
     * later (Kodi.SCREEN_LAG_MS), or a tenth more if the sheet was not [prepare]d.
     */
    fun fadeDown(ctx: Context, fadeMs: Long, maxMs: Long = MAX_MS) {
        main.post {
            settle()
            main.postDelayed(giveUp, maxMs)
            val fresh = view == null
            val sheet = attach(ctx, 0f) ?: return@post
            val go = Runnable { sheet.animate().cancel(); sheet.animate().alpha(1f).setStartDelay(0).setDuration(real(fadeMs)).withEndAction(null).start() }
            // A sheet just put up would otherwise reach the screen already half faded in.
            if (fresh) main.postDelayed(go, FRESH_MS) else go.run()
        }
    }

    /**
     * Puts the sheet up, still invisible, for as long as a [fadeDown] may be asked for in the next
     * [keepMs] (asked again to keep it up longer): a window takes a few frames to reach the screen,
     * which would make the fade late or cut it short. Taken away again if nothing comes of it.
     */
    fun prepare(ctx: Context, keepMs: Long = PREPARED_MS) {
        main.post {
            if (view != null && !prepared) return@post      // already covering the screen for something else
            if (view == null) { attach(ctx, 0f) ?: return@post; prepared = true }
            main.removeCallbacks(unprepareNow)
            main.postDelayed(unprepareNow, keepMs)
        }
    }

    /** Takes away a sheet put up by [prepare] for a fade that is not coming after all. */
    fun unprepare() { main.post { if (prepared) liftNow(0) } }

    fun lift(fadeMs: Long = FADE_MS) { main.post { liftNow(fadeMs) } }

    /**
     * [ms] the way the animation system counts it. The Shield runs animations at double speed (its
     * animator duration scale is 0.5), which would halve every fade here: 2 frames instead of 4.
     */
    private fun real(ms: Long): Long {
        val scale = android.animation.ValueAnimator.getDurationScale()
        return if (scale > 0f) (ms / scale).toLong() else ms
    }

    /** Forgets whatever the sheet was waiting to do next. */
    private fun settle() {
        main.removeCallbacks(giveUp)
        main.removeCallbacks(coverDone)
        main.removeCallbacks(unprepareNow)
        prepared = false
    }

    private fun dropNow(ctx: Context) {
        settle()
        main.postDelayed(giveUp, MAX_MS)
        val sheet = attach(ctx, 1f) ?: return
        sheet.animate().cancel()
        sheet.alpha = 1f
    }

    /** The sheet, put up at [alpha] if it is not up yet. Null without the permission. */
    private fun attach(ctx: Context, alpha: Float): View? {
        view?.let { return it }
        val app = ctx.applicationContext
        val sheet = View(app).apply { setBackgroundColor(Color.BLACK); this.alpha = alpha }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,       // so the sheet can fade in and out over the video
        )
        params.windowAnimations = 0
        if (runCatching { app.getSystemService(WindowManager::class.java).addView(sheet, params) }.isFailure) return null
        view = sheet
        return sheet
    }

    private fun liftNow(fadeMs: Long = FADE_MS) {
        settle()
        val sheet = view ?: return
        view = null
        sheet.animate().cancel()
        sheet.animate().alpha(0f).setStartDelay(0).setDuration(real(fadeMs)).withEndAction {
            runCatching { sheet.context.getSystemService(WindowManager::class.java).removeView(sheet) }
        }.start()
    }
}

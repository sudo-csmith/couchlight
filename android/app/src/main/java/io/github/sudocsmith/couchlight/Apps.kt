package io.github.sudocsmith.couchlight

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.util.DisplayMetrics
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class AppInfo(
    val pkg: String,
    val activity: String,
    val label: String,
    val tv: Boolean,          // has an Android TV (Leanback) launcher entry
    val hasBanner: Boolean,   // false = we show its icon on a blurred copy of itself
) {
    /** Cache key for the tile image; the dark-mode version is cached separately. */
    fun imageKey(dark: Boolean) = if (dark) "app:$pkg:dark2" else "app:$pkg"
}

const val KODI_PACKAGE = "org.xbmc.kodi"
const val PLAY_STORE_PACKAGE = "com.android.vending"
const val STORE_PACKAGE = "com.aurora.store"
const val SETTINGS_PACKAGE = "com.android.tv.settings"

/** These are icons in the top bar, so they are left out of the Apps row. */
val TOP_BAR_PACKAGES = setOf(SETTINGS_PACKAGE, STORE_PACKAGE, KODI_PACKAGE)

/** All launchable apps: TV apps, then phone-style apps that have no TV entry. */
fun loadApps(ctx: Context): List<AppInfo> {
    val pm = ctx.packageManager
    fun query(category: String, tv: Boolean) =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0).map {
            val a = it.activityInfo
            AppInfo(
                a.packageName, a.name, it.loadLabel(pm).toString(), tv,
                hasBanner = a.banner != 0 || a.applicationInfo.banner != 0,
            )
        }
    return (query(Intent.CATEGORY_LEANBACK_LAUNCHER, true) + query(Intent.CATEGORY_LAUNCHER, false))
        .filter { it.pkg != ctx.packageName && it.pkg !in TOP_BAR_PACKAGES }
        .distinctBy { it.pkg }
        .sortedBy { it.label.lowercase() }
        .also { saveAppCache(ctx, it) }
}

// The last app list, so the grid can draw before PackageManager has been queried.
private fun appCacheFile(ctx: Context) = File(ctx.filesDir, "apps.json")

private fun saveAppCache(ctx: Context, apps: List<AppInfo>) = runCatching {
    val arr = JSONArray()
    apps.forEach {
        arr.put(
            JSONObject().put("pkg", it.pkg).put("activity", it.activity).put("label", it.label)
                .put("tv", it.tv).put("banner", it.hasBanner)
        )
    }
    appCacheFile(ctx).writeText(arr.toString())
}

fun loadAppCache(ctx: Context): List<AppInfo> = runCatching {
    val arr = JSONArray(appCacheFile(ctx).readText())
    List(arr.length()) {
        val o = arr.getJSONObject(it)
        AppInfo(o.getString("pkg"), o.getString("activity"), o.getString("label"), o.getBoolean("tv"), o.getBoolean("banner"))
    }
}.getOrDefault(emptyList())

/** Emits the package name whenever an app is installed, removed or updated. */
fun packageChanges(ctx: Context): Flow<String> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { trySend(i.data?.schemeSpecificPart ?: "") }
    }
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_PACKAGE_ADDED)
        addAction(Intent.ACTION_PACKAGE_REMOVED)
        addAction(Intent.ACTION_PACKAGE_CHANGED)
        addDataScheme("package")
    }
    ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    awaitClose { ctx.unregisterReceiver(receiver) }
}

/**
 * The app's tile image, 640x360, cached on disk together with its colours.
 * A TV banner is used exactly as the app provides it, in the highest resolution the app
 * ships (many apps only include a 320x180 one). Apps without a banner get their icon
 * centred over a blurred, enlarged copy of the icon.
 */
suspend fun appImage(ctx: Context, app: AppInfo, dark: Boolean): ImageBitmap? = Images.get(app.imageKey(dark), app.imageKey(dark)) {
    val pm = ctx.packageManager
    val info = pm.getActivityInfo(ComponentName(app.pkg, app.activity), 0)
    val res = pm.getResourcesForApplication(info.applicationInfo)
    fun best(id: Int) = if (id == 0) null else runCatching {
        res.getDrawableForDensity(id, DisplayMetrics.DENSITY_XXXHIGH, null)
    }.getOrNull()

    val bannerId = if (info.banner != 0) info.banner else info.applicationInfo.banner
    (best(bannerId) ?: info.loadBanner(pm))?.toBitmap(640, 360)?.let { if (dark) Images.darkened(it) else it } ?: run {
        val icon = (best(info.iconResource) ?: info.loadIcon(pm)).toBitmap(384, 384)
        val out = Images.blur(Images.cover(icon, 320, 180), 30)
            .let { Bitmap.createScaledBitmap(it, 640, 360, true) }.copy(Bitmap.Config.ARGB_8888, true)
        Canvas(out).apply {
            drawARGB(90, 10, 13, 20)                                    // calm the blurred copy down
            drawBitmap(icon, null, Rect(320 - 88, 180 - 88, 320 + 88, 180 + 88), null)
        }
        out.apply { setHasAlpha(false) }
    }
}

// --- Starting things -------------------------------------------------------

private fun Context.start(intent: Intent) {
    runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

// Every app opened from the Apps row starts muted, so loud start-up jingles are never heard;
// sound comes back by itself after a few seconds. This covers apps installed later too.
// (Kodi playback started from the Continue watching / Library rows is not muted.)
private const val MUTE_ON_LAUNCH_MS = 8_000L
private const val APP_COVER_MS = 850L          // black while an app opens, before fading into it
private const val APP_START_DELAY_MS = 50L     // lets the black get on screen before the app starts

/** Bumped on every launch so an older "unmute" timer cannot cut a newer mute short. */
private var muteGeneration = 0

fun Context.launch(app: AppInfo) {
    val audio = getSystemService(AudioManager::class.java)
    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
    val mine = ++muteGeneration
    appScope.launch {
        delay(MUTE_ON_LAUNCH_MS)
        if (mine == muteGeneration) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
    }
    // Black first, then the app: without this the app's blank grey placeholder flashes up before
    // its real screen. The app is started a few frames later so the black is up before it.
    Curtain.cover(this, APP_COVER_MS)
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        start(
        Intent(Intent.ACTION_MAIN)
            .addCategory(if (app.tv) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
            .setClassName(app.pkg, app.activity)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        )
    }, APP_START_DELAY_MS)
}

/** Brings an installed app to the front by package name. Returns false if it isn't installed. */
fun Context.launchPackage(pkg: String): Boolean {
    val intent = packageManager.getLeanbackLaunchIntentForPackage(pkg)
        ?: packageManager.getLaunchIntentForPackage(pkg) ?: return false
    start(intent)
    return true
}

fun Context.isInstalled(pkg: String) =
    runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess

fun Context.openAndroidSettings() = start(Intent(AndroidSettings.ACTION_SETTINGS))

fun Context.openAppInfo(pkg: String) =
    start(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))

fun Context.uninstall(pkg: String) =
    start(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))

/** An app's ordinary (square) icon, cached like every other image. Used by the top-bar buttons. */
suspend fun packageIcon(ctx: Context, pkg: String): ImageBitmap? = Images.get("icon:$pkg") {
    ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96)
}

/** Brings the launcher itself back to the front (used when a video ends inside Kodi). */
fun Context.showLauncher() = start(Intent(this, MainActivity::class.java))

/** True while the home screen is the thing on screen (set by MainActivity). */
@Volatile var launcherInFront = false

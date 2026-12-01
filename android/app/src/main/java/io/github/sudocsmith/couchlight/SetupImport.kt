package io.github.sudocsmith.couchlight

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Settings handed over by Couchlight Setup, the Windows app that installs Couchlight. It switches on
 * Kodi's web server with a random password and pushes that login as `setup.json` into this app's own
 * folder on shared storage (Android/data/<this app>/files/), the one place adb can write and only
 * this app can read. The file is read when the home screen shows, applied, then deleted, so nobody
 * has to type the password on the TV.
 */
object SetupImport {
    private const val FILE = "setup.json"

    suspend fun run(ctx: Context) {
        val file = File(ctx.getExternalFilesDir(null) ?: return, FILE)
        if (!file.exists()) return
        try {
            val json = JSONObject(file.readText())
            ctx.updateSettings { s ->
                s.copy(
                    kodiPort = json.optInt("kodiPort", s.kodiPort),
                    kodiUser = json.optString("kodiUser", s.kodiUser),
                    kodiPass = json.optString("kodiPass", s.kodiPass),
                )
            }
            Log.i("Couchlight", "settings from Couchlight Setup applied")
        } catch (e: Exception) {
            Log.w("Couchlight", "$FILE could not be read: $e")
        } finally {
            if (!file.delete()) Log.w("Couchlight", "$FILE could not be deleted")
        }
    }
}

package app.linkora.data

import android.content.Context
import android.content.SharedPreferences
import app.linkora.theme.ThemeMode
import java.util.UUID

/** Lightweight settings store. SharedPreferences is enough and keeps the
 *  app small; tokens are stored here only as opaque strings from the server. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("linkora", Context.MODE_PRIVATE)

    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(sp.getString("theme", "DARK")!!) }
            .getOrDefault(ThemeMode.DARK)
        set(v) = sp.edit().putString("theme", v.name).apply()

    var clipboardDetect: Boolean
        get() = sp.getBoolean("clipboard", true)
        set(v) = sp.edit().putBoolean("clipboard", v).apply()

    var lastClipboardHash: Int
        get() = sp.getInt("clip_hash", 0)
        set(v) = sp.edit().putInt("clip_hash", v).apply()

    var defaultQuality: String
        get() = sp.getString("quality", "1080p MP4")!!
        set(v) = sp.edit().putString("quality", v).apply()

    var defaultAudio: String
        get() = sp.getString("audio", "MP3 320k")!!
        set(v) = sp.edit().putString("audio", v).apply()

    var notifyComplete: Boolean
        get() = sp.getBoolean("notify", true)
        set(v) = sp.edit().putBoolean("notify", v).apply()

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", false)
        set(v) = sp.edit().putBoolean("wifi_only", v).apply()

    /** Backend base URL. Set to the deployed server; empty = demo resolver. */
    var serverUrl: String
        get() = sp.getString("server", "")!!
        set(v) = sp.edit().putString("server", v.trim().trimEnd('/')).apply()

    val deviceId: String
        get() {
            var id = sp.getString("device_id", null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                sp.edit().putString("device_id", id).apply()
            }
            return id
        }

    var userEmail: String?
        get() = sp.getString("email", null)
        set(v) = sp.edit().putString("email", v).apply()

    var accessToken: String?
        get() = sp.getString("access", null)
        set(v) = sp.edit().putString("access", v).apply()

    var refreshToken: String?
        get() = sp.getString("refresh", null)
        set(v) = sp.edit().putString("refresh", v).apply()

    fun signOut() {
        sp.edit().remove("email").remove("access").remove("refresh").apply()
    }
}

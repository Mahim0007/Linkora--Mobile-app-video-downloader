package app.linkora.data

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.linkora.theme.ThemeMode
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Lightweight settings store. SharedPreferences is enough and keeps the
 *  app small; tokens are stored here only as opaque strings from the server. */
class Prefs(context: Context) {
    private val appContext: Context = context.applicationContext
    private val sp: SharedPreferences =
        context.getSharedPreferences("linkora", Context.MODE_PRIVATE)

    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(sp.getString("theme", "DARK")!!) }
            .getOrDefault(ThemeMode.DARK)
        set(v) = sp.edit().putString("theme", v.name).apply()

    /** Subtle flowing cinema wave background (pure Compose Canvas, 0 APK cost). */
    var ambientMotion: Boolean
        get() = sp.getBoolean("ambient_motion", true)
        set(v) = sp.edit().putBoolean("ambient_motion", v).apply()

    /** True once the first-launch onboarding has been finished or skipped. */
    var onboardingDone: Boolean
        get() = sp.getBoolean("onboarding_done", false)
        set(v) = sp.edit().putBoolean("onboarding_done", v).apply()

    /**
     * True once Download/Linkora has been scanned for downloads
     * left behind by a previous install. Prefs are wiped on
     * uninstall, so after a reinstall this is false again and the
     * scan re-imports the old downloads into the Library. It also
     * stops Clear history from being undone by the next launch:
     * files kept on the phone are not re-imported once this is set.
     */
    var restoreScanDone: Boolean
        get() = sp.getBoolean("restore_scan_done", false)
        set(v) = sp.edit().putBoolean("restore_scan_done", v).apply()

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

    companion object {
        /** Every default the user can pick in Settings. Video values
         *  are heights (quick save picks that height, or the closest
         *  available below it); audio values map to engine formatIds
         *  mp3-320/192/128/64 and m4a. */
        val VIDEO_QUALITY_OPTIONS = listOf(
            "2160p MP4", "1440p MP4", "1080p MP4", "720p MP4",
            "480p MP4", "360p MP4", "240p MP4", "144p MP4",
        )
        val AUDIO_FORMAT_OPTIONS = listOf(
            "MP3 320k", "MP3 192k", "MP3 128k", "MP3 64k", "M4A Original",
        )
    }

    var notifyComplete: Boolean
        get() = sp.getBoolean("notify", true)
        set(v) = sp.edit().putBoolean("notify", v).apply()

    var queueAlerts: Boolean
        get() = sp.getBoolean("queue_alerts", true)
        set(v) = sp.edit().putBoolean("queue_alerts", v).apply()

    /** Audio repeat mode: 0=off, 1=repeat all (queue), 2=repeat one.
     *  Persisted like every standard audio player. */
    var repeatMode: Int
        get() = sp.getInt("repeat_mode", 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt("repeat_mode", v.coerceIn(0, 2)).apply()

    /** Video loop mode: 0=off, 1=loop all (queue, wraps around),
     *  2=loop this video. Separate from the audio repeat mode so
     *  looping a video never changes the music player. */
    var videoRepeatMode: Int
        get() = sp.getInt("video_repeat_mode", 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt("video_repeat_mode", v.coerceIn(0, 2)).apply()

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", false)
        set(v) = sp.edit().putBoolean("wifi_only", v).apply()

    /** Backend base URL. Set to the deployed server; empty = demo resolver. */
    var serverUrl: String
        get() = sp.getString("server", "")!!
        set(v) = sp.edit().putString("server", v.trim().trimEnd('/')).apply()

    var deviceId: String
        get() {
            var id = sp.getString("device_id", null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                sp.edit().putString("device_id", id).apply()
            }
            return id
        }
        // Setter exists for the reinstall backup restore (Backup.kt):
        // the same phone keeps the same device id after reinstall.
        set(v) = sp.edit().putString("device_id", v).apply()

    /** Last signed-in email, remembered across reinstall for
     *  recognition/avatar only. This is NOT a session: no tokens are
     *  ever backed up, so the user still signs in again. Cleared on
     *  sign-out like everything account-related. */
    var lastEmail: String?
        get() = sp.getString("last_email", null)
        set(v) = sp.edit().putString("last_email", v).apply()

    var userEmail: String?
        get() = sp.getString("email", null)
        set(v) = sp.edit().putString("email", v).apply()

    /** Seed for the generated cartoon avatar (the account email,
     *  lowercased). Stored with the account so the avatar is stable;
     *  being derived from the email it matches on any device. */
    var avatarSeed: String?
        get() = sp.getString("avatar_seed", null)
        set(v) = sp.edit().putString("avatar_seed", v).apply()

    private var cachedGuestAvatarSeed: String? = null

    /**
     * Seed for the guest cartoon avatar, tied to this phone.
     *
     * Derived from Settings.Secure.ANDROID_ID, which Android scopes
     * to (device + user + app signing key): uninstalling and
     * reinstalling Linkora on the same phone (same release key)
     * yields the same ANDROID_ID, so the guest avatar is identical
     * after reinstall — the phone "recognises" itself. A factory
     * reset or a different phone gives a different avatar, as it
     * should. Only a SHA-256 hash of the id is used as the seed;
     * the raw ANDROID_ID is never stored or sent anywhere.
     *
     * Fallback (ANDROID_ID missing/blank, or the well-known broken
     * emulator value): the persisted random deviceId — stable while
     * installed, though it cannot survive an uninstall.
     */
    val guestAvatarSeed: String
        get() {
            cachedGuestAvatarSeed?.let { return it }
            val androidId = runCatching {
                Settings.Secure.getString(
                    appContext.contentResolver,
                    Settings.Secure.ANDROID_ID,
                )
            }.getOrNull()?.trim()?.lowercase()
            val identity = if (!androidId.isNullOrEmpty() &&
                androidId != "9774d56d682e549c"
            ) {
                "android-id:$androidId"
            } else {
                "device:${deviceId}"
            }
            val seed = MessageDigest.getInstance("SHA-256")
                .digest("linkora-guest:$identity".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            cachedGuestAvatarSeed = seed
            return seed
        }

    // Auth tokens are encrypted with an Android Keystore key (AES-256-GCM)
    // before touching SharedPreferences, so a copied prefs file (backup,
    // rooted device, debug bridge) does not hand over a usable session.
    var accessToken: String?
        get() = TokenCrypto.decrypt(sp.getString("access", null))
        set(v) = sp.edit().putString("access", TokenCrypto.encrypt(v)).apply()

    var refreshToken: String?
        get() = TokenCrypto.decrypt(sp.getString("refresh", null))
        set(v) = sp.edit().putString("refresh", TokenCrypto.encrypt(v)).apply()

    /** Server session (device) id for this phone; not a secret. Lets the
     *  profile mark "this device" in the signed-in devices list. */
    var sessionId: String?
        get() = sp.getString("session_id", null)
        set(v) = sp.edit().putString("session_id", v).apply()

    /** True when a saved login exists. Tokens + email live in
     *  SharedPreferences (tokens Keystore-encrypted), so the user stays
     *  signed in across app restarts until they log out or the refresh
     *  token expires/is revoked. */
    val isSignedIn: Boolean
        get() = userEmail != null && refreshToken != null

    /** Email-verification flag from the login/register response or
     *  GET /api/me. Null = unknown yet (older session); the profile then
     *  refreshes it from the server before showing any banner. */
    var emailVerified: Boolean?
        get() = if (sp.contains("email_verified"))
            sp.getBoolean("email_verified", false) else null
        set(v) {
            val e = sp.edit()
            if (v == null) e.remove("email_verified")
            else e.putBoolean("email_verified", v)
            e.apply()
        }

    fun signOut() {
        sp.edit().remove("email").remove("last_email").remove("avatar_seed")
            .remove("access").remove("refresh")
            .remove("session_id").remove("email_verified").apply()
    }
}

/** AES-GCM token encryption backed by the Android Keystore. */
private object TokenCrypto {
    private const val ALIAS = "linkora-token-key"
    private const val PREFIX = "enc:v1:"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun encrypt(plain: String?): String? {
        if (plain == null) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val body = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.encodeToString(body, Base64.NO_WRAP)
        } catch (e: Exception) {
            null // never fall back to storing a token in plaintext
        }
    }

    fun decrypt(stored: String?): String? {
        if (stored == null) return null
        if (!stored.startsWith(PREFIX)) return null // legacy/plaintext: force re-login
        return try {
            val body = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(128, body.copyOfRange(0, 12)),
            )
            String(cipher.doFinal(body.copyOfRange(12, body.size)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}

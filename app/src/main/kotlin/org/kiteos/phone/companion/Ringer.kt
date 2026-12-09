package org.kiteos.phone.companion

import android.content.Context
import android.media.AudioManager
import android.util.Log

/**
 * The ringer as it is (the computer sets it through the phone's shell), and
 * vibrate while a computer is connected (owner, 2026-12-08): when the computer
 * connects, a phone that rings is set to vibrate, and when the computer
 * goes (lets go, the phone leaves its Wi-Fi, the word lapses) it rings again.
 * A mode chosen in between (on the phone, or in the Phone app) is left as it
 * is: only the vibrate this set is undone.
 *
 * What to put back is kept in the companion's preferences, so a phone that
 * restarted or a companion that was stopped while connected still rings
 * again (KiteService puts it back when it starts with no computer).
 */
object Ringer {
    private const val PREFS = "ringer"
    private const val RESTORE = "restore"
    private const val TAG = "KiteRinger"

    fun current(context: Context): String = when (audio(context)?.ringerMode) {
        AudioManager.RINGER_MODE_SILENT -> "silent"
        AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
        else -> "normal"
    }

    fun set(context: Context, mode: String): Boolean {
        val am = audio(context) ?: return false
        val value = when (mode) {
            "silent" -> AudioManager.RINGER_MODE_SILENT
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "normal" -> AudioManager.RINGER_MODE_NORMAL
            else -> return false
        }
        return try {
            am.ringerMode = value
            true
        } catch (e: SecurityException) {
            Log.i(TAG, "not allowed to set $mode: ${e.message}")
            false
        }
    }

    /** The computer connected and wants the phone on vibrate. */
    fun vibrateWhileConnected(context: Context) {
        if (prefs(context).contains(RESTORE)) return          // already done for this connection
        if (current(context) != "normal") return              // vibrate or silent already: leave it
        if (set(context, "vibrate")) {
            prefs(context).edit().putString(RESTORE, "normal").apply()
            Log.i(TAG, "vibrate while connected")
        }
    }

    /** The computer went (or no longer wants it): ring again, unless the
     * mode was changed in the meantime. */
    fun restoreAfterConnection(context: Context) {
        val p = prefs(context)
        val back = p.getString(RESTORE, null) ?: return
        p.edit().remove(RESTORE).apply()
        if (current(context) == "vibrate") {
            set(context, back)
            Log.i(TAG, "back to $back")
        }
    }

    /** The computer opened a window of the phone (an app or the phone's own screen): its sound
     * plays on the computer, and Android turns it down by the phone's media volume before the
     * computer hears it, so the media volume goes to full and the computer's own volume decides
     * (owner, 2026-12-10). The level before is kept until the last window closes. */
    fun mediaFullWhileStreaming(context: Context) {
        val a = audio(context) ?: return
        val p = prefs(context)
        try {
            if (!p.contains(MEDIA_RESTORE)) {           // a restart mid-stream keeps the first level
                p.edit().putInt(MEDIA_RESTORE, a.getStreamVolume(AudioManager.STREAM_MUSIC)).apply()
            }
            a.setStreamVolume(AudioManager.STREAM_MUSIC, a.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
            Log.i(TAG, "media volume full while windows are open")
        } catch (e: SecurityException) {
            Log.i(TAG, "media volume not set: ${e.message}")
        }
    }

    /** The last window closed (or the computer went): the media volume as it was before. */
    fun mediaBackAfterStreaming(context: Context) {
        val p = prefs(context)
        if (!p.contains(MEDIA_RESTORE)) return
        val back = p.getInt(MEDIA_RESTORE, 0)
        p.edit().remove(MEDIA_RESTORE).apply()
        try {
            audio(context)?.setStreamVolume(AudioManager.STREAM_MUSIC, back, 0)
            Log.i(TAG, "media volume back to $back")
        } catch (e: SecurityException) {
            Log.i(TAG, "media volume not put back: ${e.message}")
        }
    }

    private const val MEDIA_RESTORE = "media_restore"

    /** The media volume chosen for the phone (level, max), as the computer's slider shows it
     * (owner, 2026-12-10). While windows stream it is the level kept to come back to, not the full
     * volume held for the computer. */
    fun media(context: Context): Pair<Int, Int> {
        val a = audio(context) ?: return 0 to 0
        val p = prefs(context)
        val level = if (p.contains(MEDIA_RESTORE)) p.getInt(MEDIA_RESTORE, 0)
            else a.getStreamVolume(AudioManager.STREAM_MUSIC)
        return level to a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    }

    fun mediaEvent(context: Context): String {
        val (level, max) = media(context)
        return "{\"type\":\"media\",\"level\":$level,\"max\":$max}"
    }

    /** The computer's slider: the media volume at LEVEL now, or, while windows stream (held at full
     * for the computer), the level it goes back to when they close. */
    fun setMedia(context: Context, level: Int): Boolean {
        val a = audio(context) ?: return false
        val v = level.coerceIn(0, a.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        val p = prefs(context)
        if (p.contains(MEDIA_RESTORE)) {
            p.edit().putInt(MEDIA_RESTORE, v).apply()
            Log.i(TAG, "media volume after the windows: $v")
            return true
        }
        return try {
            a.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
            true
        } catch (e: SecurityException) {
            Log.i(TAG, "media volume not set: ${e.message}")
            false
        }
    }

    private fun audio(context: Context): AudioManager? = context.getSystemService(AudioManager::class.java)

    private fun prefs(context: Context) =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

package org.kiteos.phone.companion

import android.content.Context
import android.media.AudioManager
import android.util.Log

/**
 * Ring, vibrate or silent, for the KiteOS computer's Phone app, and vibrate
 * while a computer is connected (owner, 2026-12-08): when the computer
 * connects, a phone that rings is set to vibrate, and when the computer
 * goes (lets go, the phone leaves its Wi-Fi, the word lapses) it rings again.
 * A mode chosen in between (on the phone, or in the Phone app) is left as it
 * is: only the vibrate this set is undone.
 *
 * What to put back is kept in the companion's preferences, so a phone that
 * restarted or a companion that was stopped while connected still rings
 * again (KiteService puts it back when it starts with no computer).
 *
 * Silent needs Do Not Disturb access on Android; the computer's notification
 * access gives it (a notification listener may change the ringer).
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

    private fun audio(context: Context): AudioManager? = context.getSystemService(AudioManager::class.java)

    private fun prefs(context: Context) =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

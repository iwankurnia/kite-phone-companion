package org.kiteos.phone.companion

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.provider.Settings
import android.util.Log

/**
 * Auto-connect: Wireless debugging switched on by itself whenever the phone
 * is on Wi-Fi, so a paired KiteOS computer finds the phone without the
 * owner going to Developer options (Android below 17 switches it off after
 * every restart and Wi-Fi change; Android 17 does this itself on networks
 * the owner trusted).
 *
 * Switched on and off with the "KiteOS" Quick Settings tile (KiteTile).
 * Needs WRITE_SECURE_SETTINGS, which no app can ask for: the KiteOS computer
 * grants it once over adb after pairing (`pm grant`). The only setting it
 * writes is adb_wifi_enabled.
 *
 * Nothing runs in between: Android delivers "the phone is on Wi-Fi" to
 * WifiReceiver through a PendingIntent network request, also while the
 * companion is not running. Android drops that request when the phone
 * restarts and when the companion is updated (found on the Infinix,
 * 2026-12-07), so BootReceiver registers it again after either, and so does
 * every read of the state by the computer (registering is idempotent: the
 * same PendingIntent replaces the earlier request).
 * The first time on a new network Android itself asks whether to allow
 * Wireless debugging there ("Always allow on this network").
 */
object AutoConnect {
    private const val TAG = "KiteAutoConnect"
    private const val PREFS = "auto_connect"
    private const val KEY_ON = "on"
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

    fun allowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isOn(context: Context): Boolean =
        allowed(context) && prefs(context).getBoolean(KEY_ON, false)

    /** The tile's switch: on starts listening for Wi-Fi (and switches it on
     * now when on Wi-Fi); off stops listening and switches it off. */
    fun set(context: Context, on: Boolean) {
        if (!allowed(context)) return
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        if (on) {
            listen(context)
            if (onWifi(context)) wireless(context, true)
        } else {
            stopListening(context)
            wireless(context, false)
        }
    }

    /** After a restart: listen again if auto-connect is on. */
    fun restore(context: Context) {
        if (isOn(context)) {
            listen(context)
            if (onWifi(context)) wireless(context, true)
        }
    }

    /** The phone joined Wi-Fi (WifiReceiver). */
    /** Wireless debugging went off: on again if the tile is on and the
     * phone is still on Wi-Fi (off for good with Wi-Fi gone). */
    fun keepOn(context: Context) {
        if (isOn(context) && onWifi(context)) wireless(context, true)
    }

    fun onWifiJoined(context: Context) {
        if (isOn(context)) wireless(context, true) else stopListening(context)
    }

    fun wirelessOn(context: Context): Boolean =
        try {
            Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, 0) == 1
        } catch (e: SecurityException) {
            false
        }

    private fun wireless(context: Context, on: Boolean) {
        if (wirelessOn(context) == on) return
        try {
            Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, if (on) 1 else 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "not allowed to switch Wireless debugging: ${e.message}")
        }
    }

    private fun onWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun request(): NetworkRequest =
        NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()

    private fun pending(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, 0, Intent(context, WifiReceiver::class.java),
            // mutable: Android adds the network to the intent it sends
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

    private fun listen(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            cm.registerNetworkCallback(request(), pending(context))
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not listen for Wi-Fi: ${e.message}")
        }
    }

    private fun stopListening(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            cm.unregisterNetworkCallback(pending(context))
        } catch (e: RuntimeException) {
            // was not registered
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Android says the phone is on Wi-Fi (the PendingIntent network request). */
class WifiReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AutoConnect.onWifiJoined(context)
    }
}

/** A restart or an update of the companion forgets network requests: register again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) AutoConnect.restore(context)
    }
}

package org.kiteos.phone.companion

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.provider.Settings
import android.util.Log
import java.net.Inet4Address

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
 *
 * On demand (owner, 2026-12-08: debugging, USB and wireless, on only when
 * it is wanted): with the tile on, debugging is switched on ("open") when
 *  - the phone joins a Wi-Fi network where a KiteOS computer has connected
 *    to it before (remembered by the router's address and the network's
 *    size, e.g. 192.168.0.1/24: the network's name would need location
 *    access),
 *  - a computer's USB cable goes in (USB power, not a charger),
 *  - the tile is tapped while it rests;
 * and off again when no computer has come OPEN_FOR_MS after it opened,
 * LET_GO_MS after the computer let go, or when the phone has neither Wi-Fi
 * nor the cable. USB debugging is on only while a computer's USB cable is
 * plugged in (owner, 2026-12-08); Android keeps it apart from Wireless
 * debugging, which carries on without it.
 * The waits are KiteService's (two delayed checks, nothing polls).
 */
object AutoConnect {
    private const val TAG = "KiteAutoConnect"
    private const val PREFS = "auto_connect"
    private const val KEY_ON = "on"
    private const val KEY_WANTED = "wanted"
    private const val KEY_KNOWN = "known_networks"
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    private const val ADB_ENABLED = "adb_enabled"
    const val OPEN_FOR_MS = 15 * 60_000L
    const val LET_GO_MS = 10 * 60_000L

    fun allowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isOn(context: Context): Boolean =
        allowed(context) && prefs(context).getBoolean(KEY_ON, false)

    /** The tile's switch (owner, 2026-12-08). On: USB debugging only with a
     * computer's cable in, Wireless debugging only on a trusted Wi-Fi (one
     * where the phone has been connected to a computer), then the companion
     * manages both. Off: both off, and it manages nothing any more: switch
     * them by hand in Developer options. */
    fun set(context: Context, on: Boolean) {
        if (!allowed(context)) return
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        if (on) {
            listen(context)
            open(context)
        } else {
            // the tile off (owner, 2026-12-08): USB and Wireless debugging
            // off, and nothing switches them on by itself until it is on again
            stopListening(context)
            prefs(context).edit().putBoolean(KEY_WANTED, false).apply()
            wireless(context, false)
            setGlobal(context, ADB_ENABLED, false)
        }
    }

    /** After a restart (and on every read of the state by the computer):
     * listen again if auto-connect is on, and open what is wanted now. */
    fun restore(context: Context) {
        if (isOn(context)) {
            listen(context)
            open(context)
        }
    }

    /** Debugging is open (on demand). */
    fun wanted(context: Context): Boolean = isOn(context) && prefs(context).getBoolean(KEY_WANTED, false)

    /** Open what is wanted now: USB debugging on a computer's cable (off
     * without one), Wireless debugging on a trusted Wi-Fi or while a
     * computer is connected (left as it is otherwise: switched on by hand on
     * a new network, it stays). KiteService closes it again when no
     * computer comes. */
    fun open(context: Context) {
        if (!isOn(context)) return
        val usb = onUsb(context)
        val wifi = onWifi(context) && (onKnownWifi(context) || KiteService.isConnected())
        setGlobal(context, ADB_ENABLED, usb)
        if (wifi) wireless(context, true)
        if (!usb && !wifi) return
        prefs(context).edit().putBoolean(KEY_WANTED, true).apply()
        Log.i(TAG, "debugging on: usb=$usb wifi=$wifi")
        KiteService.opened()
    }

    /** Switch debugging off (USB debugging off takes Wireless with it). */
    fun close(context: Context) {
        if (!isOn(context)) return
        prefs(context).edit().putBoolean(KEY_WANTED, false).apply()
        wireless(context, false)
        setGlobal(context, ADB_ENABLED, false)
        Log.i(TAG, "debugging off: no computer wants it")
    }

    /** A computer's USB cable came out: USB debugging off (Wireless
     * debugging carries on without it). */
    fun usbGone(context: Context) {
        if (isOn(context)) setGlobal(context, ADB_ENABLED, false)
    }

    /** Wireless debugging went off: on again while debugging is open and
     * the phone is still on Wi-Fi. */
    fun keepOn(context: Context) {
        if (wanted(context) && onWifi(context) && (onKnownWifi(context) || KiteService.isConnected())) {
            wireless(context, true)
        }
    }

    /** The phone joined Wi-Fi (WifiReceiver): open on a remembered network;
     * while open, Wireless debugging on. */
    fun onWifiJoined(context: Context, network: Network? = null) {
        if (!isOn(context)) {
            stopListening(context)
            return
        }
        if (known(context, network)) open(context) else keepOn(context)
    }

    /** A computer is connected over this Wi-Fi: remember the network (not
     * while a computer's cable is in: the connection may be the cable). */
    fun remember(context: Context) {
        if (onUsb(context)) return
        val key = networkKey(context, null) ?: return
        val set = prefs(context).getStringSet(KEY_KNOWN, emptySet())!!
        if (key !in set) prefs(context).edit().putStringSet(KEY_KNOWN, set + key).apply()
    }

    fun onKnownWifi(context: Context): Boolean = known(context, null)

    private fun known(context: Context, network: Network?): Boolean {
        val key = networkKey(context, network) ?: return false
        return key in prefs(context).getStringSet(KEY_KNOWN, emptySet())!!
    }

    /** "router/prefix" of a Wi-Fi network (the active one when NETWORK is null). */
    fun networkKey(context: Context, network: Network?): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val net = network ?: cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(net) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        return keyOf(cm.getLinkProperties(net) ?: return null)
    }

    fun keyOf(lp: LinkProperties): String? {
        val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress ?: return null
        val v4 = lp.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        return "$gw/${v4.prefixLength}"
    }

    /** On a computer's USB cable: the phone's USB is set up by a host (a
     * charger never does that), or the battery says USB power. A laptop's
     * USB-C port that gives 3 A makes the phone say "AC powered", as a wall
     * charger does (found 2026-12-08 on the Sharp Sense 10 and the Fujitsu:
     * USB debugging stayed off and the phone stayed on Wi-Fi with the cable in). */
    fun onUsb(context: Context): Boolean {
        val usb = context.registerReceiver(null, android.content.IntentFilter(USB_STATE))
        if (usb != null && usb.getBooleanExtra("connected", false) && usb.getBooleanExtra("configured", false)) {
            return true
        }
        val battery = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == BatteryManager.BATTERY_PLUGGED_USB
    }

    /** Android's own (sticky) USB state broadcast: "connected", "configured". */
    const val USB_STATE = "android.hardware.usb.action.USB_STATE"

    private fun setGlobal(context: Context, name: String, on: Boolean) {
        try {
            if (Settings.Global.getInt(context.contentResolver, name, 0) == (if (on) 1 else 0)) return
            Settings.Global.putInt(context.contentResolver, name, if (on) 1 else 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "not allowed to switch $name: ${e.message}")
        }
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

    fun onWifi(context: Context): Boolean {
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
        @Suppress("DEPRECATION")
        val network = intent.getParcelableExtra<Network>(ConnectivityManager.EXTRA_NETWORK)
        AutoConnect.onWifiJoined(context, network)
    }
}

/** A restart or an update of the companion forgets network requests: register again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            AutoConnect.restore(context)
            // no computer survives a restart: a phone put on vibrate for one rings again
            if (intent.action == Intent.ACTION_BOOT_COMPLETED) Ringer.restoreAfterConnection(context)
        }
    }
}

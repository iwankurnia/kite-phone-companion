package org.kiteos.phone.companion

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * KiteOS Phone's accessibility service: the one part of the companion that
 * keeps running, and only to do three things while the owner wants them.
 *
 * 1. While a KiteOS computer is connected, the phone never sleeps or locks
 *    by itself: the KiteOS lock (LockActivity) shows as soon as the computer
 *    connects and closes as soon as it goes; unlocked in between, it shows
 *    again after a quiet spell (a little shorter than the phone's own
 *    screen timeout). The lock keeps
 *    the screen on so the computer's windows of phone apps keep working. A
 *    quiet spell is one with no accessibility event from any app (touches,
 *    scrolling, typing and window changes all send one).
 * 2. Auto-connect: Wireless debugging switched on when the phone joins Wi-Fi
 *    (AutoConnect). Android starts accessibility services itself after a
 *    restart, which phone makers' background limits (XOS, MIUI ...) do not
 *    stop the way they stop broadcasts to an app.
 * 3. Knowing whether the computer is connected: it says so with a
 *    CONNECTED broadcast (DUMP-guarded: only adb's shell), renewed every
 *    minute and lapsing after the time it gives; Wi-Fi going away or a
 *    DISCONNECTED broadcast end it at once.
 *
 * 5. While the computer mirrors the phone's own screen (MIRROR, on=true) the
 *    KiteOS lock is closed and stays away (it would be what the mirror
 *    shows); when the mirror closes (on=false) the lock shows again at once.
 * 4. Debugging on demand (AutoConnect): opened on a remembered Wi-Fi, a
 *    computer's USB cable or the tile, and closed when no computer comes
 *    within OPEN_FOR_MS or LET_GO_MS after it let go (one delayed check),
 *    or with neither Wi-Fi nor the cable.
 *
 * 6. Managed sleep (managed_sleep, asked for by the computer; owner,
 *    2026-12-14): no KiteOS lock at all. ScreenBridge, run by the computer
 *    as adb's shell, turns every sleep Android would take (its screen
 *    timeout, the power button) into a locked phone with its panel off that
 *    stays awake, so the computer's windows keep working. While it is dark
 *    (CONNECTED dark=true) this service holds the screen on, so Android's
 *    timeout does not put the dark phone to sleep for real; while it is lit
 *    the phone is left to Android, exactly as without a computer.
 *
 * No timer runs while no computer is connected; while one is, one delayed
 * check waits for the quiet spell and is moved on by each event. While
 * debugging is open with no computer, one delayed check waits to close it.
 */
class KiteService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastActivity = SystemClock.elapsedRealtime()
    private val idleCheck = Runnable { checkIdle() }
    private val lapse = Runnable { disconnected() }
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var lastNetworkKey: String? = null

    /** Debugging open and no computer: close it (AutoConnect). */
    private val closeCheck = Runnable {
        Log.i(TAG, "close check: connected=${isConnected()} wanted=${AutoConnect.wanted(this)}")
        if (!isConnected() && AutoConnect.wanted(this)) AutoConnect.close(this)
    }

    private fun closeLater(ms: Long) {
        handler.removeCallbacks(closeCheck)
        if (AutoConnect.wanted(this)) {
            handler.postDelayed(closeCheck, ms)
            Log.i(TAG, "debugging closes in ${ms / 60_000} min unless a computer connects")
        }
    }

    /** A computer's USB cable in: open; out, with no computer and no
     * remembered Wi-Fi: closed. */
    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                // a computer may take a few seconds to set the phone's USB up:
                // looked at again a little later
                Intent.ACTION_POWER_CONNECTED -> for (wait in listOf(1500L, 5000L)) handler.postDelayed({
                    if (AutoConnect.onUsb(this@KiteService)) AutoConnect.open(this@KiteService)
                }, wait)
                Intent.ACTION_POWER_DISCONNECTED -> handler.postDelayed({
                    AutoConnect.usbGone(this@KiteService)
                    if (!isConnected() && !AutoConnect.onKnownWifi(this@KiteService)) {
                        AutoConnect.close(this@KiteService)
                    }
                }, 1500)
            }
        }
    }

    private val signals = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_CONNECTED -> {
                    // managed_sleep (KiteOS Phone for Windows 1.1.2+): no
                    // KiteOS lock; the screen held only while ScreenBridge
                    // keeps the phone dark (dark)
                    useManagedSleep(intent.getBooleanExtra("managed_sleep", false))
                    darkNow = intent.getBooleanExtra("dark", false)
                    connected(
                        intent.getIntExtra("for", DEFAULT_FOR).coerceIn(30, 3600),
                        intent.getStringExtra("name") ?: "",
                    )
                    // vibrate while connected (the computer's setting, sent
                    // with every renewal: switched off, it rings again)
                    if (intent.getBooleanExtra("vibrate", false)) {
                        Ringer.vibrateWhileConnected(this@KiteService)
                    } else {
                        Ringer.restoreAfterConnection(this@KiteService)
                    }
                    // wifi_link (KiteOS Phone 1.2.11+): whether the computer
                    // reaches the phone over Wi-Fi; an older computer does not
                    // say, so the phone's own USB state decides
                    val overWifi = if (intent.hasExtra("wifi_link")) {
                        intent.getBooleanExtra("wifi_link", false)
                    } else {
                        !AutoConnect.onUsb(this@KiteService)
                    }
                    streaming(intent.getBooleanExtra("streaming", false), overWifi)
                }
                ACTION_DISCONNECTED -> disconnected()
                ACTION_MIRROR -> mirror(intent.getBooleanExtra("on", false))
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        val filter = IntentFilter(ACTION_CONNECTED).apply {
            addAction(ACTION_DISCONNECTED)
            addAction(ACTION_MIRROR)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(signals, filter, PERMISSION, null, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(signals, filter, PERMISSION, null)
        }
        val plugs = IntentFilter(Intent.ACTION_POWER_CONNECTED).apply {
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(power, plugs, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(power, plugs)
        }
        instance = this
        watchWifi()
        watchWirelessDebugging()
        AutoConnect.restore(this)
        if (AutoConnect.wanted(this) && !isConnected()) closeLater(AutoConnect.OPEN_FOR_MS)
        // stopped or restarted while a computer was connected: ring again
        if (!isConnected()) {
            Ringer.restoreAfterConnection(this)
            Ringer.mediaBackAfterStreaming(this)
        }
    }

    /** Wireless debugging switched off (by hand, or Android on a Wi-Fi
     * change): the computer cannot be connected over Wi-Fi any more, so the
     * lock closes at once rather than when the computer's word lapses. */
    private val debugging = object : android.database.ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            if (AutoConnect.wirelessOn(this@KiteService)) return
            disconnected()
            // With the KiteOS tile on, Wireless debugging stays on while the
            // phone is on Wi-Fi, whatever switched it off (owner, 2026-12-08:
            // it went off with the phone still on the same network); the
            // tile is the way to switch it off. A moment's wait lets Android
            // finish switching it off before it is switched on again.
            handler.postDelayed({ AutoConnect.keepOn(this@KiteService) }, 2000)
        }
    }

    private fun watchWirelessDebugging() {
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor("adb_wifi_enabled"), false, debugging)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName == packageName) return       // the lock itself is no activity
        if (managedSleep) return                            // Android's own timeout decides
        lastActivity = SystemClock.elapsedRealtime()
        if (isConnected()) scheduleIdle()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        if (instance === this) instance = null
        try { unregisterReceiver(power) } catch (e: IllegalArgumentException) {}
        streaming(false)
        holdScreen(false)
        handler.removeCallbacksAndMessages(null)
        contentResolver.unregisterContentObserver(debugging)
        try { unregisterReceiver(signals) } catch (e: IllegalArgumentException) {}
        wifiCallback?.let {
            try {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it)
            } catch (e: RuntimeException) {}
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------- connection
    private fun connected(seconds: Int, name: String) {
        val was = isConnected()
        connectedUntil = SystemClock.elapsedRealtime() + seconds * 1000L
        if (name.isNotBlank()) computerName = name
        handler.removeCallbacks(lapse)
        handler.postDelayed(lapse, seconds * 1000L)
        if (!was) {
            Log.i(TAG, "computer connected")
            // on demand: this network is one to open on, and debugging is
            // the computer's now (closed again after it lets go)
            AutoConnect.remember(this)
            AutoConnect.open(this)
        }
        handler.removeCallbacks(closeCheck)
        if (managedSleep) {
            // ScreenBridge darkens the phone on connect (owner, 2026-12-14);
            // held on only while it is dark
            holdScreen(darkNow)
        } else if (!was) {
            // the KiteOS lock at once when a computer connects (owner,
            // 2026-12-08: "lock phone directly on connect and release directly
            // on disconnect"); unlocked while connected, it comes back after
            // the quiet spell (checkIdle). Android's own screen timeout never
            // gets in first: it counted from the last touch and put an idle
            // phone to sleep behind its own lock screen (holdScreen)
            holdScreen(true)
            if (!mirroring && !LockActivity.showing) {
                startActivity(Intent(this, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            scheduleIdle()
        }
    }

    /** While a computer is connected, Android's screen timeout never puts
     * the phone to sleep: the KiteOS lock takes its place after the quiet
     * spell. The power button still does (a screen lock does not stop it). */
    private var screenLock: PowerManager.WakeLock? = null

    @Suppress("DEPRECATION")
    private fun holdScreen(on: Boolean) {
        if (on && screenLock == null) {
            val power = getSystemService(PowerManager::class.java) ?: return
            screenLock = try {
                power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "KiteOS:connected").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (e: RuntimeException) {
                null
            }
        } else if (!on) {
            screenLock?.let { try { if (it.isHeld) it.release() } catch (e: RuntimeException) {} }
            screenLock = null
        }
    }

    // ------------------------------------------------------ managed sleep
    /** ScreenBridge has the phone dark (the computer's CONNECTED dark). */
    private var darkNow = false

    /** The computer asks for managed sleep (managed_sleep) or for the KiteOS
     * lock; it says so with every CONNECTED. */
    private fun useManagedSleep(on: Boolean) {
        if (on == managedSleep) return
        managedSleep = on
        Log.i(TAG, "managedSleep=$on")
        if (!isConnected()) return
        // changed while connected (a different computer took over)
        handler.removeCallbacks(idleCheck)
        holdScreen(false)
        if (on) {
            LockActivity.close()
        } else {
            holdScreen(true)          // the KiteOS lock comes after the quiet spell
            scheduleIdle()
        }
    }

    // ------------------------------------------------------------ streaming
    /** While the computer shows this phone's apps over Wi-Fi: Wi-Fi power
     * saving off (one low-latency lock, as games and video calls use). With
     * it on, the phone answered anywhere from 8 to 420 ms on a 2.4 GHz
     * network and the windows stuttered (2026-12-08). Only while windows are
     * open, and never over a cable: there it does no good, and on the Sharp
     * SH-M33 (Android 17) it broke the phone's own Wi-Fi: sending fell from
     * about 300 to 1-6 Mbit/s and Android dropped and blocked the network,
     * one network after another (2026-12-10). Only one lock: the deprecated
     * high-performance one was held as a second low-latency lock there. */
    private var wifiLock: WifiManager.WifiLock? = null

    private var isStreaming = false

    private fun streaming(on: Boolean, overWifi: Boolean = false) {
        if (on && !isStreaming) Ringer.mediaFullWhileStreaming(this)
        else if (!on) Ringer.mediaBackAfterStreaming(this)   // also a hold left by an earlier run (a restart mid-stream)
        isStreaming = on
        lowLatencyWifi(on && overWifi)
    }

    private fun lowLatencyWifi(on: Boolean) {
        val held = wifiLock
        if (on && held == null) {
            val wifi = applicationContext.getSystemService(WifiManager::class.java) ?: return
            try {
                val lock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "KiteOS:streaming")
                lock.setReferenceCounted(false)
                lock.acquire()
                wifiLock = lock
            } catch (e: RuntimeException) {}
        } else if (!on && held != null) {
            try { if (held.isHeld) held.release() } catch (e: RuntimeException) {}
            wifiLock = null
        }
    }

    private fun disconnected() {
        streaming(false)
        holdScreen(false)
        mirroring = false
        val was = isConnected()
        connectedUntil = 0
        if (was) {
            Log.i(TAG, "computer let go")
            closeLater(AutoConnect.LET_GO_MS)
        }
        handler.removeCallbacks(lapse)
        handler.removeCallbacks(idleCheck)
        LockActivity.close()
        Ringer.restoreAfterConnection(this)
    }

    // ---------------------------------------------------------------- idle
    private fun idleLimit(): Long {
        val timeout = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)
        } catch (e: Settings.SettingNotFoundException) {
            30_000
        }
        return maxOf(MIN_IDLE, timeout.toLong() - BEFORE_TIMEOUT)
    }

    private fun scheduleIdle() {
        handler.removeCallbacks(idleCheck)
        val wait = lastActivity + idleLimit() - SystemClock.elapsedRealtime()
        handler.postDelayed(idleCheck, maxOf(0L, wait))
    }

    /** The computer mirrors the phone's own screen: no lock while it does;
     * the lock back at once when it stops. */
    private fun mirror(on: Boolean) {
        mirroring = on
        if (managedSleep) {
            // no KiteOS lock to move aside; ScreenBridge locks and darkens the
            // phone again when the computer's mirror window closes
            Log.i(TAG, "mirroring=$on")
            return
        }
        if (on) {
            handler.removeCallbacks(idleCheck)
            LockActivity.close()
        } else if (isConnected() && !LockActivity.showing) {
            lastActivity = SystemClock.elapsedRealtime()
            startActivity(Intent(this, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Log.i(TAG, "mirroring=$on")
    }

    private fun checkIdle() {
        if (managedSleep) return             // Android's own timeout, then ScreenBridge
        if (!isConnected() || LockActivity.showing || mirroring) return
        val quiet = SystemClock.elapsedRealtime() - lastActivity
        if (quiet < idleLimit()) {
            scheduleIdle()
            return
        }
        // the power button put it to sleep: the owner's choice, leave it
        val power = getSystemService(PowerManager::class.java)
        if (power != null && !power.isInteractive) return
        startActivity(Intent(this, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------------------------------------------------------------- Wi-Fi
    private fun watchWifi() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.post { AutoConnect.keepOn(this@KiteService) }
            }

            // the router's address comes with the link: a remembered network opens
            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                val key = AutoConnect.keyOf(lp) ?: return
                handler.post {
                    if (key != lastNetworkKey) {
                        lastNetworkKey = key
                        AutoConnect.onWifiJoined(this@KiteService, network)
                    }
                }
            }

            override fun onLost(network: Network) {
                handler.post {
                    lastNetworkKey = null
                    disconnected()                            // the computer is gone with it
                }
                // neither Wi-Fi nor the cable: nothing to debug over
                handler.postDelayed({
                    if (!AutoConnect.onWifi(this@KiteService) && !AutoConnect.onUsb(this@KiteService)) {
                        AutoConnect.close(this@KiteService)
                    }
                }, 3000)
            }
        }
        try {
            cm.registerNetworkCallback(request, callback)
            wifiCallback = callback
        } catch (e: RuntimeException) {}
    }

    companion object {
        const val ACTION_CONNECTED = "org.kiteos.phone.companion.CONNECTED"
        const val ACTION_DISCONNECTED = "org.kiteos.phone.companion.DISCONNECTED"
        const val ACTION_MIRROR = "org.kiteos.phone.companion.MIRROR"
        const val PERMISSION = "android.permission.DUMP"
        const val DEFAULT_FOR = 75
        const val MIN_IDLE = 10_000L
        const val BEFORE_TIMEOUT = 5_000L
        const val TAG = "KiteService"

        @Volatile var running = false
        @Volatile var mirroring = false
        /** Managed sleep instead of the KiteOS lock (the computer's managed_sleep). */
        @Volatile var managedSleep = false
        @Volatile private var instance: KiteService? = null

        /** Debugging was opened: closed again if no computer comes. */
        fun opened() {
            val s = instance ?: return
            s.handler.post { if (!isConnected()) s.closeLater(AutoConnect.OPEN_FOR_MS) }
        }
        @Volatile var connectedUntil = 0L
        @Volatile var computerName = ""

        fun isConnected() = SystemClock.elapsedRealtime() < connectedUntil

        fun component(context: Context) = ComponentName(context, KiteService::class.java)

        /** Is it switched on in Android's accessibility settings? */
        fun enabled(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = component(context)
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        /** Switch it on through the secure setting (the computer's grant
         * allows it), keeping any other service the owner has on. */
        fun enable(context: Context): Boolean {
            if (enabled(context)) return true
            if (!AutoConnect.allowed(context)) return false
            return try {
                val cr = context.contentResolver
                val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                val me = component(context).flattenToString()
                val next = if (list.isNullOrBlank()) me else "$list:$me"
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next)
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                true
            } catch (e: SecurityException) {
                false
            }
        }
    }
}

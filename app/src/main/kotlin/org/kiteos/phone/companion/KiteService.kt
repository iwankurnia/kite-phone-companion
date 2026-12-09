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
import android.accessibilityservice.GestureDescription
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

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
                    streaming(intent.getBooleanExtra("streaming", false))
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
        if (!isConnected()) Ringer.restoreAfterConnection(this)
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
        lastActivity = SystemClock.elapsedRealtime()
        if (isConnected()) scheduleIdle()
        if (event != null && event.eventType and APPS_EVENTS != 0 && isStreaming && Events.listening()) checkAppsSoon()
    }

    // ----------------------------- the computer's app windows (ShownApps)
    private val appsChecks = APPS_LOOKS_MS.map { Runnable { checkApps() } }

    /** While the computer shows apps: looked at every APPS_TICK_MS as well. A
     * video can start with no event at all (X's videos, 2026-12-10), and the
     * computer has to know before the next key. The phone is encoding those
     * windows' video meanwhile; one walk of at most VIDEO_NODES views every
     * two seconds is small beside it, and none of it runs without windows. */
    private val appsTick = object : Runnable {
        override fun run() {
            if (!isStreaming) return
            val f = focused
            if (f == "") return            // no phone window in front: nothing to look at until FOCUS
            if (Events.listening()) checkApps()
            handler.postDelayed(this, if (f == null) APPS_TICK_MS else FOCUS_TICK_MS)
        }
    }

    /** The app whose window is in front on the computer (FOCUS, the owner's design, 2026-12-10): null while
     * the computer has not said (an older KiteOS: every window is looked at every APPS_TICK_MS), "" when no
     * phone window is in front (nothing is looked at). With one named, only its window is looked at: at once,
     * then every FOCUS_TICK_MS while it stays in front. */
    @Volatile private var focused: String? = null

    private fun focusOn(pkg: String) {
        focused = pkg
        handler.removeCallbacks(appsTick)
        if (!isStreaming) return
        if (Events.listening()) checkApps()
        if (pkg.isNotEmpty()) handler.postDelayed(appsTick, FOCUS_TICK_MS)
    }

    /** Looked at once things settle (events come in bursts, scrolling in a
     * stream: looked at when it stops), and again a little later: a video
     * starts after the tap that opened it, and a playing video sends no
     * event (YouTube Shorts were missed with one look, 2026-12-10). */
    private fun checkAppsSoon() {
        appsChecks.forEachIndexed { i, check ->
            handler.removeCallbacks(check)
            handler.postDelayed(check, APPS_LOOKS_MS[i])
        }
    }

    /** For each display that is not the phone's own (scrcpy shows each app on
     * one of its own): its focused window, or else its top app window;
     * whether the focus in it is a text field, and whether a video view
     * covers at least half of it. */
    private fun checkApps() {
        val only = focused
        if (only == "") {
            ShownApps.windows(emptyList(), emptyList())
            return
        }
        val all = try { windowsOnAllDisplays } catch (e: RuntimeException) { return }
        val typing = mutableListOf<String>()
        val videos = mutableListOf<String>()
        val pagers = mutableListOf<String>()
        for (i in 0 until all.size()) {
            if (all.keyAt(i) == android.view.Display.DEFAULT_DISPLAY) continue
            val windows = all.valueAt(i)
            val window = windows.firstOrNull { it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                ?: continue
            val root = try { window.root } catch (e: RuntimeException) { null } ?: continue
            val pkg = root.packageName?.toString() ?: continue
            if (only != null && pkg != only) continue
            val focus = try { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (e: RuntimeException) { null }
            if (focus?.isEditable == true) typing.add(pkg)
            val bounds = android.graphics.Rect()
            window.getBoundsInScreen(bounds)
            val (video, pager) = look(root, bounds)
            if (video) videos.add(pkg)
            if (pager) pagers.add(pkg)
        }
        ShownApps.windows(typing, videos, pagers)
    }

    /** A video element (SurfaceView, TextureView, VideoView) shown in WINDOW,
     * whatever its shape (owner, 2026-12-10: a landscape video in a tall
     * window covers only a quarter of it), leaving out ones under
     * VIDEO_SHARE % of it (thumbnails, previews). Looked for breadth first
     * among at most VIDEO_NODES views, with a snap pager (isPager) in the same
     * walk. Returns (video, pager). */
    private fun look(root: AccessibilityNodeInfo, window: android.graphics.Rect): Pair<Boolean, Boolean> {
        val area = window.width().toLong() * window.height()
        if (area <= 0) return false to false
        var video = false
        var pager = false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        val r = android.graphics.Rect()
        while (queue.isNotEmpty() && seen < VIDEO_NODES) {
            val node = queue.removeFirst()
            seen++
            if (!video && node.className?.toString() in VIDEO_CLASSES && node.isVisibleToUser) {
                node.getBoundsInScreen(r)
                if (r.width().toLong() * r.height() * 100 >= area * VIDEO_SHARE) video = true
            }
            if (!pager && isPager(node, area)) pager = true
            if (video && pager) break
            for (c in 0 until node.childCount) {
                try { node.getChild(c) } catch (e: RuntimeException) { null }?.let { queue.add(it) }
            }
        }
        return video to pager
    }

    /** A snap pager (YouTube's ReelRecyclerView, ViewPager2, Compose's pagers): a scrollable list (it has
     * collection info, which a plain ScrollView has not) covering at least PAGER_SHARE of the window, whose
     * visible page fills it (90 % of its width and height). A feed's items are much shorter than the feed. */
    private fun isPager(node: AccessibilityNodeInfo, area: Long): Boolean {
        if (!node.isScrollable || node.collectionInfo == null) return false
        val r = android.graphics.Rect()
        node.getBoundsInScreen(r)
        if (r.width().toLong() * r.height() * 100 < area * PAGER_SHARE) return false
        val c = android.graphics.Rect()
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (e: RuntimeException) { null } ?: continue
            if (!child.isVisibleToUser) continue
            child.getBoundsInScreen(c)
            if (c.width() * 10 >= r.width() * 9 && c.height() * 10 >= r.height() * 9) return true
        }
        return false
    }

    override fun onInterrupt() {}

    // ------------------------------------------------- Up and Down as swipes
    /** While the computer shows this phone's apps: Up and Down in an app's
     * window there swipe it (Down = the next reel, or scrolls down; Up = the
     * previous one, or scrolls up; owner, 2026-12-08). Not in a text field
     * (the keys move the cursor there), not on the phone's own screen, not
     * with Shift/Ctrl/Alt; at most one swipe per SWIPE_EVERY_MS while held. */
    private var lastSwipe = 0L

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            Log.i(TAG, "key $code streaming=$isStreaming connected=${isConnected()} meta=${event.metaState}")
        }
        if (!isStreaming || !isConnected() || event.metaState and KEY_META != 0) return false
        val window = focusedComputerWindow()
        if (window == null) {
            if (event.action == KeyEvent.ACTION_DOWN) Log.i(TAG, "no focused window on a computer display")
            return false
        }
        val focus = try {
            window.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (e: RuntimeException) {
            null
        }
        if (focus?.isEditable == true) {
            if (event.action == KeyEvent.ACTION_DOWN) Log.i(TAG, "text field: key passed on")
            return false                                          // typing: the keys move the cursor
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val now = SystemClock.uptimeMillis()
            if (now - lastSwipe >= SWIPE_EVERY_MS) {
                lastSwipe = now
                swipe(window, next = code == KeyEvent.KEYCODE_DPAD_DOWN)
            }
        }
        return true                                               // both down and up: ours
    }

    /** The focused window on a display that is not the phone's own (scrcpy
     * shows each app on its own virtual display). */
    private fun focusedComputerWindow(): AccessibilityWindowInfo? {
        val all = try { windowsOnAllDisplays } catch (e: RuntimeException) { return null }
        for (i in 0 until all.size()) {
            val display = all.keyAt(i)
            if (display == android.view.Display.DEFAULT_DISPLAY) continue
            all.valueAt(i).firstOrNull { it.isFocused }?.let { return it }
        }
        return null
    }

    private fun swipe(window: AccessibilityWindowInfo, next: Boolean) {
        val r = android.graphics.Rect()
        window.getBoundsInScreen(r)
        if (r.height() <= 0) return
        val x = r.exactCenterX()
        val from = r.top + r.height() * if (next) 0.72f else 0.28f
        val to = r.top + r.height() * if (next) 0.28f else 0.72f
        val path = android.graphics.Path().apply { moveTo(x, from); lineTo(x, to) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, SWIPE_MS))
            .setDisplayId(window.displayId)
            .build()
        val ok = dispatchGesture(gesture, null, null)
        Log.i(TAG, "swipe ${if (next) "next" else "previous"} on display ${window.displayId}: $ok")
    }

    override fun onDestroy() {
        running = false
        Players.stop()
        handler.removeCallbacks(appsTick)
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
        if (!was) {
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

    // ------------------------------------------------------------ streaming
    /** While the computer shows this phone's apps: Wi-Fi power saving off
     * (a low-latency lock, as games and video calls use). With it on, the
     * phone answered anywhere from 8 to 420 ms on a 2.4 GHz network and the
     * windows stuttered (2026-12-08). Only while windows are open: it costs
     * the phone's battery. */
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()

    private var isStreaming = false

    private fun streaming(on: Boolean) {
        if (on != isStreaming) {
            // video views are usually "not important for accessibility":
            // included only while the computer shows apps (ShownApps)
            val all = android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            serviceInfo?.let { info ->
                info.flags = if (on) info.flags or all else info.flags and all.inv()
                serviceInfo = info
            }
            // looked at only while apps are shown there; none shown: nothing to say
            handler.removeCallbacks(appsTick)
            if (on) {
                checkAppsSoon()
                handler.postDelayed(appsTick, APPS_TICK_MS)
            } else {
                focused = null
                ShownApps.windows(emptyList(), emptyList())
            }
        }
        isStreaming = on
        if (on && wifiLocks.isEmpty()) {
            val wifi = applicationContext.getSystemService(WifiManager::class.java) ?: return
            val locks = mutableListOf<WifiManager.WifiLock>()
            @Suppress("DEPRECATION")
            for (mode in listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF)) {
                try {
                    val lock = wifi.createWifiLock(mode, "KiteOS:streaming")
                    lock.setReferenceCounted(false)
                    lock.acquire()
                    locks.add(lock)
                } catch (e: RuntimeException) {}
            }
            wifiLocks = locks
        } else if (!on && wifiLocks.isNotEmpty()) {
            for (lock in wifiLocks) {
                try { if (lock.isHeld) lock.release() } catch (e: RuntimeException) {}
            }
            wifiLocks = emptyList()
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
        const val SWIPE_MS = 180L
        const val SWIPE_EVERY_MS = 300L
        /** Focus moving, a window opening or closing, scrolling (the next
         * video): ShownApps is looked at again. */
        const val APPS_EVENTS = AccessibilityEvent.TYPE_VIEW_FOCUSED or
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_SCROLLED
        /** After a change: looked at once it settles, then twice more. */
        val APPS_LOOKS_MS = listOf(150L, 1000L, 3000L)
        /** While apps are shown on the computer: looked at this often too. */
        const val APPS_TICK_MS = 2000L
        /** The window in front (FOCUS): looked at this often while it stays there. */
        const val FOCUS_TICK_MS = 1000L
        const val VIDEO_NODES = 600
        /** DUMP: at most this many nodes. */
        const val DUMP_NODES = 1500
        /** A snap pager covers at least this share (%) of the window. */
        const val PAGER_SHARE = 60L
        /** A video element counts from this share (%) of the window up (smaller: thumbnails). */
        const val VIDEO_SHARE = 5L
        val VIDEO_CLASSES = setOf("android.view.SurfaceView", "android.view.TextureView", "android.widget.VideoView")
        const val KEY_META = KeyEvent.META_SHIFT_ON or KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON

        @Volatile var running = false
        @Volatile var mirroring = false
        @Volatile private var instance: KiteService? = null

        /** The events stream opened (Events.open): ShownApps is looked at. */
        fun appsAsked() {
            instance?.let { s -> s.handler.post { s.checkAppsSoon() } }
        }

        /** CommandReceiver DUMP: the accessibility tree of PKG's window on the computer (or of every window
         * shown there), as the companion sees it: class, id, text, actions, ranges, bounds. For working out
         * which play / pause and seek elements an app's player offers; read with adb only (DUMP permission). */
        fun dump(pkg: String): String {
            val s = instance ?: return "no accessibility service"
            val all = try { s.windowsOnAllDisplays } catch (e: RuntimeException) { return "no windows: $e" }
            val out = StringBuilder()
            for (i in 0 until all.size()) {
                if (all.keyAt(i) == android.view.Display.DEFAULT_DISPLAY) continue
                for (w in all.valueAt(i)) {
                    val root = try { w.root } catch (e: RuntimeException) { null } ?: continue
                    if (pkg.isNotEmpty() && root.packageName?.toString() != pkg) continue
                    out.append("== display ${all.keyAt(i)} ${root.packageName} type ${w.type} focused ${w.isFocused}\n")
                    dumpNode(root, 0, out, intArrayOf(0))
                }
            }
            return if (out.isEmpty()) "nothing shown for '$pkg'" else out.toString()
        }

        private fun dumpNode(n: AccessibilityNodeInfo, depth: Int, out: StringBuilder, count: IntArray) {
            if (count[0]++ >= DUMP_NODES) return
            val b = android.graphics.Rect()
            n.getBoundsInScreen(b)
            fun short(c: CharSequence?) = c?.toString()?.replace('\n', ' ')?.take(50)
            out.append("  ".repeat(depth)).append(n.className?.toString()?.substringAfterLast('.') ?: "?")
            n.viewIdResourceName?.let { out.append(" #").append(it.substringAfter(":id/")) }
            short(n.text)?.let { out.append(" text='").append(it).append('\'') }
            short(n.contentDescription)?.let { out.append(" desc='").append(it).append('\'') }
            short(n.stateDescription)?.let { out.append(" state='").append(it).append('\'') }
            n.rangeInfo?.let { out.append(" range=${it.type}:${it.min}..${it.max}@${it.current}") }
            n.collectionInfo?.let { out.append(" coll=${it.rowCount}x${it.columnCount}") }
            if (n.isClickable) out.append(" click")
            if (n.isScrollable) out.append(" scroll")
            if (!n.isVisibleToUser) out.append(" hidden")
            val acts = n.actionList.map { it.label?.toString() ?: actionName(it.id) }
                .filter { it !in setOf("focus", "clearFocus", "select", "clearSelection", "a11yFocus", "clearA11yFocus") }
            if (acts.isNotEmpty()) out.append(" [").append(acts.joinToString(",")).append(']')
            out.append(" ").append(b.toShortString()).append('\n')
            for (c in 0 until n.childCount) {
                val child = try { n.getChild(c) } catch (e: RuntimeException) { null } ?: continue
                dumpNode(child, depth + 1, out, count)
            }
        }

        private fun actionName(id: Int): String = when (id) {
            AccessibilityNodeInfo.ACTION_FOCUS -> "focus"
            AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> "clearFocus"
            AccessibilityNodeInfo.ACTION_SELECT -> "select"
            AccessibilityNodeInfo.ACTION_CLEAR_SELECTION -> "clearSelection"
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> "a11yFocus"
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> "clearA11yFocus"
            AccessibilityNodeInfo.ACTION_CLICK -> "click"
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> "longClick"
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> "scrollFwd"
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> "scrollBack"
            android.R.id.accessibilityActionSetProgress -> "setProgress"
            android.R.id.accessibilityActionScrollDown -> "scrollDown"
            android.R.id.accessibilityActionScrollUp -> "scrollUp"
            android.R.id.accessibilityActionPageDown -> "pageDown"
            android.R.id.accessibilityActionPageUp -> "pageUp"
            android.R.id.accessibilityActionShowOnScreen -> "showOnScreen"
            else -> "0x" + Integer.toHexString(id)
        }

        /** CommandReceiver FOCUS: the app whose window is in front on the computer ("" none). */
        fun focus(pkg: String) {
            instance?.let { s -> s.handler.post { s.focusOn(pkg) } }
        }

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

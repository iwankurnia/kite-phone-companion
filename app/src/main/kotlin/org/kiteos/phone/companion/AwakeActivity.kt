package org.kiteos.phone.companion

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * Keeps the phone awake while its apps are open on a KiteOS computer.
 *
 * Android switches every display off when the phone sleeps, so the apps'
 * windows on the computer would go black; a locked phone sleeps about ten
 * seconds after it is woken, whatever its screen timeout says. This plain
 * black screen asks Android to keep the screen on (FLAG_KEEP_SCREEN_ON) and
 * may show over the lock screen. It unlocks nothing: Back, Home or the power
 * button take it away and the lock screen is there as before.
 *
 * Only adb's shell can open it or talk to it (DUMP, which no ordinary app
 * holds). KiteOS opens it when the first window opens, renews it with the
 * RENEW broadcast while windows stay open, and closes it with the STOP
 * broadcast when the last one closes. If KiteOS goes away without saying so
 * (crash, cable pulled, Wi-Fi gone) it closes itself when the time it was
 * given (`--ei for <seconds>`, 5 minutes by default) runs out. Renewing and
 * stopping are broadcasts, so they never bring the screen back once it has
 * been closed.
 *
 * Direct-boot aware: it uses no storage, and a phone restarted but not yet
 * unlocked can still be kept awake.
 *
 * With auto-connect on (the KiteOS tile), KiteOS also keeps it up the whole
 * time the phone is connected, so an idle phone neither sleeps nor locks by
 * itself. Its screen runs at the lowest brightness either way.
 */
class AwakeActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { finish() }
    private var seconds = DEFAULT_SECONDS

    private val renew = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_STOP) {
                finish()
            } else {
                seconds = forOf(intent, seconds)
                arm()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        seconds = forOf(intent, DEFAULT_SECONDS)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // a black screen kept on: as dim as it goes, for the phone's battery
        window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        // Not full screen: the system bars stay (black), so the Back gesture
        // works on the first swipe; a tap anywhere gives the phone back too.
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        setContentView(TextView(this).apply {
            text = getString(R.string.awake_text)
            setTextColor(Color.rgb(200, 200, 200))   // readable at the lowest brightness
            setBackgroundColor(Color.BLACK)
            gravity = Gravity.CENTER
            textSize = 18f
            setPadding(48, 48, 48, 48)
            setOnClickListener { finish() }
        })
        val filter = IntentFilter(ACTION_RENEW).apply { addAction(ACTION_STOP) }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(renew, filter, PERMISSION, null, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(renew, filter, PERMISSION, null)
        }
        arm()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        seconds = forOf(intent, seconds)
        arm()
    }

    override fun onDestroy() {
        handler.removeCallbacks(expire)
        unregisterReceiver(renew)
        super.onDestroy()
    }

    private fun arm() {
        handler.removeCallbacks(expire)
        handler.postDelayed(expire, seconds * 1000L)
    }

    private fun forOf(intent: Intent?, fallback: Int): Int {
        val asked = intent?.getIntExtra("for", fallback) ?: fallback
        return asked.coerceIn(MIN_SECONDS, MAX_SECONDS)
    }

    companion object {
        const val ACTION_RENEW = "org.kiteos.phone.companion.RENEW"
        const val ACTION_STOP = "org.kiteos.phone.companion.STOP"
        const val PERMISSION = "android.permission.DUMP"
        const val DEFAULT_SECONDS = 300
        const val MIN_SECONDS = 30
        const val MAX_SECONDS = 3600
    }
}

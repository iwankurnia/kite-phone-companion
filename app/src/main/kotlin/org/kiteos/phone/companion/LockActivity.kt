package org.kiteos.phone.companion

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.lang.ref.WeakReference

/**
 * The KiteOS lock: what the phone shows instead of sleeping and locking while
 * a KiteOS computer is connected (KiteService opens it after a quiet spell).
 * It keeps the screen on, as dim as it goes, so the computer's windows of
 * phone apps keep working.
 *
 * Not a security lock (owner's choice, 2026-12-07): it only keeps the phone
 * from being used by accident. Back does nothing; touching and holding for a
 * second unlocks it. Android's own lock screen, if the phone was locked
 * before, is still underneath.
 */
class LockActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val unlock = Runnable { finish() }
    private lateinit var hint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        if (Build.VERSION.SDK_INT >= 33) {
            // Back does nothing here (it would be too easy by accident)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_OVERLAY) {}
        }

        val grey = Color.rgb(200, 200, 200)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
        }
        column.addView(TextClock(this).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            setTextColor(grey)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f)
            gravity = Gravity.CENTER
        })
        column.addView(TextClock(this).apply {
            format12Hour = "EEEE d MMMM"
            format24Hour = "EEEE d MMMM"
            setTextColor(grey)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
        })
        column.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_tile)
            setColorFilter(grey)
            val size = dp(56)
            layoutParams = LinearLayout.LayoutParams(size, size).apply { topMargin = dp(48) }
        })
        val name = KiteService.computerName
        column.addView(TextView(this).apply {
            text = if (name.isBlank()) getString(R.string.lock_connected)
                   else getString(R.string.lock_connected_to, name)
            setTextColor(grey)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), 0)
        })
        hint = TextView(this).apply {
            text = getString(R.string.lock_hold)
            setTextColor(grey)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.rgb(90, 90, 90))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(64) }
        }
        column.addView(hint)
        column.setOnTouchListener { _: View, e: MotionEvent ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    hint.setTextColor(Color.WHITE)
                    handler.postDelayed(unlock, HOLD_MS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    hint.setTextColor(grey)
                    handler.removeCallbacks(unlock)
                }
            }
            true
        }
        setContentView(column)
    }

    override fun onResume() {
        super.onResume()
        showing = true
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(unlock)
    }

    override fun onStop() {
        super.onStop()
        // left by Home (Back does nothing): no longer showing, so the next
        // quiet spell brings it back (noHistory in the manifest ends it)
        showing = false
    }

    override fun onDestroy() {
        showing = false
        handler.removeCallbacks(unlock)
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    @Deprecated("Back does nothing on the KiteOS lock")
    @Suppress("MissingSuperCall")
    override fun onBackPressed() {}

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val HOLD_MS = 1000L
        @Volatile var showing = false
        private var current: WeakReference<LockActivity>? = null

        /** The computer went away: the lock has nothing to keep awake. */
        fun close() {
            current?.get()?.finish()
        }
    }
}

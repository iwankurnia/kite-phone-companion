package org.kiteos.phone.companion

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * How to let the KiteOS computer reach this phone: the one screen the
 * companion shows from the phone's app list.
 *
 * KiteOS Phone talks to the phone over Wireless debugging (or USB
 * debugging with a cable). Android 17 switches Wireless debugging on by
 * itself on a network the owner has trusted ("Always allow on this
 * network"); older Android leaves it off after every restart and Wi-Fi
 * change, so this screen walks through turning it on by hand and suggests
 * the Quick Settings tile that makes it one tap. The light at the top says
 * whether Developer options and Wireless debugging are on now; it is read
 * again each time the screen comes back. Nothing here runs in the
 * background or touches the network.
 */
class SetupActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(20)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        column.addView(text(getString(R.string.setup_title), 24f, bold = true))
        status = text("", 16f).apply { setPadding(0, dp(12), 0, dp(4)) }
        column.addView(status)

        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            column.addView(text(getString(R.string.setup_intro_17), 16f))
        } else {
            column.addView(text(getString(R.string.setup_intro_old), 16f))
        }
        column.addView(step(1, R.string.setup_step_developer))
        column.addView(button(R.string.setup_open_about, Settings.ACTION_DEVICE_INFO_SETTINGS))
        column.addView(step(2, R.string.setup_step_wireless))
        column.addView(button(R.string.setup_open_developer, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        column.addView(step(3, R.string.setup_step_pair))
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            column.addView(step(4, R.string.setup_step_trust))
        } else {
            column.addView(step(4, R.string.setup_step_tile))
            column.addView(step(5, R.string.setup_step_again))
        }
        column.addView(text(getString(R.string.setup_usb), 14f).apply {
            setPadding(0, dp(20), 0, 0)
            alpha = 0.7f
        })
        setContentView(ScrollView(this).apply {
            addView(column)
            isFillViewport = true
        })
    }

    override fun onResume() {
        super.onResume()
        showStatus()
    }

    /** Developer options and Wireless debugging as they are now. */
    private fun showStatus() {
        val developer = global(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) == 1
        val wireless = global(ADB_WIFI_ENABLED)
        val now = when {
            !developer -> getString(R.string.setup_status_no_developer)
            wireless == 1 -> getString(R.string.setup_status_on)
            wireless == 0 -> getString(R.string.setup_status_off)
            else -> getString(R.string.setup_status_unknown)   // this Android does not say
        }
        val auto = getString(
            when {
                !AutoConnect.allowed(this) -> R.string.setup_auto_not_yet
                AutoConnect.isOn(this) -> R.string.setup_auto_on
                else -> R.string.setup_auto_off
            }
        )
        status.text = "$now\n$auto"
    }

    /** A Settings.Global number, or null when this Android will not tell an app. */
    private fun global(name: String): Int? = try {
        Settings.Global.getInt(contentResolver, name)
    } catch (e: Settings.SettingNotFoundException) {
        0
    } catch (e: SecurityException) {
        null
    }

    private fun step(number: Int, words: Int): View =
        text("$number.  ${getString(words)}", 16f).apply { setPadding(0, dp(16), 0, dp(4)) }

    private fun button(label: Int, action: String): View = Button(this).apply {
        text = getString(label)
        isAllCaps = false
        setOnClickListener {
            try {
                startActivity(Intent(action))
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    private fun text(words: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = words
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.15f)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        /** Android 17: Wireless debugging comes back by itself on a trusted network. */
        const val ANDROID_17 = 37
        /** Settings.Global.ADB_WIFI_ENABLED (hidden in the SDK, readable by apps). */
        const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    }
}

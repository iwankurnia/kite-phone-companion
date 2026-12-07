package org.kiteos.phone.companion

import android.app.Activity
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * KiteOS Phone on the phone: setup, one step at a time, then "Ready".
 *
 * The KiteOS computer opens this right after pairing (it has just installed
 * the companion and granted it WRITE_SECURE_SETTINGS). Each step shows only
 * until it is done; the screen is read again every time it comes back, so a
 * step done in Android's settings counts at once. When every step is done it
 * shows a check mark, and later the first step that is no longer done.
 */
class SetupActivity : Activity() {

    private class Step(
        val title: Int,
        val text: Int,
        val done: () -> Boolean,
        val action: Int? = null,
        val run: (() -> Unit)? = null,
        val second: Int? = null,
        val runSecond: (() -> Unit)? = null,
    )

    private lateinit var steps: List<Step>
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        steps = listOf(
            Step(R.string.step_welcome_title, R.string.step_welcome_text, { flag(WELCOMED) },
                R.string.step_welcome_button, { setFlag(WELCOMED) }),
            Step(R.string.step_computer_title, R.string.step_computer_text, { AutoConnect.allowed(this) },
                R.string.step_check_again, { show() }),
            Step(R.string.step_access_title, R.string.step_access_text, { KiteService.enabled(this) },
                R.string.step_access_button, { if (!KiteService.enable(this)) open(Settings.ACTION_ACCESSIBILITY_SETTINGS) }),
            Step(R.string.step_battery_title, R.string.step_battery_text, { unrestricted() },
                R.string.step_battery_button, { askUnrestricted() }),
            Step(R.string.step_autostart_title, R.string.step_autostart_text, { flag(AUTOSTART) },
                R.string.step_autostart_button, { openAutoStart() },
                R.string.step_done_button, { setFlag(AUTOSTART) }),
            Step(R.string.step_tile_title, R.string.step_tile_text, { flag(TILE) && AutoConnect.isOn(this) },
                R.string.step_tile_button, { addTile() },
                R.string.step_done_button, { AutoConnect.set(this, true); setFlag(TILE) }),
        )
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
        }
        setContentView(ScrollView(this).apply { addView(root); isFillViewport = true })
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    private fun show() {
        root.removeAllViews()
        root.gravity = Gravity.NO_GRAVITY
        val index = steps.indexOfFirst { !it.done() }
        if (index < 0) showReady() else showStep(index)
    }

    private fun showStep(index: Int) {
        val step = steps[index]
        if (index > 0) {
            root.addView(text(getString(R.string.step_count, index, steps.size - 1), 14f, dim = true))
        }
        root.addView(text(getString(step.title), 26f, bold = true).apply { setPadding(0, dp(8), 0, dp(16)) })
        root.addView(text(getString(step.text), 17f))
        step.action?.let { label ->
            root.addView(button(label, primary = true) { step.run?.invoke(); show() })
        }
        step.second?.let { label ->
            root.addView(button(label, primary = false) { step.runSecond?.invoke(); show() })
        }
    }

    private fun showReady() {
        root.gravity = Gravity.CENTER_HORIZONTAL
        root.addView(TextView(this).apply {
            text = "✓"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(34, 160, 90))
            }
            val size = dp(120)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(48)
            }
        })
        root.addView(text(getString(R.string.ready_title), 26f, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(8))
        })
        val name = KiteService.computerName
        root.addView(text(
            when {
                !KiteService.isConnected() -> getString(R.string.ready_not_connected)
                name.isBlank() -> getString(R.string.lock_connected)
                else -> getString(R.string.lock_connected_to, name)
            }, 17f).apply { gravity = Gravity.CENTER })
        root.addView(text(getString(R.string.ready_text), 15f, dim = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        })
    }

    // ------------------------------------------------------------ the steps
    private fun unrestricted(): Boolean =
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

    private fun askUnrestricted() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: ActivityNotFoundException) {
            open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }
    }

    /** The phone maker's auto-start list where there is one (Infinix and
     * Tecno: Phone Master), else this app's page in Android's settings. */
    private fun openAutoStart() {
        for (component in AUTOSTART_PAGES) {
            try {
                startActivity(Intent().setComponent(ComponentName.unflattenFromString(component)))
                return
            } catch (e: Exception) {
                // not this maker's phone
            }
        }
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: ActivityNotFoundException) {
            open(Settings.ACTION_SETTINGS)
        }
    }

    /** Auto-connect on, and Android's own "add this tile?" question. */
    private fun addTile() {
        AutoConnect.set(this, true)
        if (Build.VERSION.SDK_INT >= 33) {
            val bar = getSystemService(StatusBarManager::class.java)
            bar?.requestAddTileService(
                ComponentName(this, KiteTile::class.java),
                getString(R.string.tile_label),
                Icon.createWithResource(this, R.drawable.ic_tile),
                mainExecutor,
            ) { result ->
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                    result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                ) setFlag(TILE)
                show()
            }
        }
    }

    private fun open(action: String) {
        try {
            startActivity(Intent(action))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    // ------------------------------------------------------------- helpers
    private fun prefs() = getSharedPreferences("setup", Context.MODE_PRIVATE)
    private fun flag(name: String) = prefs().getBoolean(name, false)
    private fun setFlag(name: String) = prefs().edit().putBoolean(name, true).apply()

    private fun text(words: String, size: Float, bold: Boolean = false, dim: Boolean = false) =
        TextView(this).apply {
            text = words
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            if (dim) alpha = 0.7f
            setLineSpacing(0f, 1.2f)
        }

    private fun button(label: Int, primary: Boolean, click: () -> Unit): View = Button(this).apply {
        text = getString(label)
        isAllCaps = false
        if (!primary) alpha = 0.8f
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(if (primary) 32 else 8) }
        setOnClickListener { click() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val WELCOMED = "welcomed"
        const val AUTOSTART = "autostart"
        const val TILE = "tile"
        private val AUTOSTART_PAGES = listOf(
            "com.transsion.phonemaster/com.cyin.himgr.autostart.AutoStartActivity",
            "com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity",
            "com.coloros.safecenter/com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.vivo.permissionmanager/com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        )
    }
}

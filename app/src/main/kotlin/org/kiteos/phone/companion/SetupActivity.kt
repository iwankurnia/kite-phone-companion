package org.kiteos.phone.companion

import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.kiteos.phone.companion.ui.Kite
import org.kiteos.phone.companion.ui.KiteTheme

/**
 * KiteOS Phone on the phone: setup, one step at a time, then "Ready".
 *
 * The KiteOS computer opens this right after pairing (it has just installed
 * the companion and granted it WRITE_SECURE_SETTINGS). Each step shows only
 * until it is done; everything is read again whenever the screen comes back,
 * so a step done in Android's settings counts at once. When all are done it
 * shows a check mark and the list; later, the first step that is no longer
 * done comes back.
 */
class SetupActivity : ComponentActivity() {

    private class Step(
        val icon: ImageVector?,          // null: the KiteOS kite
        val title: Int,
        val text: Int,
        val check: Int,
        val done: () -> Boolean,
        val action: Int,
        val run: () -> Unit,
        val second: Int? = null,
        val runSecond: (() -> Unit)? = null,
    )

    private var tick by mutableIntStateOf(0)
    private lateinit var steps: List<Step>

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        steps = listOf(
            Step(null, R.string.step_welcome_title, R.string.step_welcome_text, R.string.check_welcome,
                { flag(WELCOMED) }, R.string.step_welcome_button, { setFlag(WELCOMED) }),
            Step(Icons.Rounded.Laptop, R.string.step_computer_title, R.string.step_computer_text,
                R.string.check_computer, { AutoConnect.allowed(this) }, R.string.step_check_again, {}),
            Step(Icons.Rounded.TouchApp, R.string.step_access_title, R.string.step_access_text,
                R.string.check_access, { KiteService.enabled(this) }, R.string.step_access_button,
                { if (!KiteService.enable(this)) open(Settings.ACTION_ACCESSIBILITY_SETTINGS) }),
            Step(Icons.Rounded.BatteryChargingFull, R.string.step_battery_title, R.string.step_battery_text,
                R.string.check_battery, { unrestricted() }, R.string.step_battery_button, { askUnrestricted() }),
            Step(Icons.Rounded.RocketLaunch, R.string.step_autostart_title, R.string.step_autostart_text,
                R.string.check_autostart, { flag(AUTOSTART) }, R.string.step_autostart_button, { openAutoStart() },
                R.string.step_done_button, { setFlag(AUTOSTART) }),
            Step(Icons.Rounded.Wifi, R.string.step_tile_title, R.string.step_tile_text,
                R.string.check_tile, { flag(TILE) && AutoConnect.isOn(this) }, R.string.step_tile_button, { addTile() },
                R.string.step_done_button, { AutoConnect.set(this, true); setFlag(TILE) }),
        )
        setContent {
            KiteTheme {
                // reading tick: every change (back from Android's settings, a
                // button) works the steps out again
                val index = tick.let { steps.indexOfFirst { step -> !step.done() } }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AnimatedContent(
                        targetState = index,
                        transitionSpec = {
                            (slideInHorizontally { it / 3 } + fadeIn()) togetherWith
                                (slideOutHorizontally { -it / 3 } + fadeOut())
                        },
                        label = "step",
                    ) { shown ->
                        if (shown < 0) Ready() else StepPage(shown)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tick++
    }

    // ------------------------------------------------------------- screens
    @Composable
    private fun Page(
        top: @Composable () -> Unit = {},
        content: @Composable () -> Unit,
        bottom: @Composable () -> Unit,
    ) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            top()
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) { content() }
            bottom()
            Spacer(Modifier.height(20.dp))
        }
    }

    @Composable
    private fun Header(index: Int) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_companion), null, Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.setup_label), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Dots(index, steps.size)
        }
    }

    @Composable
    private fun Dots(index: Int, count: Int) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (i in 0 until count) {
                val width by animateDpAsState(if (i == index) 22.dp else 8.dp, label = "dot")
                Box(
                    Modifier.height(8.dp).width(width).clip(CircleShape).background(
                        if (i <= index) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant
                    )
                )
            }
        }
    }

    @Composable
    private fun Hero(icon: ImageVector?, colour: Color? = null, iconScale: Float = 1f) {
        if (icon == null) {
            // the kite: its icon is a white circle already
            Image(painterResource(R.drawable.ic_companion), null, Modifier.size(184.dp))
            return
        }
        val bg = colour ?: MaterialTheme.colorScheme.primaryContainer
        Box(Modifier.size(168.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
            run {
                Icon(icon, null, Modifier.size(84.dp).scale(iconScale),
                    tint = if (colour != null) Color.White else MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }

    @Composable
    private fun StepPage(index: Int) {
        val step = steps[index]
        Page(
            top = { Header(index) },
            content = {
                Hero(step.icon)
                Spacer(Modifier.height(40.dp))
                Text(stringResource(step.title), style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(step.text), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            },
            bottom = {
                Button(
                    onClick = { step.run(); tick++ },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = CircleShape,
                ) { Text(stringResource(step.action), style = MaterialTheme.typography.titleMedium) }
                step.second?.let { label ->
                    TextButton(
                        onClick = { step.runSecond?.invoke(); tick++ },
                        modifier = Modifier.fillMaxWidth().height(52.dp).padding(top = 4.dp),
                        shape = CircleShape,
                    ) { Text(stringResource(label), style = MaterialTheme.typography.titleMedium) }
                }
            },
        )
    }

    @Composable
    private fun Ready() {
        val pop = remember { Animatable(0.4f) }
        LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy)) }
        // "Connected to ..." follows the computer coming and going: looked at
        // again every 2 s, only while this screen is open
        LaunchedEffect(Unit) {
            while (true) {
                kotlinx.coroutines.delay(2000)
                tick++
            }
        }
        val name = KiteService.computerName
        Page(
            content = {
                Spacer(Modifier.height(32.dp))
                Box(Modifier.scale(pop.value)) { Hero(Icons.Rounded.Check, colour = Kite.Green) }
                Spacer(Modifier.height(32.dp))
                Text(stringResource(R.string.ready_title), style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        !KiteService.isConnected() -> stringResource(R.string.ready_not_connected)
                        name.isBlank() -> stringResource(R.string.lock_connected)
                        else -> stringResource(R.string.lock_connected_to, name)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(28.dp))
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(vertical = 8.dp)) {
                        for (step in steps.drop(1)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(step.icon ?: Icons.Rounded.Check, null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(16.dp))
                                Text(stringResource(step.check), style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f))
                                Icon(Icons.Rounded.Check, null, tint = Kite.Green)
                            }
                        }
                    }
                }
            },
            bottom = {
                Text(stringResource(R.string.ready_text), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            },
        )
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
            getSystemService(StatusBarManager::class.java)?.requestAddTileService(
                ComponentName(this, KiteTile::class.java),
                getString(R.string.tile_label),
                Icon.createWithResource(this, R.drawable.ic_tile),
                mainExecutor,
            ) { result ->
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                    result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                ) setFlag(TILE)
                tick++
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

    private fun prefs() = getSharedPreferences("setup", Context.MODE_PRIVATE)
    private fun flag(name: String) = prefs().getBoolean(name, false)
    private fun setFlag(name: String) = prefs().edit().putBoolean(name, true).apply()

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

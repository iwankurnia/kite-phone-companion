package org.kiteos.phone.companion

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import kotlin.random.Random
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The KiteOS lock: what the phone shows instead of sleeping and locking while
 * a KiteOS computer is connected (KiteService opens it after a quiet spell).
 * It keeps the screen on, as dim as it goes, so the computer's windows of
 * phone apps keep working.
 *
 * Not a security lock (owner's choice, 2026-12-07): it keeps the phone from
 * being used by accident. It is black until tapped (no AMOLED burn-in,
 * owner 2026-12-08); a tap shows it for a few seconds. Back does nothing;
 * touching and holding the pill for a second unlocks it (it fills while
 * held). Android's own lock screen, if the phone was locked before, is still
 * underneath.
 */
class LockActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        setContent {
            BackHandler(enabled = true) {}            // Back does nothing here
            Lock(onUnlock = { finish() }, onShown = { bars(it) })
        }
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    private var barsShown = true

    /** The status bar and navigation handle are there while the lock shows
     * (owner, 2026-12-08) and hidden while it is black, so the whole panel
     * is dark then (their icons would burn in). The camera cutout is used
     * too. A swipe from an edge shows them for a moment. */
    private fun bars(show: Boolean) {
        barsShown = show
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (show) show(WindowInsetsCompat.Type.systemBars())
            else hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) bars(barsShown)
    }

    override fun onResume() {
        super.onResume()
        showing = true
    }

    override fun onStop() {
        super.onStop()
        // left by Home: no longer showing, so the next quiet spell brings it
        // back (noHistory in the manifest ends it)
        showing = false
    }

    override fun onDestroy() {
        showing = false
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    companion object {
        const val HOLD_MS = 1000
        @Volatile var showing = false
        private var current: WeakReference<LockActivity>? = null

        /** The computer went away: the lock has nothing to keep awake. */
        fun close() {
            current?.get()?.finish()
        }
    }
}

private val Soft = Color(0xFFE6E6EA)
private const val SHOW_MS = 8000L
private const val SHIFT_PX = 24

/**
 * Shown when it appears, then black: on an AMOLED screen black pixels are
 * off, so nothing burns in and it costs next to nothing. A tap shows the
 * clock, the kite and the unlock pill again for SHOW_MS (each tap starts it
 * again), a few pixels off from last time, then it fades back to black.
 */
@Composable
private fun Lock(onUnlock: () -> Unit, onShown: (Boolean) -> Unit) {
    val context = LocalContext.current
    // times shown: it starts shown (owner, 2026-12-08), then fades to black; each tap shows it again
    var shows by remember { mutableIntStateOf(1) }
    var visible by remember { mutableStateOf(false) }
    val shift = remember(shows) {
        if (shows == 0) IntOffset.Zero
        else IntOffset(Random.nextInt(-SHIFT_PX, SHIFT_PX + 1), Random.nextInt(-SHIFT_PX, SHIFT_PX + 1))
    }
    LaunchedEffect(shows) {
        if (shows > 0) {
            visible = true
            delay(SHOW_MS)
            visible = false
        }
    }
    LaunchedEffect(visible) { onShown(visible) }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { detectTapGestures(onTap = { shows++ }) }
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        AnimatedVisibility(visible, enter = fadeIn(tween(250)), exit = fadeOut(tween(600)),
            modifier = Modifier.fillMaxSize().offset { shift }) {
            // the clock moves on at each new minute, and only while shown
            val now by produceState(System.currentTimeMillis()) {
                while (true) {
                    value = System.currentTimeMillis()
                    delay(60_000 - value % 60_000)
                }
            }
            val time = DateFormat.getTimeFormat(context).format(Date(now))
            val date = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(Date(now))
            val name = KiteService.computerName
            Box(Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 96.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(time, color = Soft, style = TextStyle(fontSize = 84.sp, fontWeight = FontWeight.Light))
                    Text(date, color = Soft.copy(alpha = 0.75f), style = TextStyle(fontSize = 18.sp))
                }
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        painterResource(R.drawable.ic_tile), null, Modifier.size(64.dp),
                        colorFilter = ColorFilter.tint(Soft.copy(alpha = 0.8f)),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (name.isBlank()) stringResource(R.string.lock_connected)
                        else stringResource(R.string.lock_connected_to, name),
                        color = Soft.copy(alpha = 0.75f), style = TextStyle(fontSize = 16.sp),
                    )
                }
                HoldToUnlock(
                    onUnlock = onUnlock,
                    onHolding = { shows++ },        // holding keeps it shown
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp)
                        .fillMaxWidth(0.78f).height(64.dp),
                )
            }
        }
    }
}

@Composable
private fun HoldToUnlock(onUnlock: () -> Unit, onHolding: () -> Unit, modifier: Modifier) {
    val fill = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(
        modifier
            .clip(CircleShape)
            .border(1.dp, Soft.copy(alpha = 0.35f), CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    onHolding()
                    val filling = scope.launch {
                        fill.animateTo(1f, tween(LockActivity.HOLD_MS, easing = LinearEasing))
                        onUnlock()
                    }
                    tryAwaitRelease()
                    if (fill.value < 1f) {
                        filling.cancel()
                        scope.launch { fill.animateTo(0f, tween(200)) }
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(fill.value)
                .background(Soft.copy(alpha = 0.22f))
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Icon(Icons.Rounded.LockOpen, null, tint = Soft, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.lock_hold), color = Soft, style = TextStyle(fontSize = 16.sp))
        }
    }
}

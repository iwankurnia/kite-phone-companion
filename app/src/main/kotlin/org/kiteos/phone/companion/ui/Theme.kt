package org.kiteos.phone.companion.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** The KiteOS kite's colours (artwork/logo.svg in kite-os). */
object Kite {
    val Sky = Color(0xFF38BDF8)
    val Indigo = Color(0xFF6366F1)
    val Violet = Color(0xFF8B5CF6)
    val Pink = Color(0xFFEC4899)
    val Green = Color(0xFF22A05A)
}

/** The phone's own colours (Material You) where it has them, else the kite's indigo. */
@Composable
fun KiteTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colours = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Kite.Indigo, secondary = Kite.Violet, tertiary = Kite.Sky)
        else -> lightColorScheme(primary = Kite.Indigo, secondary = Kite.Violet, tertiary = Kite.Sky)
    }
    MaterialTheme(colorScheme = colours, content = content)
}

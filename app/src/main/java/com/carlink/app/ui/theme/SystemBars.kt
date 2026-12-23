package com.carlink.app.ui.theme

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/**
 * Status and navigation bar icons that read on CarLink's theme. Android picks them from its own
 * day/night mode, which differs with a fixed Appearance or the stereo's headlight signal. Call inside [CarLinkTheme].
 */
@Composable
fun ComponentActivity.SystemBarsFollowTheme() {
    val dark = LocalCarLinkColors.current === CarLinkDark.ext
    DisposableEffect(dark) {
        enableEdgeToEdge(
            SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
        )
        onDispose {}
    }
}

/** enableEdgeToEdge's own navigation bar scrims (used before Android 10). */
private val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

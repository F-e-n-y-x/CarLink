package com.carlink.app.ui.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.carlink.app.R
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.UiProfile

/*
 * Concept E "Flow Pro" tokens (design board /DATA/carlink-ui-concepts/concepts/E/build.py), used by
 * Home only for now; Settings, Setup and Diagnostics keep the Graphite and Ion theme until they move.
 * On the car canvas (810 dp short side) the board's pixels are dp.
 */

/** Geist (SIL OFL 1.1, assets/licenses/Geist-OFL.txt), Light/Regular/Medium, subset to the characters CarLink uses. */
internal val Geist = FontFamily(
    Font(R.font.carlink_geist_light, FontWeight.Light),
    Font(R.font.carlink_geist_regular, FontWeight.Normal),
    Font(R.font.carlink_geist_medium, FontWeight.Medium),
)

@Immutable
internal data class FlowColors(
    val bg: Color, val panel: Color, val hi: Color, val line: Color, val fg: Color, val dim: Color, val faint: Color,
    val acc: Color, val accText: Color, val onAcc: Color, val dock: Color, val ok: Color, val warn: Color, val err: Color,
    val dark: Boolean,
)

private val FlowDark = FlowColors(
    bg = Color(0xFF0D0D0E), panel = Color(0xFF161618), hi = Color(0xFF202023), line = Color(0xFF2A2A2D),
    fg = Color(0xFFF2F2F0), dim = Color(0xFF9C9C97), faint = Color(0xFF66665F), acc = Color(0xFF3E6AE1),
    accText = Color(0xFF7C9BFF), onAcc = Color.White, dock = Color(0xFF08080A), ok = Color(0xFF5CC98A),
    warn = Color(0xFFE9B44C), err = Color(0xFFEF6461), dark = true,
)

private val FlowLight = FlowColors(
    bg = Color(0xFFF4F4F2), panel = Color(0xFFFFFFFF), hi = Color(0xFFECECE9), line = Color(0xFFDCDCD8),
    fg = Color(0xFF121213), dim = Color(0xFF5E5E5A), faint = Color(0xFF8F8F8A), acc = Color(0xFF2F5BD3),
    accText = Color(0xFF2F5BD3), onAcc = Color.White, dock = Color(0xFFEAEAE7), ok = Color(0xFF1E7A3C),
    warn = Color(0xFF8A5A00), err = Color(0xFFB42318), dark = false,
)

/** Follows CarLink's theme (the car's or the system's day/night). */
internal val flowColors: FlowColors
    @Composable get() = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) FlowDark else FlowLight

/** Sizes: the board's on the car canvas; about 0.6× of them on phones and tablets (Material scale). */
@Immutable
internal data class FlowSizes(
    val strip: Dp, val dock: Dp, val margin: Dp, val endMargin: Dp, val panelWidth: Dp, val columnGap: Dp,
    val button: Dp, val buttonMin: Dp, val buttonPad: Dp, val radius: Dp, val panelRadius: Dp, val row: Dp,
    val stepRow: Dp, val kvRow: Dp, val icon: Dp, val glyph: Dp, val qr: Dp, val line: Dp, val dot: Dp,
    val title: TextUnit, val body: TextUnit, val label: TextUnit, val value: TextUnit, val heading: TextUnit,
    val gap: Dp, val focusGap: Dp,
)

private val CarSizes = FlowSizes(
    strip = 72.dp, dock = 112.dp, margin = 56.dp, endMargin = 40.dp, panelWidth = 500.dp, columnGap = 48.dp,
    button = 96.dp, buttonMin = 240.dp, buttonPad = 44.dp, radius = 14.dp, panelRadius = 22.dp, row = 92.dp,
    stepRow = 80.dp, kvRow = 64.dp, icon = 28.dp, glyph = 24.dp, qr = 176.dp, line = 110.dp, dot = 16.dp,
    title = 60.sp, body = 28.sp, label = 24.sp, value = 26.sp, heading = 30.sp, gap = 20.dp, focusGap = 5.dp,
)

private val HandheldSizes = FlowSizes(
    strip = 52.dp, dock = 72.dp, margin = 24.dp, endMargin = 20.dp, panelWidth = 330.dp, columnGap = 28.dp,
    button = 56.dp, buttonMin = 140.dp, buttonPad = 26.dp, radius = 10.dp, panelRadius = 16.dp, row = 60.dp,
    stepRow = 52.dp, kvRow = 44.dp, icon = 20.dp, glyph = 18.dp, qr = 120.dp, line = 72.dp, dot = 11.dp,
    title = 36.sp, body = 17.sp, label = 14.sp, value = 15.sp, heading = 19.sp, gap = 12.dp, focusGap = 3.dp,
)

internal val flowSizes: FlowSizes
    @Composable get() = if (CarLinkTokens.profile == UiProfile.CAR) CarSizes else HandheldSizes

internal fun flowText(size: TextUnit, weight: FontWeight = FontWeight.Normal, line: Float = 1.3f, tracking: TextUnit = 0.sp) =
    TextStyle(
        fontFamily = Geist, fontWeight = weight, fontSize = size, lineHeight = size * line, letterSpacing = tracking,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )

/** The hero's one question: Geist Light, tight tracking (board: 60 px / 300, -0.02 em). */
internal fun flowTitle(size: TextUnit) = flowText(size, FontWeight.Light, 1.08f, (-0.02).em)

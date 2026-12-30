package com.carlink.app.ui.flow

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.carlink.app.ui.components.focusRing
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.CarLinkExtColors
import com.carlink.app.ui.theme.LocalCarLinkColors

/*
 * Concept E building blocks shared by Home, Settings, Setup, Diagnostics and About, and the scope
 * that puts the older Graphite components (GlassCard, IonButton, Material switches and dialogs)
 * into E's colours and type while those screens move over. The floating switcher uses them too; the
 * projection waiting view is outside it.
 */

/** True inside [FlowMaterial]: the Graphite components draw flat, in E's colours. */
internal val LocalFlow = staticCompositionLocalOf { false }

/** Material's colours, CarLink's extra colours and the type in Concept E for [content]. Nesting is free. */
@Composable
internal fun FlowMaterial(content: @Composable () -> Unit) {
    if (LocalFlow.current) return content()
    val c = flowColors
    val s = flowSizes
    val scheme = if (c.dark) darkColorScheme(
        primary = c.acc, onPrimary = c.onAcc, primaryContainer = c.hi, onPrimaryContainer = c.fg,
        secondary = c.dim, onSecondary = c.bg, secondaryContainer = c.hi, onSecondaryContainer = c.fg,
        tertiary = c.ok, background = c.bg, onBackground = c.fg, surface = c.bg, onSurface = c.fg,
        surfaceVariant = c.hi, onSurfaceVariant = c.dim, surfaceContainerLowest = c.dock, surfaceContainerLow = c.panel,
        surfaceContainer = c.panel, surfaceContainerHigh = c.hi, surfaceContainerHighest = c.hi, surfaceBright = c.hi,
        surfaceDim = c.bg, outline = c.faint, outlineVariant = c.line, error = c.err, onError = Color.White,
        inverseSurface = c.fg, inverseOnSurface = c.bg, scrim = Color.Black,
    ) else lightColorScheme(
        primary = c.acc, onPrimary = c.onAcc, primaryContainer = c.hi, onPrimaryContainer = c.fg,
        secondary = c.dim, onSecondary = c.panel, secondaryContainer = c.hi, onSecondaryContainer = c.fg,
        tertiary = c.ok, background = c.bg, onBackground = c.fg, surface = c.bg, onSurface = c.fg,
        surfaceVariant = c.hi, onSurfaceVariant = c.dim, surfaceContainerLowest = c.panel, surfaceContainerLow = c.panel,
        surfaceContainer = c.panel, surfaceContainerHigh = c.hi, surfaceContainerHighest = c.hi, surfaceBright = c.panel,
        surfaceDim = c.hi, outline = c.faint, outlineVariant = c.line, error = c.err, onError = Color.White,
        inverseSurface = c.fg, inverseOnSurface = c.bg, scrim = Color.Black,
    )
    val ext = LocalCarLinkColors.current.copy(
        onSurfaceTertiary = c.dim, success = c.ok, warning = c.warn, engineCarPlay = c.fg, engineAndroidAuto = c.accText,
        atmosphereLight = c.bg, atmosphereFill = c.bg, glassFill = c.panel, glassFillPressed = c.hi,
        // Dark panels need no edge; on the light canvas a hairline seats the white panel.
        glassStrokeTop = if (c.dark) Color.Transparent else c.line, glassStrokeBottom = if (c.dark) Color.Transparent else c.line,
        hairline = c.line,
    )
    val type = MaterialTheme.typography
    CompositionLocalProvider(LocalFlow provides true, LocalCarLinkColors provides ext) {
        MaterialTheme(
            colorScheme = scheme,
            typography = type.geist(),
            shapes = Shapes(
                extraSmall = RoundedCornerShape(s.radius * 0.6f), small = RoundedCornerShape(s.radius),
                medium = RoundedCornerShape(s.radius), large = RoundedCornerShape(s.panelRadius),
                extraLarge = RoundedCornerShape(s.panelRadius),
            ),
            content = content,
        )
    }
}

/** CarLink's type scale in Geist: headlines and titles lighter, as on the board. */
private fun Typography.geist(): Typography {
    fun TextStyle.g(weight: FontWeight) = copy(fontFamily = Geist, fontWeight = weight, letterSpacing = letterSpacing * 0.5f)
    return copy(
        displayLarge = displayLarge.g(FontWeight.Light), displayMedium = displayMedium.g(FontWeight.Light),
        displaySmall = displaySmall.g(FontWeight.Light), headlineLarge = headlineLarge.g(FontWeight.Normal),
        headlineMedium = headlineMedium.g(FontWeight.Normal), headlineSmall = headlineSmall.g(FontWeight.Normal),
        titleLarge = titleLarge.g(FontWeight.Normal), titleMedium = titleMedium.g(FontWeight.Normal),
        titleSmall = titleSmall.g(FontWeight.Medium), bodyLarge = bodyLarge.g(FontWeight.Normal),
        bodyMedium = bodyMedium.g(FontWeight.Normal), bodySmall = bodySmall.g(FontWeight.Normal),
        labelLarge = labelLarge.g(FontWeight.Medium), labelMedium = labelMedium.g(FontWeight.Medium),
        labelSmall = labelSmall.g(FontWeight.Medium).copy(letterSpacing = labelSmall.letterSpacing * 0f),
    )
}

/** The ring the board draws on the focused element: 4 dp in the ink colour, with a gap. */
@Composable
internal fun Modifier.flowFocus(shape: Shape = RoundedCornerShape(flowSizes.radius)) =
    focusRing(shape, color = flowColors.fg, gap = flowSizes.focusGap)

internal enum class ButtonStyle { SOLID, OUTLINE, GHOST }

/** E's button: solid blue for the one next step, a grey fill for the quiet one. [compact] drops the hero's minimum width; [sidePadding] narrows it for two in a panel. Not [enabled]: grey and no tap. */
@Composable
internal fun FlowButton(text: String, style: ButtonStyle, onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false,
                        sidePadding: Dp = Dp.Unspecified, enabled: Boolean = true) {
    val c = flowColors
    val s = flowSizes
    val shape = RoundedCornerShape(s.radius)
    Box(
        modifier
            .flowFocus(shape)
            .heightIn(min = if (compact) s.button * 0.8f else s.button)
            .widthIn(min = when {
                compact -> s.buttonMin * 0.6f
                style == ButtonStyle.GHOST -> s.buttonMin
                else -> s.buttonMin * 1.25f
            })
            .then(when (style) {
                ButtonStyle.SOLID -> Modifier.background(if (enabled) c.acc else c.line, shape)
                ButtonStyle.OUTLINE -> Modifier.border(1.5.dp, c.fg, shape)
                ButtonStyle.GHOST -> Modifier.background(c.hi, shape)
            })
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (sidePadding != Dp.Unspecified) sidePadding else if (compact) s.buttonPad * 0.7f else s.buttonPad, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = flowText(s.body, FontWeight.Medium), color = if (!enabled) c.dim else if (style == ButtonStyle.SOLID) c.onAcc else c.fg,
            textAlign = TextAlign.Center)
    }
}

/** E's switch: a blue track with a white knob when on, a hairline track when off. */
@Composable
internal fun FlowSwitch(on: Boolean, enabled: Boolean = true) {
    val c = flowColors
    val track = flowSizes.button * 0.75f
    val h = track * 0.555f
    Box(Modifier.size(track, h).background(if (on && enabled) c.acc else c.line, CircleShape)) {
        val knob = h - 10.dp
        Box(Modifier.offset(x = if (on) track - knob - 5.dp else 5.dp, y = 5.dp).size(knob)
            .background(if (on && enabled) Color.White else c.dim, CircleShape))
    }
}

@Composable
internal fun Hairline(start: Dp = 0.dp) {
    Box(Modifier.fillMaxWidth().padding(start = start).height(1.dp).background(flowColors.line))
}

/**
 * E's segmented control for an exclusive choice: one row of options on a raised track, the chosen
 * one lit. Each option is its own focus stop, so the wheel moves through them and on to what is
 * beside the row; one tap or Enter chooses.
 */
@Composable
internal fun <T> FlowSegmented(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, modifier: Modifier = Modifier,
                               enabled: Boolean = true, wrapBelow: Dp = Dp.Unspecified, optionHeight: Dp = Dp.Unspecified) {
    val c = flowColors
    val s = flowSizes
    val outer = RoundedCornerShape(s.radius)
    val inner = RoundedCornerShape(s.radius * 0.7f)
    // Too narrow for every option side by side (a ⅓ split, a phone): two rows, no word cut.
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // [wrapBelow]: the narrowest option before the row wraps (0 dp: never, for short labels such as Off · 1 · 2 · 3).
        // The widest label in its selected (Medium) weight plus the option's padding, so a selected
        // "Two-wheeler" never breaks mid-word.
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val widest = options.maxOfOrNull { (_, label) ->
            with(density) { measurer.measure(label, flowText(s.label, FontWeight.Medium)).size.width.toDp() }
        }?.plus(12.dp) ?: 0.dp
        val narrowest = if (wrapBelow == Dp.Unspecified) maxOf(s.buttonMin * 0.62f, widest) else wrapBelow
        // Each option gets its share after the 4 dp edge padding; 2 dp slack for rounding.
        val perRow = if (options.size > 2 && (maxWidth - 8.dp) / options.size < narrowest + 2.dp) (options.size + 1) / 2 else options.size
        Column(Modifier.fillMaxWidth().background(c.hi, outer).padding(4.dp).focusGroup()) {
            options.chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { (value, label) ->
                        val on = value == selected
                        Box(
                            Modifier.weight(1f).heightIn(min = if (optionHeight == Dp.Unspecified) CarLinkTokens.dimens.minTouch else optionHeight)
                                .flowFocus(inner)
                                .then(if (on) Modifier.background(if (c.dark) c.fg else c.panel, inner)
                                    .then(if (c.dark) Modifier else Modifier.border(1.dp, c.line, inner)) else Modifier)
                                .selectable(on, enabled = enabled, role = Role.RadioButton) { onSelect(value) }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(label, style = flowText(s.label, if (on) FontWeight.Medium else FontWeight.Normal),
                                color = when {
                                    !enabled -> c.faint
                                    on -> if (c.dark) c.bg else c.fg
                                    else -> c.dim
                                }, textAlign = TextAlign.Center, maxLines = 2)
                        }
                    }
                    repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

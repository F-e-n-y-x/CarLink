package com.carlink.app.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.focusRing
import com.carlink.app.ui.flow.FlowSegmented
import com.carlink.app.ui.flow.FlowSwitch
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowFocus
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.core.Engine

/*
 * Settings building blocks in Concept E (concepts/E/build.py `srow`): flat rows on the ground,
 * hairlines between them, a quiet group label, the value in grey on the right and E's switch.
 * About, Setup and Diagnostics use the same rows inside a panel ([GlassGroup]).
 */

internal val isCar: Boolean @Composable get() = CarLinkTokens.profile == UiProfile.CAR

/** Horizontal padding inside rows; small, so the focus ring sits just outside the text. */
internal val rowPadding: Dp @Composable get() = if (isCar) 16.dp else 10.dp

/** A panel holding rows (About, Diagnostics, Setup). [frame] is kept for callers; E has one accent. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun GlassGroup(
    modifier: Modifier = Modifier,
    frame: Color? = null,
    header: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = flowColors
    val shape = RoundedCornerShape(flowSizes.panelRadius)
    // A background, not a clip: a focused row's ring is drawn just outside the row.
    Column(modifier.fillMaxWidth().background(c.panel, shape).then(if (c.dark) Modifier else Modifier.border(1.dp, c.line, shape))
        .padding(horizontal = if (isCar) 14.dp else 8.dp, vertical = if (isCar) 10.dp else 6.dp)) {
        if (header != null) {
            Box(Modifier.padding(start = rowPadding, end = rowPadding, top = if (isCar) 14.dp else 10.dp, bottom = 4.dp)) { header() }
        }
        content()
    }
}

/** A Settings group on the ground: its label, then rows with hairlines between them (the board's Settings pane). */
@Composable
internal fun SettingsGroup(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(bottom = if (isCar) 28.dp else 18.dp)) {
        if (title != null) {
            Box(Modifier.padding(start = rowPadding, end = rowPadding, bottom = if (isCar) 6.dp else 4.dp)) { GroupHeader(title) }
        }
        content()
    }
}

/** Hairline between rows of a group. */
@Composable
internal fun GroupDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = rowPadding).height(1.dp).background(flowColors.line))
}

/** The quiet label of a group, with an optional leading glyph. */
@Composable
internal fun GroupHeader(text: String, color: Color = flowColors.dim, @DrawableRes icon: Int? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { heading() }) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(flowSizes.glyph * 0.9f), tint = color)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = flowText(flowSizes.label), color = color, maxLines = 2)
    }
}

/** "CARPLAY" / "ANDROID AUTO" header with the engine's glyph. */
@Composable
internal fun EngineHeader(engine: Engine, color: Color? = null) {
    GroupHeader(engineName(engine), color = color ?: flowColors.dim,
        icon = if (engine == Engine.CARPLAY) R.drawable.carlink_ic_phone_iphone else R.drawable.carlink_ic_android)
}

/** A rounded glass tile with a glyph: the leading mark of a row (the switcher's lists). */
@Composable
internal fun RowGlyph(@DrawableRes icon: Int, tint: Color = MaterialTheme.colorScheme.onSurface) {
    val accent = tint.takeIf { it != MaterialTheme.colorScheme.onSurface }
    com.carlink.app.ui.premium.IconTile(icon, tint = accent, size = if (isCar) 56.dp else 40.dp)
}

/** A small status pill under a row's description ("Applies now"). */
@Composable
internal fun Tag(text: String, color: Color, @DrawableRes icon: Int? = null) {
    Row(
        Modifier.clip(CircleShape).background(color.copy(alpha = 0.12f)).border(1.dp, color.copy(alpha = 0.30f), CircleShape)
            .padding(horizontal = if (isCar) 14.dp else 10.dp, vertical = if (isCar) 4.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(if (isCar) 22.dp else 14.dp), tint = color)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
}

@Composable
internal fun NextConnectionTag() =
    Tag(stringResource(R.string.carlink_settings_applies_next), CarLinkTokens.colors.warning, R.drawable.carlink_ic_schedule)

/** The one tag Settings rows carry in Concept E: the few engine values that change at once. */
@Composable
internal fun AppliesNowTag() = Tag(stringResource(R.string.carlink_settings_applies_now), flowColors.dim)

/**
 * Every Settings row: an optional small glyph, the title, one grey line under it, tags, and a
 * trailing value or control. The whole row is one focus stop and one touch target.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    role: Role? = null,
    /** Shown on its own line when the row is narrow, otherwise trailing. */
    value: String? = null,
    tags: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = flowColors
    val s = flowSizes
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < 560.dp
        val valueMaxWidth = maxWidth * 0.4f
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = if (description == null && value == null) s.row * 0.84f else s.row)
                .then(if (onClick != null) Modifier.flowFocus().clickable(enabled = enabled, role = role, onClick = onClick) else Modifier)
                .padding(horizontal = rowPadding, vertical = if (isCar) 14.dp else 9.dp)
                .semantics(mergeDescendants = true) {}
                .alpha(if (enabled) 1f else 0.5f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(painterResource(icon), null, Modifier.size(s.icon), tint = c.dim)
                Spacer(Modifier.width(18.dp * (s.icon / 28.dp)))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = flowText(s.body), color = c.fg)
                if (value != null && narrow) Text(value, style = flowText(s.label), color = c.dim, maxLines = 2)
                if (description != null) Text(description, style = flowText(s.label), color = c.dim)
                if (tags != null) {
                    Spacer(Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { tags() }
                }
            }
            if (value != null && !narrow) {
                Spacer(Modifier.width(s.gap))
                Text(value, style = flowText(s.value), color = c.dim, maxLines = 2, textAlign = TextAlign.End,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = valueMaxWidth))
            }
            if (trailing != null) {
                Spacer(Modifier.width(if (isCar) 16.dp else 12.dp))
                trailing()
            }
        }
    }
}

/** A row that opens a sheet: its value in grey, then a chevron. */
@Composable
internal fun ChoiceRow(
    title: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    description: String? = null, @DrawableRes icon: Int? = null, enabled: Boolean = true,
    tags: (@Composable () -> Unit)? = null,
) {
    SettingsRow(title, modifier, description, icon, enabled, onClick, Role.Button, value = value, tags = tags) { Chevron() }
}

@Composable
private fun Chevron(@DrawableRes icon: Int = R.drawable.carlink_ic_chevron_right) {
    Icon(painterResource(icon), null, Modifier.size(flowSizes.icon * 0.93f), tint = flowColors.faint)
}

/** A link to another screen ([external]: one of Android's). */
@Composable
internal fun LinkRow(title: String, onClick: () -> Unit, description: String? = null, @DrawableRes icon: Int? = null,
                     external: Boolean = false, value: String? = null) {
    SettingsRow(title, description = description, icon = icon, onClick = onClick, role = Role.Button, value = value) {
        Chevron(if (external) R.drawable.carlink_ic_open_in_new else R.drawable.carlink_ic_chevron_right)
    }
}

/** A switch row; the whole row toggles. */
@Composable
internal fun SwitchRow(
    title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    description: String? = null, @DrawableRes icon: Int? = null, enabled: Boolean = true,
    tags: (@Composable () -> Unit)? = null,
) {
    val on = stringResource(R.string.carlink_state_on)
    val off = stringResource(R.string.carlink_state_off)
    SettingsRow(title, modifier.semantics { stateDescription = if (checked) on else off }, description, icon, enabled,
        onClick = { onCheckedChange(!checked) }, role = Role.Switch, tags = tags) {
        FlowSwitch(checked, enabled)
    }
}

/**
 * An exclusive choice shown in full: the title (and a grey line) over a segmented control.
 * [options] are value and short label; the choice applies on one tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> SegmentedRow(
    title: String, options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit,
    description: String? = null, enabled: Boolean = true, tags: (@Composable () -> Unit)? = null,
) {
    val c = flowColors
    val s = flowSizes
    Column(Modifier.fillMaxWidth().padding(horizontal = rowPadding, vertical = if (isCar) 14.dp else 9.dp).alpha(if (enabled) 1f else 0.5f),
        verticalArrangement = Arrangement.spacedBy(if (isCar) 10.dp else 6.dp)) {
        Column(Modifier.semantics(mergeDescendants = true) { heading() }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = flowText(s.body), color = c.fg)
            if (description != null) Text(description, style = flowText(s.label), color = c.dim)
        }
        if (tags != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { tags() }
        FlowSegmented(options, selected, onSelect, enabled = enabled)
    }
}

/**
 * A glass surface that can be "selected": Ion-tinted fill and edge. Used for preset tiles and
 * the switcher's lists.
 */
@Composable
internal fun SelectableGlass(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    role: Role = Role.Button,
    /** Selected shows as a lit Ion bar on the leading edge (navigation), not an Ion outline. */
    accentEdge: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = CarLinkTokens.colors
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val selectedText = stringResource(R.string.carlink_state_selected)
    val fill = when {
        selected && accentEdge -> colors.glassFillPressed
        selected -> scheme.primary.copy(alpha = if (pressed) 0.18f else 0.10f)
        pressed -> colors.glassFillPressed
        else -> colors.glassFill
    }
    val border = if (selected && !accentEdge) BorderStroke(1.5.dp, scheme.primary.copy(alpha = 0.7f))
    else com.carlink.app.ui.premium.glassBorder()
    Box(
        modifier
            .focusRing(shape)
            .clip(shape)
            .background(fill)
            .border(border, shape)
            .clickable(interaction, indication = ripple(), role = role, onClick = onClick)
            .then(if (selected && role != Role.Switch) Modifier.semantics { stateDescription = selectedText } else Modifier),
    ) {
        content()
        if (selected && accentEdge) {
            // The lit edge: a short Ion bar, like a selector lamp.
            val bar = if (isCar) 5.dp else 4.dp
            Box(Modifier.align(Alignment.CenterStart).padding(start = bar).size(width = bar, height = if (isCar) 32.dp else 22.dp)
                .clip(CircleShape).background(scheme.primary))
        }
    }
}

/** A category of the Settings rail: glyph and name; the selected one sits on a raised fill. */
@Composable
internal fun RailTile(title: String, @DrawableRes icon: Int, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
                      @DrawableRes trailingIcon: Int? = null) {
    val c = flowColors
    val s = flowSizes
    val shape = RoundedCornerShape(s.radius)
    val selectedText = stringResource(R.string.carlink_state_selected)
    Row(
        modifier.fillMaxWidth().heightIn(min = s.row * 0.84f).flowFocus(shape)
            .then(if (selected) Modifier.background(c.hi, shape) else Modifier)
            .clickable(role = Role.Tab, onClick = onClick)
            .then(if (selected) Modifier.semantics { stateDescription = selectedText } else Modifier)
            .padding(horizontal = if (isCar) 20.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(s.icon), tint = if (selected) c.fg else c.dim)
        Spacer(Modifier.width(if (isCar) 18.dp else 12.dp))
        Text(title, Modifier.weight(1f), style = flowText(s.body), color = if (selected) c.fg else c.dim,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailingIcon != null) Icon(painterResource(trailingIcon), null, Modifier.size(s.icon * 0.8f), tint = c.faint)
    }
}

/** A round glass icon button (back, close). */
@Composable
internal fun RoundGlassButton(@DrawableRes icon: Int, contentDescription: String, onClick: () -> Unit) {
    com.carlink.app.ui.premium.RoundGlassIconButton(icon, contentDescription, onClick)
}

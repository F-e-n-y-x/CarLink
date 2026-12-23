package com.carlink.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneIcon
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.GlassCard
import com.carlink.app.ui.premium.GlassSheet
import com.carlink.app.ui.premium.IconTile
import com.carlink.app.ui.premium.IonButton
import com.carlink.app.ui.premium.SheetHeader
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.core.LinkStage
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.PairedPhone
import com.carlink.core.detect.PhonesRepository

/** Paired phones: tap to connect (or switch, with a confirmation while another phone projects). */
@Composable
internal fun PhonesSheet(ui: HomeUi, actions: HomeActions, onDismiss: () -> Unit) {
    val dimens = CarLinkTokens.dimens
    val colors = CarLinkTokens.colors
    val scheme = MaterialTheme.colorScheme
    val car = CarLinkTokens.profile == UiProfile.CAR
    var askKind by remember { mutableStateOf<PairedPhone?>(null) }
    var changeKind by remember { mutableStateOf<PairedPhone?>(null) }
    var confirmSwitch by remember { mutableStateOf<PairedPhone?>(null) }
    var confirmForget by remember { mutableStateOf<PairedPhone?>(null) }
    var showModulePairing by remember { mutableStateOf(false) }
    val live = ui.home.link.stage == LinkStage.CONNECTED

    fun choose(phone: PairedPhone) {
        when {
            phone.kind == PhoneKind.UNKNOWN -> askKind = phone
            live && !PhonesRepository.isSessionPhone(phone, ui.home.link) -> confirmSwitch = phone
            live -> { actions.returnToProjection(); onDismiss() }
            else -> { actions.connect(phone); onDismiss() }
        }
    }

    GlassSheet(onDismiss) {
        SheetHeader(stringResource(R.string.carlink_home_phones_title), stringResource(R.string.carlink_home_phones_hint))
        Spacer(Modifier.height(dimens.gutter))
        // One glass group, rows split by hairlines: the same anatomy as Home's status bar and Settings.
        GlassCard(Modifier.fillMaxWidth(), shape = statusPanelShape(), contentPadding = PaddingValues(0.dp)) {
            // The wheel comes back to the row it left (after a confirm dialog), as in Settings' lists.
            Column(Modifier.focusRestorer().focusGroup()) {
                ui.home.phones.forEachIndexed { index, phone ->
                    if (index > 0) {
                        Box(Modifier.fillMaxWidth().padding(start = dimens.gutter * 2 + dimens.avatarRow, end = dimens.gutter)
                            .height(1.dp).background(colors.hairline))
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = dimens.rowTwoLine)
                            .clickable(role = Role.Button) { choose(phone) }
                            .padding(horizontal = dimens.gutter, vertical = if (car) 16.dp else 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconTile(phoneIcon(phone.kind), tint = if (phone.connected) colors.success else null, size = dimens.avatarRow)
                        Spacer(Modifier.width(dimens.gutter))
                        Column(Modifier.weight(1f)) {
                            Text(isolate(phone.name), style = MaterialTheme.typography.titleMedium, color = scheme.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val type = phone.kind.engine?.let { engineName(it) } ?: stringResource(R.string.carlink_home_kind_title)
                            Text(type, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 2)
                            // How this phone can connect now: the running session's transport, plugged in, or wireless.
                            val link = ui.home.link
                            val current = link.isActive && PhonesRepository.isSessionPhone(phone, link) && link.transport != null
                            // A wired session's own phone is the plugged-in one of its kind.
                            val sessionKind = when (link.engine) {
                                com.carlink.core.core.Engine.CARPLAY -> PhoneKind.IPHONE
                                com.carlink.core.core.Engine.ANDROID_AUTO -> PhoneKind.ANDROID
                                null -> null
                            }
                            val plugged = phone.kind in ui.home.usbKinds &&
                                !(link.isActive && link.transport == com.carlink.core.core.Transport.USB && phone.kind == sessionKind)
                            val (icon, text) = when {
                                current -> com.carlink.app.ui.premium.transportIcon(link.transport, link.path ?: ui.network?.path) to
                                    stringResource(R.string.carlink_transport_with_path, stringResource(R.string.carlink_home_eyebrow_connected),
                                        com.carlink.app.ui.premium.transportLabel(link.transport!!, link.path ?: ui.network?.path))
                                plugged -> R.drawable.carlink_ic_usb to stringResource(R.string.carlink_transport_plugged_in)
                                else -> com.carlink.app.ui.premium.transportIcon(com.carlink.core.core.Transport.WIRELESS) to
                                    stringResource(R.string.carlink_transport_wireless)
                            }
                            Spacer(Modifier.height(2.dp))
                            com.carlink.app.ui.premium.TransportInline(icon, text,
                                if (current) colors.success else if (plugged) scheme.primary else scheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(12.dp))
                        // A type CarLink got wrong, or the driver set wrong, is changed here; an unknown one is asked on tap.
                        if (phone.kind != PhoneKind.UNKNOWN) {
                            androidx.compose.material3.IconButton(onClick = { changeKind = phone }, Modifier.size(dimens.minTouch)) {
                                Icon(painterResource(R.drawable.carlink_ic_edit), stringResource(R.string.carlink_home_change_type, phone.name),
                                    Modifier.size(dimens.iconTertiary), tint = scheme.onSurfaceVariant)
                            }
                        }
                        // Delete: forget and unpair this phone (asks first).
                        androidx.compose.material3.IconButton(onClick = { confirmForget = phone }, Modifier.size(dimens.minTouch)) {
                            Icon(painterResource(R.drawable.carlink_ic_delete),
                                stringResource(R.string.carlink_home_forget_title, phone.name), Modifier.size(dimens.iconTertiary),
                                tint = scheme.onSurfaceVariant)
                        }
                    }
                }
                // A module stereo cannot list the phones paired with its module: a new one connects
                // through it without being known first, and is listed once it has connected.
                if (ui.bluetoothViaModule) {
                    listOf(PhoneKind.IPHONE to R.string.carlink_home_new_iphone, PhoneKind.ANDROID to R.string.carlink_home_new_android)
                        .forEach { (kind, label) ->
                            Box(Modifier.fillMaxWidth().padding(start = dimens.gutter * 2 + dimens.avatarRow, end = dimens.gutter)
                                .height(1.dp).background(colors.hairline))
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = dimens.rowTwoLine)
                                    .clickable(role = Role.Button) { actions.connectNew(kind); onDismiss() }
                                    .padding(horizontal = dimens.gutter, vertical = if (car) 16.dp else 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconTile(phoneIcon(kind), size = dimens.avatarRow)
                                Spacer(Modifier.width(dimens.gutter))
                                Text(stringResource(label), style = MaterialTheme.typography.titleMedium, color = scheme.onSurface,
                                    modifier = Modifier.weight(1f))
                            }
                        }
                }
                // Add a new phone: the last row of the list.
                if (ui.home.phones.isNotEmpty() || ui.bluetoothViaModule) {
                    Box(Modifier.fillMaxWidth().padding(start = dimens.gutter * 2 + dimens.avatarRow, end = dimens.gutter)
                        .height(1.dp).background(colors.hairline))
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = dimens.rowTwoLine)
                        .clickable(role = Role.Button) { if (ui.bluetoothViaModule) showModulePairing = true else { actions.pairPhone(); onDismiss() } }
                        .padding(horizontal = dimens.gutter, vertical = if (car) 16.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconTile(R.drawable.carlink_ic_add, tint = scheme.primary, size = dimens.avatarRow)
                    Spacer(Modifier.width(dimens.gutter))
                    Text(stringResource(R.string.carlink_home_add_phone), style = MaterialTheme.typography.titleMedium,
                        color = scheme.primary, modifier = Modifier.weight(1f))
                }
            }
        }
    }

    // On a module stereo phones pair in the stereo's own Bluetooth settings, not Android's.
    if (showModulePairing) AlertDialog(
        onDismissRequest = { showModulePairing = false },
        title = { Text(stringResource(R.string.carlink_home_add_phone)) },
        text = { Text(stringResource(R.string.carlink_home_ready_module_body)) },
        confirmButton = { GlassButton(stringResource(R.string.carlink_home_cable_ok), { showModulePairing = false }) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )

    confirmForget?.let { phone ->
        AlertDialog(
            onDismissRequest = { confirmForget = null },
            title = { Text(stringResource(R.string.carlink_home_forget_title, phone.name)) },
            text = { Text(stringResource(R.string.carlink_home_forget_body)) },
            confirmButton = { GlassButton(stringResource(R.string.carlink_home_forget_action), {
                actions.forgetPhone(phone); confirmForget = null }) },
            dismissButton = { GlassButton(stringResource(R.string.carlink_home_cancel), { confirmForget = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }

    askKind?.let { phone ->
        PhoneTypeDialog(phone, onPick = { actions.connectAs(phone, it); askKind = null; onDismiss() }, onDismiss = { askKind = null })
    }
    // Only the type: the running session stays, and the next connection uses it.
    changeKind?.let { phone ->
        PhoneTypeDialog(phone, onPick = { actions.setPhoneKind(phone, it); changeKind = null }, onDismiss = { changeKind = null })
    }

    confirmSwitch?.let { phone ->
        AlertDialog(
            onDismissRequest = { confirmSwitch = null },
            title = { Text(stringResource(R.string.carlink_home_switch_title, isolate(phone.name))) },
            text = { Text(stringResource(R.string.carlink_home_switch_body, ui.home.link.engine?.let { engineName(it) } ?: "")) },
            confirmButton = {
                IonButton(stringResource(R.string.carlink_home_switch_action), {
                    confirmSwitch = null; actions.switchTo(phone); onDismiss()
                })
            },
            dismissButton = { GlassButton(stringResource(R.string.carlink_home_cancel), { confirmSwitch = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

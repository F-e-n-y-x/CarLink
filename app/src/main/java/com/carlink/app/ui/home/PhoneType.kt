package com.carlink.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.carlink.app.R
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneTitle
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.IonButton
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.PairedPhone

/**
 * "What kind of phone is this?": asked for a phone CarLink cannot tell, and to change a type that is
 * wrong. The answer is the driver's own choice for this phone (PhonesRepository.setKind), so it stays.
 * An answer the phone itself clearly contradicts is asked about once: it could only fail to connect.
 */
@Composable
internal fun PhoneTypeDialog(phone: PairedPhone, onPick: (PhoneKind) -> Unit, onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    var doubted by rememberSaveable { mutableStateOf(false) }
    val real = phone.looksLike
    if (doubted && real != null) return@FlowMaterial LooksLikeDialog(phone, real, onPick, onDismiss)
    fun pick(kind: PhoneKind) = if (real != null && kind != real) doubted = true else onPick(kind)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.carlink_home_kind_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(CarLinkTokens.dimens.targetGap)) {
                Text(isolate(phoneTitle(phone.name)), color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.carlink_home_kind_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        // The filled button is the likely answer: the other type for a phone that has one, else iPhone.
        confirmButton = {
            val lead = if (phone.kind == PhoneKind.IPHONE) PhoneKind.ANDROID else PhoneKind.IPHONE
            IonButton(kindName(lead), { pick(lead) })
        },
        dismissButton = {
            val other = if (phone.kind == PhoneKind.IPHONE) PhoneKind.IPHONE else PhoneKind.ANDROID
            GlassButton(kindName(other), { pick(other) })
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/** "This looks like an iPhone": the driver picked the type [real] contradicts. */
@Composable
private fun LooksLikeDialog(phone: PairedPhone, real: PhoneKind, onPick: (PhoneKind) -> Unit, onDismiss: () -> Unit) {
    val iphone = real == PhoneKind.IPHONE
    val picked = if (iphone) PhoneKind.ANDROID else PhoneKind.IPHONE
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (iphone) R.string.carlink_home_error_is_iphone_title else R.string.carlink_home_error_is_android_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(CarLinkTokens.dimens.targetGap)) {
                Text(isolate(phoneTitle(phone.name)), color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(if (iphone) R.string.carlink_home_error_is_iphone_body else R.string.carlink_home_error_is_android_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { IonButton(useEngineLabel(real), { onPick(real) }) },
        dismissButton = {
            GlassButton(stringResource(R.string.carlink_home_use_engine_anyway, picked.engine?.let { engineName(it) } ?: ""), { onPick(picked) })
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
internal fun kindName(kind: PhoneKind): String =
    stringResource(if (kind == PhoneKind.IPHONE) R.string.carlink_home_kind_iphone else R.string.carlink_home_kind_android)

/** The phone an attempt was for, by its address; never another one ([failedPhone] may guess the usual phone). */
internal fun attemptPhone(link: LinkState, phones: List<PairedPhone>): PairedPhone? {
    val address = link.phoneAddress ?: return null
    val kind = when (link.engine) {
        Engine.CARPLAY -> PhoneKind.IPHONE
        Engine.ANDROID_AUTO -> PhoneKind.ANDROID
        null -> PhoneKind.UNKNOWN
    }
    return phones.firstOrNull { it.address.equals(address, ignoreCase = true) }
        ?: PairedPhone(address, link.phoneName.orEmpty(), kind, connected = false)
}

/** The kind the failed attempt's phone is instead: what its signals say, else the one the engine does not fit. */
internal fun otherKind(link: LinkState): PhoneKind? = link.likelyKind ?: when (link.engine) {
    Engine.CARPLAY -> PhoneKind.ANDROID
    Engine.ANDROID_AUTO -> PhoneKind.IPHONE
    null -> null
}

/** "Use Android Auto" / "Use CarPlay". */
@Composable
internal fun useEngineLabel(kind: PhoneKind): String =
    stringResource(R.string.carlink_home_use_engine, kind.engine?.let { engineName(it) } ?: "")

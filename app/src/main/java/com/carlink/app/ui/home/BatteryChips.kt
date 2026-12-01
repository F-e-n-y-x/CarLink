package com.carlink.app.ui.home

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.carlink.app.R
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.core.ev.BydCarData
import com.carlink.core.status.BatteryLevel
import com.carlink.core.status.BatteryReading
import com.carlink.core.status.BatterySource
import com.carlink.core.status.BatteryStatus

// Android's @hide Bluetooth battery broadcast and extra: the Bluetooth stack sends them when a connected
// phone reports its level (HFP +IPHONEACCEV / +XEVENT, or the Battery Service), so CarLink parses no AT itself.
private const val ACTION_BATTERY_LEVEL_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
private const val EXTRA_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"

/** Status strip chips: the car's, the connected phone's and this device's battery, only where one is known. */
@Composable
internal fun BatteryChips(phoneAddress: String?) {
    val context = LocalContext.current
    val car by BydCarData.battery.collectAsState()
    var device by remember { mutableStateOf<BatteryReading?>(null) }
    var phone by remember(phoneAddress) { mutableStateOf<BatteryReading?>(null) }
    DisposableEffect(context, phoneAddress) {
        // The CarPlay session has no other way to start the car's battery listener.
        BydCarData.install()
        device = deviceBattery(context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
        phone = phoneAddress?.let { BatteryStatus.phone(phoneLevel(context, it)) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                    device = deviceBattery(intent)
                } else if (phoneAddress != null) {
                    @Suppress("DEPRECATION")
                    val from = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (from?.address.equals(phoneAddress, ignoreCase = true)) {
                        phone = BatteryStatus.phone(intent.getIntExtra(EXTRA_BATTERY_LEVEL, -1))
                    }
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
            addAction(ACTION_BATTERY_LEVEL_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    val shown = BatteryStatus.visible(listOf(car, phone, device))
    if (shown.isEmpty()) return
    val s = flowSizes
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(s.gap * 0.9f)) {
        shown.forEach { BatteryChip(it) }
    }
}

@Composable
private fun BatteryChip(reading: BatteryReading) {
    val c = flowColors
    val s = flowSizes
    val color = when (BatteryStatus.level(reading.percent)) {
        BatteryLevel.NORMAL -> c.fg
        BatteryLevel.LOW -> c.warn
        BatteryLevel.CRITICAL -> c.err
    }
    val (icon, whose) = when (reading.source) {
        BatterySource.CAR -> R.drawable.carlink_ic_directions_car to R.string.carlink_battery_car
        BatterySource.PHONE -> R.drawable.carlink_ic_smartphone to R.string.carlink_battery_phone
        BatterySource.DEVICE -> R.drawable.carlink_ic_tablet_android to R.string.carlink_battery_device
    }
    val description = stringResource(if (reading.charging) R.string.carlink_battery_charging_desc else R.string.carlink_battery_desc,
        stringResource(whose), reading.percent)
    Row(Modifier.clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(s.gap * 0.3f)) {
        Icon(painterResource(icon), null, Modifier.size(s.glyph * 0.75f), tint = c.dim)
        BatteryGlyph(reading.percent, reading.charging, color, Modifier.size(s.glyph * 1.1f, s.glyph * 0.6f))
        Text(BatteryStatus.text(reading.percent), style = flowText(s.label).copy(fontFeatureSettings = "tnum"), color = color)
    }
}

/** A hairline battery: outline, a nub, a fill to [percent], and a bolt on top while charging. */
@Composable
private fun BatteryGlyph(percent: Int, charging: Boolean, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val stroke = 1.3.dp.toPx()
        val nub = size.height * 0.28f
        val body = Size(size.width - nub - stroke, size.height - stroke)
        val radius = CornerRadius(size.height * 0.22f)
        drawRoundRect(color, Offset(stroke / 2, stroke / 2), body, radius, Stroke(stroke))
        drawRoundRect(color, Offset(size.width - nub, size.height * 0.33f), Size(nub, size.height * 0.34f), CornerRadius(nub / 3))
        val pad = stroke * 1.8f
        val inner = (body.width - pad * 2 + stroke) * percent / 100f
        if (inner > 0f) drawRoundRect(color.copy(alpha = if (charging) 0.45f else 1f), Offset(pad, pad),
            Size(inner, body.height - pad * 2 + stroke), CornerRadius(radius.x / 2))
        if (charging) {
            val cx = body.width / 2
            val bolt = Path().apply {
                moveTo(cx + body.height * 0.12f, stroke * 1.2f)
                lineTo(cx - body.height * 0.22f, size.height * 0.55f)
                lineTo(cx, size.height * 0.55f)
                lineTo(cx - body.height * 0.12f, size.height - stroke * 1.2f)
                lineTo(cx + body.height * 0.24f, size.height * 0.42f)
                lineTo(cx + body.height * 0.02f, size.height * 0.42f)
                close()
            }
            drawPath(bolt, Color.Black.copy(alpha = 0.55f), style = Stroke(stroke * 1.6f))
            drawPath(bolt, color)
        }
    }
}

/** This device from the sticky ACTION_BATTERY_CHANGED; null on a head unit that has no battery. */
private fun deviceBattery(i: Intent?): BatteryReading? = i?.let {
    BatteryStatus.device(it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), it.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
        it.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false), it.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0),
        it.getIntExtra(BatteryManager.EXTRA_STATUS, 0) == BatteryManager.BATTERY_STATUS_CHARGING)
}

/** The phone's level now, once, for the first paint; the broadcast keeps it current. -1 when unknown. */
@SuppressLint("MissingPermission", "DiscouragedPrivateApi")
private fun phoneLevel(context: Context, address: String): Int = runCatching {
    if (android.os.Build.VERSION.SDK_INT >= 31 &&
        context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return -1
    val device = BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(address) ?: return -1
    // @hide, may be blocked on newer Android: then the first broadcast fills it in.
    BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(device) as Int
}.getOrDefault(-1)

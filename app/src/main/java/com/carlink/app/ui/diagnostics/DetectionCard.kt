package com.carlink.app.ui.diagnostics

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.settings.GlassGroup
import com.carlink.app.ui.settings.GroupDivider
import com.carlink.app.ui.settings.GroupHeader
import com.carlink.app.ui.settings.rowPadding

/** One device and the facts CarLink has detected about it, each with its source. */
internal data class DetectedDevice(val title: String, val lines: List<String>)

/** Diagnostics › Detected: this device and every known phone, from facts (source in brackets), so a wrong guess is visible. */
@Composable
internal fun DetectionCard(devices: List<DetectedDevice>) {
    if (devices.isEmpty()) return
    GlassGroup(header = { GroupHeader(stringResource(R.string.carlink_diag_detected), icon = R.drawable.carlink_ic_smartphone) }) {
        devices.forEachIndexed { index, device ->
            if (index > 0) GroupDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = rowPadding, vertical = 12.dp)) {
                Text(isolate(device.title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                device.lines.forEach {
                    Text(isolate(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

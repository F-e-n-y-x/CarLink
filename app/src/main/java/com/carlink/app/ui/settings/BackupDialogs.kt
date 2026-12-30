package com.carlink.app.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.carlink.app.R
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.IonButton
import com.carlink.core.settings.AppLanguage
import java.text.DateFormat
import java.util.Date

/** Back up: Wi-Fi passwords stay out unless the driver includes them (the file is readable by whoever has it). */
@Composable
internal fun BackupPasswordsDialog(onChoose: (withPasswords: Boolean) -> Unit, onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.carlink_backup_passwords_title)) },
        text = { Text(stringResource(R.string.carlink_backup_passwords_body), color = scheme.onSurfaceVariant) },
        confirmButton = {
            IonButton(stringResource(R.string.carlink_backup_without_passwords), { onChoose(false) }, icon = R.drawable.carlink_ic_check)
        },
        dismissButton = {
            GlassButton(stringResource(R.string.carlink_backup_with_passwords), { onChoose(true) }, icon = R.drawable.carlink_ic_lock)
        },
        containerColor = scheme.surfaceContainerHigh,
    )
}

/** Restore: what the file holds and what it replaces, asked before anything is written. */
@Composable
internal fun RestoreConfirmDialog(backup: SettingsBackup.Backup, onConfirm: () -> Unit, onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    val scheme = MaterialTheme.colorScheme
    val body = listOfNotNull(
        backup.createdMillis?.let { pluralStringResource(R.plurals.carlink_restore_body_dated, backup.count, backup.count,
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, AppLanguage.formatLocale(LocalContext.current)).format(Date(it))) }
            ?: pluralStringResource(R.plurals.carlink_restore_body, backup.count, backup.count),
        if (backup.withPasswords) null else stringResource(R.string.carlink_restore_passwords_kept),
    ).joinToString("\n\n")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.carlink_restore_title)) },
        text = { Text(body, color = scheme.onSurfaceVariant) },
        confirmButton = { IonButton(stringResource(R.string.carlink_restore_confirm), onConfirm, icon = R.drawable.carlink_ic_restart_alt) },
        dismissButton = { GlassButton(stringResource(R.string.carlink_home_cancel), onDismiss) },
        containerColor = scheme.surfaceContainerHigh,
    )
}

/** The reason in the driver's words; another failure (the file could not be read) is Android's own message. */
@Composable
private fun restoreProblem(error: Throwable): String {
    val backup = error as? SettingsBackup.NotABackup ?: return error.message ?: "?"
    return when (backup.problem) {
        SettingsBackup.Problem.NOT_JSON -> stringResource(R.string.carlink_restore_problem_not_json)
        SettingsBackup.Problem.NOT_CARLINK -> stringResource(R.string.carlink_restore_problem_not_carlink)
        SettingsBackup.Problem.NEWER -> stringResource(R.string.carlink_restore_problem_newer, backup.detail)
        SettingsBackup.Problem.BAD_SECTION -> stringResource(R.string.carlink_restore_problem_section, backup.detail)
        SettingsBackup.Problem.TOO_LARGE -> stringResource(R.string.carlink_restore_problem_large)
    }
}

/** A file that is not a backup, or one that was changed: nothing was written. */
@Composable
internal fun RestoreErrorDialog(error: Throwable, onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.carlink_restore_error_title)) },
        text = { Text(stringResource(R.string.carlink_restore_error_body, restoreProblem(error)), color = scheme.onSurfaceVariant) },
        confirmButton = { IonButton(stringResource(R.string.carlink_restore_error_ok), onDismiss) },
        containerColor = scheme.surfaceContainerHigh,
    )
}

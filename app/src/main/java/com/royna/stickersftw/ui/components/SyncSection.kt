package com.royna.stickersftw.ui.components

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.royna.stickersftw.R
import com.royna.stickersftw.sync.SyncProblem
import com.royna.stickersftw.sync.SyncUiState
import com.royna.stickersftw.ui.theme.appButtonColors

/** Everything Settings offers for keeping packs on several devices. */
@Composable
fun SyncSection(
    state: SyncUiState,
    /** Waiting for Google, so another tap would only open a second screen. */
    isSigningIn: Boolean,
    onTurnOn: () -> Unit,
    onSignInAgain: () -> Unit,
    onSyncNow: () -> Unit,
    onSetUseMobileData: (Boolean) -> Unit,
    onTurnOff: () -> Unit,
    onDeleteCloudCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        Text(
            text = stringResource(R.string.settings_section_sync),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(25.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.saved.isOn) {
                    SyncOn(state, isSigningIn, onSignInAgain, onSyncNow, onSetUseMobileData, onTurnOff) {
                        confirmDelete = true
                    }
                } else {
                    SyncOff(state.saved.problem, isSigningIn, onTurnOn)
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.sync_delete_title)) },
            text = { Text(stringResource(R.string.sync_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDeleteCloudCopy()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun SyncOff(problem: SyncProblem?, isSigningIn: Boolean, onTurnOn: () -> Unit) {
    Text(
        text = stringResource(R.string.sync_off_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    problem?.let { ProblemText(it) }
    Button(
        onClick = onTurnOn,
        enabled = !isSigningIn,
        colors = appButtonColors(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.action_sync_turn_on))
    }
}

@Composable
private fun SyncOn(
    state: SyncUiState,
    isSigningIn: Boolean,
    onSignInAgain: () -> Unit,
    onSyncNow: () -> Unit,
    onSetUseMobileData: (Boolean) -> Unit,
    onTurnOff: () -> Unit,
    onDelete: () -> Unit,
) {
    val saved = state.saved
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (saved.email.isNotBlank()) {
            Text(saved.email, style = MaterialTheme.typography.titleMedium)
        }
        Text(
            text = syncStatus(state),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.waiting > 0) {
            Text(
                text = pluralStringResource(R.plurals.sync_waiting, state.waiting, state.waiting),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (state.isSyncing) LinearProgressIndicator(Modifier.fillMaxWidth())
    saved.problem?.let { ProblemText(it) }
    if (saved.problem == SyncProblem.SignInNeeded) {
        Button(
            onClick = onSignInAgain,
            enabled = !isSigningIn,
            colors = appButtonColors(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.action_sync_sign_in_again))
        }
    } else {
        Button(
            onClick = onSyncNow,
            enabled = !state.isSyncing,
            colors = appButtonColors(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.action_sync_now))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.sync_mobile_data),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Switch(checked = saved.useMobileData, onCheckedChange = onSetUseMobileData)
    }
    OutlinedButton(onClick = onTurnOff, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.action_sync_turn_off))
    }
    TextButton(
        onClick = onDelete,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.action_sync_delete))
    }
}

@Composable
private fun syncStatus(state: SyncUiState): String {
    if (state.isSyncing) return stringResource(R.string.sync_running)
    val at = state.saved.lastSyncedAtMillis
    if (at == 0L) return stringResource(R.string.sync_never)
    val now = System.currentTimeMillis()
    val ago = if (now - at < DateUtils.MINUTE_IN_MILLIS) {
        stringResource(R.string.sync_just_now)
    } else {
        stringResource(
            R.string.sync_last,
            DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString(),
        )
    }
    val size = Formatter.formatShortFileSize(LocalContext.current, state.saved.cloudBytes)
    return stringResource(R.string.sync_status, ago, size)
}

@Composable
private fun ProblemText(problem: SyncProblem) {
    Text(
        text = stringResource(problem.messageRes()),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
}

@StringRes
internal fun SyncProblem.messageRes(): Int = when (this) {
    SyncProblem.SignInNeeded -> R.string.sync_problem_sign_in
    SyncProblem.StorageFull -> R.string.sync_problem_full
    SyncProblem.NotConfigured -> R.string.sync_problem_not_configured
    SyncProblem.Offline -> R.string.sync_problem_offline
    SyncProblem.NeedsNewerApp -> R.string.sync_problem_newer_app
    SyncProblem.TurnedOffElsewhere -> R.string.sync_problem_turned_off
    SyncProblem.Unexpected -> R.string.sync_problem_unexpected
}

/** Asked only while sync is on, when deleting reaches further than the
 * device in the user's hand. */
@Composable
fun DeleteSyncedPackDialog(packTitle: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.sync_delete_pack_title)) },
        text = { Text(stringResource(R.string.sync_delete_pack_body, packTitle)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

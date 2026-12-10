package de.steppicrew.stepdeltahelper.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.steppicrew.stepdeltahelper.sync.StepPermissionStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SYNC_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StepDeltaScreen(
    uiState: StepDeltaUiState,
    onGrantPermissions: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onRunNow: () -> Unit,
    onTogglePeriodic: (Boolean) -> Unit,
    onResetBaseline: () -> Unit,
) {
    var showResetConfirm by remember { mutableStateOf(false) }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("Reset today's baseline?") },
            text = {
                Text(
                    "Sets today's baseline to Samsung Health's current step total without " +
                        "writing a delta. Use this if you want to start tracking deltas from now.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetConfirm = false
                        onResetBaseline()
                    },
                ) {
                    Text("Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Step Delta Helper") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StatusCard(
                uiState = uiState,
                onGrantPermissions = onGrantPermissions,
                onOpenBatterySettings = onOpenBatterySettings,
                onOpenHealthConnect = onOpenHealthConnect,
                onRunNow = onRunNow,
                onTogglePeriodic = onTogglePeriodic,
                onRequestResetBaseline = { showResetConfirm = true },
            )

            SetupGuideCard()
        }
    }
}

@Composable
private fun StatusCard(
    uiState: StepDeltaUiState,
    onGrantPermissions: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onRunNow: () -> Unit,
    onTogglePeriodic: (Boolean) -> Unit,
    onRequestResetBaseline: () -> Unit,
) {
    val permissions = uiState.permissionStatus
    val syncState = uiState.syncState

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Health Connect permissions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Health Connect",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = if (permissions.sdkAvailable) "SDK available" else "SDK unavailable",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PermissionBadge(permissions = permissions)
            }

            if (permissions.sdkAvailable && !permissions.canSyncInBackground) {
                Button(
                    onClick = onGrantPermissions,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Grant permissions")
                }
            }

            HorizontalDivider()

            // Battery optimization
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Battery optimization",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = if (uiState.isBatteryUnrestricted) {
                            "Unrestricted"
                        } else {
                            "Optimized — may defer 15m sync"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.isBatteryUnrestricted) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
                OutlinedButton(onClick = onOpenBatterySettings) {
                    Text("Battery settings")
                }
            }

            HorizontalDivider()

            // Sync metrics
            MetricRow(
                label = "Last sync time",
                value = formatSyncInstant(syncState.lastSyncTime),
            )
            MetricRow(
                label = "Last Samsung Health total",
                value = if (syncState.lastDate != null) {
                    "${syncState.lastTotal} (${syncState.lastDate})"
                } else {
                    "—"
                },
            )
            MetricRow(
                label = "Last written delta",
                value = if (syncState.lastSyncTime != null) {
                    "${syncState.lastWrittenDelta} (${syncState.lastChunksWritten} interval${if (syncState.lastChunksWritten == 1) "" else "s"})"
                } else {
                    "—"
                },
            )

            if (!syncState.lastError.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = syncState.lastError,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Button(
                onClick = onRunNow,
                enabled = !uiState.isSyncing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (uiState.isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Syncing…")
                } else {
                    Text("Run now")
                }
            }

            HorizontalDivider()

            // 15-minute periodic sync toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "15-minute periodic sync",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Runs automatically in the background",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = syncState.workerEnabled,
                    onCheckedChange = onTogglePeriodic,
                )
            }

            HorizontalDivider()

            // Secondary actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenHealthConnect,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Open Health Connect")
                }
                OutlinedButton(
                    onClick = onRequestResetBaseline,
                    enabled = !uiState.isSyncing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Reset today's baseline")
                }
            }
        }
    }
}

@Composable
private fun PermissionBadge(permissions: StepPermissionStatus) {
    val (label, containerColor, contentColor) = when {
        permissions.canSyncInBackground -> Triple(
            "All granted",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        permissions.canSyncInForeground -> Triple(
            "Missing background",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        else -> Triple(
            "Not granted",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
    }

    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = label,
            color = contentColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SetupGuideCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "OneUI / Health Connect Setup",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "• Set Battery → Unrestricted in app settings so OneUI does not defer 15-minute WorkManager ticks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "• Keep Samsung Health at the top of Health Connect → App priority → Steps so daily totals remain authoritative.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatSyncInstant(instant: Instant?): String {
    if (instant == null) return "Never"
    return SYNC_TIME_FORMATTER.format(instant.atZone(ZoneId.systemDefault()))
}

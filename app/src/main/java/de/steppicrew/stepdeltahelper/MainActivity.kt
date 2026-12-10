package de.steppicrew.stepdeltahelper

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.steppicrew.stepdeltahelper.sync.RealHealthConnectStepGateway
import de.steppicrew.stepdeltahelper.ui.StepDeltaScreen
import de.steppicrew.stepdeltahelper.ui.StepDeltaViewModel
import de.steppicrew.stepdeltahelper.ui.theme.StepDeltaHelperTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            StepDeltaHelperTheme {
                val context = LocalContext.current
                val viewModel: StepDeltaViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = PermissionController.createRequestPermissionResultContract(),
                ) {
                    viewModel.refreshEnvironmentStatus()
                }

                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    viewModel.refreshEnvironmentStatus()
                }

                StepDeltaScreen(
                    uiState = uiState,
                    onGrantPermissions = {
                        permissionLauncher.launch(RealHealthConnectStepGateway.REQUIRED_PERMISSIONS)
                    },
                    onOpenBatterySettings = {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        )
                        runCatching { context.startActivity(intent) }
                    },
                    onOpenHealthConnect = {
                        val intent = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
                        runCatching { context.startActivity(intent) }
                    },
                    onRunNow = { viewModel.runNow() },
                    onTogglePeriodic = { enabled -> viewModel.setPeriodicEnabled(enabled) },
                    onResetBaseline = { viewModel.resetTodayBaseline() },
                )
            }
        }
    }
}

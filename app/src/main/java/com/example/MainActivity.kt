package com.example

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.SetupScreen
import com.example.ui.SetupViewModel
import com.example.ui.theme.VoiceAiTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        setContent {
            VoiceAiTheme {
                val setupViewModel: SetupViewModel = viewModel()
                val uiState by setupViewModel.uiState.collectAsStateWithLifecycle()

                val micPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ ->
                    setupViewModel.refreshPermissions()
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            setupViewModel.refreshPermissions()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                SetupScreen(
                    uiState = uiState,
                    onOpenAccessibilitySettings = {
                        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { startActivity(intent) }
                    },
                    onRequestMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onWakePhraseChange = setupViewModel::updateWakePhrase,
                    onToggleAutoPauseCalls = setupViewModel::setAutoPauseDuringCalls,
                    onToggleWakeDuringVideos = setupViewModel::setWakePhraseOnlyDuringVideos,
                    onToggleZeroBeep = setupViewModel::setZeroBeepSilentMode,
                    onToggleConfirmHighRiskOnly = setupViewModel::setConfirmHighRiskActionsOnly,
                    onSelectSttMode = setupViewModel::setSttEngineMode,
                    onUpsertProvider = setupViewModel::upsertProvider,
                    onUpdateProviderModel = setupViewModel::updateProviderModel,
                    onDeleteProvider = setupViewModel::deleteProvider,
                    onMoveProviderUp = setupViewModel::moveProviderUp,
                    onMoveProviderDown = setupViewModel::moveProviderDown,
                    onTestProvider = setupViewModel::testProviderConnection,
                    onClearCooldowns = setupViewModel::clearAllCooldowns,
                    onSimulatorInputChange = setupViewModel::updateSimulatorInput,
                    onRunSimulatedCommand = setupViewModel::runSimulatedCommand,
                    onRespondToConfirmation = setupViewModel::respondToConfirmation,
                    onClearLogs = setupViewModel::clearLogs
                )
            }
        }
    }
}

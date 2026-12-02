package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AiProviderConfig
import com.example.data.AppSettingsPreferences
import com.example.data.ExecutionLogEntry
import com.example.data.ExecutionTier
import com.example.data.ModelPresets
import com.example.data.ProviderRuntimeStatus
import com.example.data.ProviderStatusItem
import com.example.data.SmartListeningMode
import com.example.data.SttEngineMode
import com.example.ui.components.ProviderConfigDialog
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberCooldown
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.CrispIcePrimary
import com.example.ui.theme.EmeraldActive
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceHigh
import com.example.ui.theme.ObsidianSurfaceHighest
import com.example.ui.theme.StandbyContainer
import com.example.ui.theme.StandbyGrey

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    uiState: SetupUiState,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onWakePhraseChange: (String) -> Unit,
    onToggleAutoPauseCalls: (Boolean) -> Unit,
    onToggleWakeDuringVideos: (Boolean) -> Unit,
    onToggleZeroBeep: (Boolean) -> Unit,
    onToggleConfirmHighRiskOnly: (Boolean) -> Unit,
    onSelectSttMode: (SttEngineMode) -> Unit,
    onUpsertProvider: (AiProviderConfig) -> Unit,
    onUpdateProviderModel: (String, String) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onMoveProviderUp: (String) -> Unit,
    onMoveProviderDown: (String) -> Unit,
    onTestProvider: (AiProviderConfig) -> Unit,
    onClearCooldowns: () -> Unit,
    onSimulatorInputChange: (String) -> Unit,
    onRunSimulatedCommand: (String?) -> Unit,
    onRespondToConfirmation: (Boolean) -> Unit,
    onClearLogs: () -> Unit
) {
    var editingProvider by remember { mutableStateOf<AiProviderConfig?>(null) }
    var showProviderDialog by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = ObsidianBackground,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.setup_screen_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                },
                actions = {
                    LiveModeChip(
                        smartMode = uiState.smartListeningMode,
                        isReady = uiState.isAccessibilityEnabled && uiState.isMicrophoneGranted
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ObsidianBackground,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Live Mic Diagnostics (Mic Level Bar + Last Heard)
                item(key = "mic_diagnostics_card") {
                    LiveMicDiagnosticsCard(
                        isMicrophoneGranted = uiState.isMicrophoneGranted,
                        micLevelNormalized = uiState.micLevelNormalized,
                        micRms = uiState.micRms,
                        isSpeechDetected = uiState.isSpeechDetected,
                        lastHeardText = uiState.lastHeardText
                    )
                }

                // Card 1 — Permissions
                item(key = "permissions_card") {
                    PermissionsCard(
                        isAccessibilityEnabled = uiState.isAccessibilityEnabled,
                        isMicrophoneGranted = uiState.isMicrophoneGranted,
                        onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                        onRequestMicPermission = onRequestMicPermission
                    )
                }

                // Card 2 — Voice & Auto-Pause
                item(key = "voice_autopause_card") {
                    VoiceAndAutoPauseCard(
                        settings = uiState.settings,
                        onWakePhraseChange = onWakePhraseChange,
                        onToggleAutoPauseCalls = onToggleAutoPauseCalls,
                        onToggleWakeDuringVideos = onToggleWakeDuringVideos,
                        onToggleZeroBeep = onToggleZeroBeep,
                        onToggleConfirmHighRiskOnly = onToggleConfirmHighRiskOnly,
                        onSelectSttMode = onSelectSttMode
                    )
                }

                // Card 3 — API Providers (Auto-Failover)
                item(key = "providers_card") {
                    ApiProvidersCard(
                        providers = uiState.providerStatuses,
                        testingProviderIds = uiState.testingProviderIds,
                        onAddClick = {
                            editingProvider = null
                            showProviderDialog = true
                        },
                        onEditClick = { provider ->
                            editingProvider = provider
                            showProviderDialog = true
                        },
                        onUpdateModel = onUpdateProviderModel,
                        onDeleteClick = onDeleteProvider,
                        onMoveUp = onMoveProviderUp,
                        onMoveDown = onMoveProviderDown,
                        onTestClick = onTestProvider,
                        onClearCooldowns = onClearCooldowns
                    )
                }

                // Card 4 — Test Command Simulator
                item(key = "simulator_card") {
                    TestCommandSimulatorCard(
                        uiState = uiState,
                        onInputChange = onSimulatorInputChange,
                        onRunCommand = { onRunSimulatedCommand(null) },
                        onRespondConfirmation = onRespondToConfirmation,
                        onClearLogs = onClearLogs
                    )
                }

                item(key = "bottom_space") {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    if (showProviderDialog) {
        ProviderConfigDialog(
            initialProvider = editingProvider,
            onDismiss = { showProviderDialog = false },
            onSave = { saved ->
                onUpsertProvider(saved)
                showProviderDialog = false
            }
        )
    }
}

@Composable
private fun LiveMicDiagnosticsCard(
    isMicrophoneGranted: Boolean,
    micLevelNormalized: Float,
    micRms: Int,
    isSpeechDetected: Boolean,
    lastHeardText: String
) {
    val animatedLevel by animateFloatAsState(
        targetValue = if (isMicrophoneGranted) micLevelNormalized.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 75),
        label = "mic_level_bar"
    )
    val barColor = when {
        !isMicrophoneGranted -> StandbyGrey
        isSpeechDetected -> EmeraldActive
        micRms > 400 -> EmeraldActive
        else -> CrispIcePrimary
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
        border = BorderStroke(
            width = 1.dp,
            color = if (isSpeechDetected) EmeraldActive.copy(alpha = 0.65f) else ObsidianBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("live_mic_diagnostics_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = null,
                        tint = if (isSpeechDetected) EmeraldActive else CrispIcePrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.mic_level_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Text(
                    text = if (isMicrophoneGranted) {
                        if (isSpeechDetected) "VOICE · RMS $micRms" else "RMS $micRms"
                    } else {
                        "MIC OFF"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSpeechDetected) EmeraldActive else StandbyGrey
                )
            }

            // Live Mic Level Bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(ObsidianSurfaceHighest)
                    .testTag("live_mic_level_bar")
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedLevel.coerceAtLeast(if (isMicrophoneGranted) 0.02f else 0f))
                        .height(10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(barColor)
                )
            }

            // Last Heard text line
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.last_heard_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = when {
                        !isMicrophoneGranted -> stringResource(R.string.mic_permission_needed_hint)
                        lastHeardText.isNotBlank() -> lastHeardText
                        else -> stringResource(R.string.last_heard_waiting)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (lastHeardText.isNotBlank()) MaterialTheme.colorScheme.onSurface else StandbyGrey,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("last_heard_text")
                )
            }
        }
    }
}

@Composable
private fun LiveModeChip(
    smartMode: SmartListeningMode,
    isReady: Boolean
) {
    val (label, fg, bg) = when (smartMode) {
        SmartListeningMode.NORMAL -> Triple("Silent VAD", EmeraldActive, EmeraldContainer)
        SmartListeningMode.MEDIA_QUIET -> Triple("Media Quiet", AmberCooldown, AmberContainer)
        SmartListeningMode.USER_SLEEP -> Triple("Sleep", StandbyGrey, StandbyContainer)
        SmartListeningMode.CALL_PAUSED -> Triple("Call Paused", CrimsonError, CrimsonContainer)
        SmartListeningMode.STOPPED -> if (isReady) {
            Triple("Ready", EmeraldActive, EmeraldContainer)
        } else {
            Triple("Setup", StandbyGrey, StandbyContainer)
        }
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bg,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = fg
            )
        }
    }
}

@Composable
private fun greenSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = EmeraldActive,
    uncheckedThumbColor = StandbyGrey,
    uncheckedTrackColor = ObsidianSurfaceHighest,
    uncheckedBorderColor = ObsidianBorder
)

@Composable
private fun PermissionsCard(
    isAccessibilityEnabled: Boolean,
    isMicrophoneGranted: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
        border = BorderStroke(1.dp, ObsidianBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.card_permissions_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            PermissionSwitchRow(
                icon = Icons.Filled.AccessibilityNew,
                title = stringResource(R.string.permission_accessibility_title),
                subtitle = stringResource(R.string.permission_accessibility_desc),
                checked = isAccessibilityEnabled,
                onClick = onOpenAccessibilitySettings,
                testTag = "accessibility_permission_toggle"
            )

            HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.7f))

            PermissionSwitchRow(
                icon = Icons.Filled.Mic,
                title = stringResource(R.string.permission_microphone_title),
                subtitle = stringResource(R.string.permission_microphone_desc),
                checked = isMicrophoneGranted,
                onClick = onRequestMicPermission,
                testTag = "microphone_permission_toggle"
            )
        }
    }
}

@Composable
private fun PermissionSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (checked) EmeraldContainer else ObsidianSurfaceHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (checked) EmeraldActive else StandbyGrey,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Switch(
            checked = checked,
            onCheckedChange = { onClick() },
            colors = greenSwitchColors(),
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun VoiceAndAutoPauseCard(
    settings: AppSettingsPreferences,
    onWakePhraseChange: (String) -> Unit,
    onToggleAutoPauseCalls: (Boolean) -> Unit,
    onToggleWakeDuringVideos: (Boolean) -> Unit,
    onToggleZeroBeep: (Boolean) -> Unit,
    onToggleConfirmHighRiskOnly: (Boolean) -> Unit,
    onSelectSttMode: (SttEngineMode) -> Unit
) {
    var wakePhraseDraft by remember { mutableStateOf(settings.wakePhrase) }
    LaunchedEffect(settings.wakePhrase) {
        if (wakePhraseDraft != settings.wakePhrase && wakePhraseDraft.isBlank()) {
            wakePhraseDraft = settings.wakePhrase
        }
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
        border = BorderStroke(1.dp, ObsidianBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.card_voice_autopause_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            OutlinedTextField(
                value = wakePhraseDraft,
                onValueChange = { next ->
                    wakePhraseDraft = next
                    if (next.isNotBlank()) {
                        onWakePhraseChange(next)
                    }
                },
                label = { Text(stringResource(R.string.field_wake_phrase)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = EmeraldActive,
                    unfocusedBorderColor = ObsidianBorder,
                    focusedContainerColor = ObsidianSurfaceHigh,
                    unfocusedContainerColor = ObsidianSurfaceHigh
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wake_phrase_input")
            )

            SettingSwitchRow(
                title = stringResource(R.string.toggle_auto_pause_calls),
                subtitle = stringResource(R.string.toggle_auto_pause_calls_desc),
                checked = settings.autoPauseDuringCalls,
                onCheckedChange = onToggleAutoPauseCalls,
                testTag = "auto_pause_calls_switch"
            )

            HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))

            SettingSwitchRow(
                title = stringResource(R.string.toggle_wake_videos),
                subtitle = stringResource(R.string.toggle_wake_videos_desc),
                checked = settings.wakePhraseOnlyDuringVideos,
                onCheckedChange = onToggleWakeDuringVideos,
                testTag = "wake_videos_switch"
            )

            HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))

            SettingSwitchRow(
                title = stringResource(R.string.toggle_zero_beep),
                subtitle = stringResource(R.string.toggle_zero_beep_desc),
                checked = settings.zeroBeepSilentMode,
                onCheckedChange = onToggleZeroBeep,
                testTag = "zero_beep_switch"
            )

            HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))

            SettingSwitchRow(
                title = stringResource(R.string.toggle_confirm_high_risk),
                subtitle = stringResource(R.string.toggle_confirm_high_risk_desc),
                checked = settings.confirmHighRiskActionsOnly,
                onCheckedChange = onToggleConfirmHighRiskOnly,
                testTag = "confirm_high_risk_switch"
            )

            HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.stt_mode_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                SttModeOptionRow(
                    label = stringResource(R.string.stt_mode_whisper),
                    selected = settings.sttEngineMode == SttEngineMode.SILENT_AUDIO_WHISPER,
                    onClick = { onSelectSttMode(SttEngineMode.SILENT_AUDIO_WHISPER) },
                    testTag = "stt_mode_whisper"
                )
                SttModeOptionRow(
                    label = stringResource(R.string.stt_mode_muted_sr),
                    selected = settings.sttEngineMode == SttEngineMode.ANDROID_SPEECH_MUTED,
                    onClick = { onSelectSttMode(SttEngineMode.ANDROID_SPEECH_MUTED) },
                    testTag = "stt_mode_muted_sr"
                )
            }
        }
    }
}

@Composable
private fun SttModeOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        },
        shape = RoundedCornerShape(12.dp),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = EmeraldContainer,
            selectedLabelColor = EmeraldActive,
            containerColor = ObsidianSurfaceHigh,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = ObsidianBorder,
            selectedBorderColor = EmeraldActive.copy(alpha = 0.65f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = greenSwitchColors(),
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun ApiProvidersCard(
    providers: List<ProviderStatusItem>,
    testingProviderIds: Set<String>,
    onAddClick: () -> Unit,
    onEditClick: (AiProviderConfig) -> Unit,
    onUpdateModel: (String, String) -> Unit,
    onDeleteClick: (String) -> Unit,
    onMoveUp: (String) -> Unit,
    onMoveDown: (String) -> Unit,
    onTestClick: (AiProviderConfig) -> Unit,
    onClearCooldowns: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
        border = BorderStroke(1.dp, ObsidianBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.card_providers_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onClearCooldowns,
                    modifier = Modifier.testTag("reset_cooldowns_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.action_reset_cooldowns),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            providers.forEachIndexed { index, item ->
                ProviderItemCard(
                    rank = index + 1,
                    isFirst = index == 0,
                    isLast = index == providers.lastIndex,
                    item = item,
                    isTesting = item.config.id in testingProviderIds,
                    onMoveUp = { onMoveUp(item.config.id) },
                    onMoveDown = { onMoveDown(item.config.id) },
                    onEdit = { onEditClick(item.config) },
                    onSelectModel = { newModel -> onUpdateModel(item.config.id, newModel) },
                    onDelete = { onDeleteClick(item.config.id) },
                    onTest = { onTestClick(item.config) }
                )
            }

            Button(
                onClick = onAddClick,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_provider_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = stringResource(R.string.action_add_provider))
            }
        }
    }
}

@Composable
private fun ProviderItemCard(
    rank: Int,
    isFirst: Boolean,
    isLast: Boolean,
    item: ProviderStatusItem,
    isTesting: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit
) {
    var modelMenuExpanded by remember { mutableStateOf(false) }
    val presetModels = remember(item.config.name, item.config.baseUrl) {
        ModelPresets.presetsForProvider(item.config.name, item.config.baseUrl)
    }

    val (statusLabel, statusFg, statusBg) = when (item.status) {
        ProviderRuntimeStatus.ACTIVE -> Triple(
            stringResource(R.string.provider_status_active),
            EmeraldActive,
            EmeraldContainer
        )
        ProviderRuntimeStatus.STANDBY -> Triple(
            stringResource(R.string.provider_status_standby),
            StandbyGrey,
            StandbyContainer
        )
        ProviderRuntimeStatus.COOLDOWN -> Triple(
            "Cooldown ${item.cooldownRemainingSeconds}s",
            AmberCooldown,
            AmberContainer
        )
        ProviderRuntimeStatus.ERROR -> Triple(
            stringResource(R.string.provider_status_error),
            CrimsonError,
            CrimsonContainer
        )
        ProviderRuntimeStatus.NO_KEY -> Triple(
            stringResource(R.string.provider_status_no_key),
            StandbyGrey,
            StandbyContainer
        )
        ProviderRuntimeStatus.DISABLED -> Triple(
            stringResource(R.string.provider_status_disabled),
            StandbyGrey,
            StandbyContainer
        )
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianSurfaceHigh,
        border = BorderStroke(
            width = 1.dp,
            color = when (item.status) {
                ProviderRuntimeStatus.ERROR -> CrimsonError.copy(alpha = 0.55f)
                ProviderRuntimeStatus.COOLDOWN -> AmberCooldown.copy(alpha = 0.55f)
                ProviderRuntimeStatus.ACTIVE -> EmeraldActive.copy(alpha = 0.35f)
                else -> ObsidianBorder
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_card_${item.config.id}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Row 1: Priority + Name + Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "#$rank",
                        style = MaterialTheme.typography.labelMedium,
                        color = StandbyGrey
                    )
                    Text(
                        text = item.config.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                StatusPillBadge(
                    label = statusLabel,
                    foreground = statusFg,
                    background = statusBg
                )
            }

            // Row 2: Model ID Dropdown Chip (select preset or custom)
            Box {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ObsidianSurfaceHighest,
                    border = BorderStroke(1.dp, ObsidianBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            if (presetModels.isNotEmpty()) {
                                modelMenuExpanded = true
                            } else {
                                onEdit()
                            }
                        }
                        .testTag("provider_model_chip_${item.config.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = item.config.modelId,
                            style = MaterialTheme.typography.labelMedium,
                            color = CrispIcePrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = stringResource(R.string.provider_select_model),
                            tint = StandbyGrey,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = modelMenuExpanded,
                    onDismissRequest = { modelMenuExpanded = false }
                ) {
                    presetModels.forEach { preset ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = preset,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            onClick = {
                                modelMenuExpanded = false
                                onSelectModel(preset)
                            }
                        )
                    }
                    HorizontalDivider(color = ObsidianBorder)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.provider_custom_model_option),
                                style = MaterialTheme.typography.labelLarge,
                                color = CrispIcePrimary
                            )
                        },
                        onClick = {
                            modelMenuExpanded = false
                            onEdit()
                        }
                    )
                }
            }

            // Row 3: Masked API Key
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = null,
                    tint = StandbyGrey,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = maskApiKey(item.config.apiKey),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Exact HTTP error banner (when non-cooldown error or 429/503 occurred)
            if (item.lastError != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (item.status == ProviderRuntimeStatus.COOLDOWN) AmberContainer else CrimsonContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = item.lastError.formattedSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.status == ProviderRuntimeStatus.COOLDOWN) AmberCooldown else CrimsonError,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            } else if (!item.lastTestNote.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = EmeraldContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = item.lastTestNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldActive,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            // Row 4: Reorder arrows, Edit/Delete, and Test button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onMoveUp,
                        enabled = !isFirst,
                        modifier = Modifier.testTag("provider_up_${item.config.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowUpward,
                            contentDescription = stringResource(R.string.provider_move_up)
                        )
                    }
                    IconButton(
                        onClick = onMoveDown,
                        enabled = !isLast,
                        modifier = Modifier.testTag("provider_down_${item.config.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowDownward,
                            contentDescription = stringResource(R.string.provider_move_down)
                        )
                    }
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("provider_edit_${item.config.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.provider_edit)
                        )
                    }
                    if (!item.config.isPreset) {
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.testTag("provider_delete_${item.config.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = stringResource(R.string.provider_delete),
                                tint = CrimsonError
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("provider_test_${item.config.id}")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.action_test_connection),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TestCommandSimulatorCard(
    uiState: SetupUiState,
    onInputChange: (String) -> Unit,
    onRunCommand: () -> Unit,
    onRespondConfirmation: (Boolean) -> Unit,
    onClearLogs: () -> Unit
) {
    var logsExpanded by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
        border = BorderStroke(1.dp, ObsidianBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.card_simulator_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            AnimatedVisibility(visible = uiState.pendingConfirmation != null) {
                val pending = uiState.pendingConfirmation
                if (pending != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AmberContainer)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = pending.prompt,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AmberCooldown
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onRespondConfirmation(true) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = EmeraldActive,
                                    contentColor = Color.Black
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("confirm_yes_button")
                            ) {
                                Text(stringResource(R.string.action_confirm_yes))
                            }
                            OutlinedButton(
                                onClick = { onRespondConfirmation(false) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("confirm_cancel_button")
                            ) {
                                Text(stringResource(R.string.action_confirm_cancel))
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = uiState.simulatorInput,
                onValueChange = onInputChange,
                placeholder = { Text(stringResource(R.string.field_command_placeholder)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    logsExpanded = true
                    onRunCommand()
                }),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = EmeraldActive,
                    unfocusedBorderColor = ObsidianBorder,
                    focusedContainerColor = ObsidianSurfaceHigh,
                    unfocusedContainerColor = ObsidianSurfaceHigh
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("simulator_command_input")
            )

            Button(
                onClick = {
                    logsExpanded = true
                    onRunCommand()
                },
                enabled = uiState.simulatorInput.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("run_test_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_run_test))
            }

            HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.7f))

            // Expandable Raw Response / Error Log
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { logsExpanded = !logsExpanded }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${stringResource(R.string.log_expandable_title)} (${uiState.executionLogs.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Icon(
                    imageVector = if (logsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = stringResource(R.string.log_expandable_title),
                    tint = StandbyGrey
                )
            }

            AnimatedVisibility(visible = logsExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (uiState.executionLogs.isEmpty()) {
                        Text(
                            text = stringResource(R.string.log_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = onClearLogs,
                                modifier = Modifier.testTag("clear_logs_button")
                            ) {
                                Text("Clear Log")
                            }
                        }
                        uiState.executionLogs.take(10).forEach { entry ->
                            ExecutionLogRow(entry = entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExecutionLogRow(entry: ExecutionLogEntry) {
    val accent = when (entry.tier) {
        ExecutionTier.TIER_1_OFFLINE -> EmeraldActive
        ExecutionTier.TIER_2_AI -> CrispIcePrimary
        ExecutionTier.SAFETY_GUARDRAIL -> AmberCooldown
        ExecutionTier.FAILOVER -> CrimsonError
        ExecutionTier.KILL_SWITCH -> CrimsonError
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ObsidianSurfaceHigh)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.labelLarge,
                color = if (entry.isWarning) CrimsonError else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = entry.timestamp,
                style = MaterialTheme.typography.labelSmall,
                color = accent
            )
        }
        Text(
            text = entry.detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StatusPillBadge(
    label: String,
    foreground: Color,
    background: Color
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = background
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = foreground,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
        )
    }
}

private fun maskApiKey(key: String): String {
    val trimmed = key.trim()
    if (trimmed.isEmpty()) return "No API key set — tap Edit"
    if (trimmed.length <= 8) return "••••••••"
    return "${trimmed.take(4)}••••••••${trimmed.takeLast(4)}"
}

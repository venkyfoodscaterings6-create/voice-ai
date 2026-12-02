package com.example.engine

import com.example.ai.AiProviderRouter
import com.example.ai.RouterOutcome
import com.example.data.AgentActionStep
import com.example.data.AgentToolCall
import com.example.data.ExecutionTier
import com.example.data.PendingConfirmation
import com.example.data.PillVisualState
import com.example.data.ProviderRepository
import com.example.data.PrunedScreenSnapshot
import com.example.data.SmartListeningMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface AccessibilityDeviceExecutor {
    fun capturePrunedScreen(): PrunedScreenSnapshot
    fun performSystemAction(actionName: String): Boolean
    fun performScroll(direction: String): Boolean
    fun adjustVolume(directionUp: Boolean): Boolean
    fun clickNodeById(nodeId: Int): Boolean
    fun tapCoordinates(x: Int, y: Int): Boolean
    fun typeTextIntoFocused(text: String): Boolean
    fun openApp(appNameOrPackage: String): Boolean
    suspend fun captureCompressedScreenshotBase64(): String?
    fun showNumbersOverlay(snapshot: PrunedScreenSnapshot)
    fun hideNumbersOverlay()
    fun pauseVoiceListening()
    fun setSleepMode(sleeping: Boolean)
    fun showPill(state: PillVisualState, text: String, awaitingConfirmation: Boolean = false, autoHideMs: Long? = null)
    fun hidePill()
    fun speakFeedback(text: String)
    fun stopSpeaking()
}

class AgentOrchestrator(
    private val providerRepository: ProviderRepository,
    private val router: AiProviderRouter,
    private val executor: AccessibilityDeviceExecutor,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private var activeLoopJob: Job? = null
    private var confirmationTimeoutJob: Job? = null
    private var activeGoalForConfirmation: String = ""
    private var activeStepsForConfirmation: MutableList<AgentActionStep> = mutableListOf()

    fun onPartialSpeech(partialText: String) {
        if (LocalCommandParser.isEmergencyKillSwitch(partialText)) {
            triggerKillSwitch()
            return
        }
        executor.showPill(
            state = PillVisualState.LISTENING,
            text = partialText,
            awaitingConfirmation = false,
            autoHideMs = CONFIRMATION_SILENCE_TIMEOUT_MS
        )
    }

    fun handleSpokenOrSimulatedCommand(
        rawCommand: String,
        enforceWakePhrase: Boolean = false,
        smartMode: SmartListeningMode = SmartListeningMode.NORMAL
    ) {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) return

        val inQuietOrSleep = smartMode == SmartListeningMode.MEDIA_QUIET || smartMode == SmartListeningMode.USER_SLEEP

        // Emergency kill-switch always executes immediately in Normal mode (and if wake phrase not gating media audio)
        if (!inQuietOrSleep && LocalCommandParser.isEmergencyKillSwitch(trimmed)) {
            triggerKillSwitch()
            return
        }

        val currentPending = VoiceAgentRuntimeHub.pendingConfirmation.value
        if (currentPending != null) {
            val confirmationDecision = LocalCommandParser.parseConfirmationResponse(trimmed)
            if (confirmationDecision == LocalCommandResult.ConfirmYes) {
                respondToConfirmation(approved = true)
                return
            } else if (confirmationDecision == LocalCommandResult.ConfirmNo) {
                respondToConfirmation(approved = false)
                return
            }
        }

        scope.launch {
            val settings = providerRepository.getSettings()
            val mustRequireWakePhrase = inQuietOrSleep || (enforceWakePhrase && settings.wakePhraseRequired)

            val cleanedCommand = LocalCommandParser.extractCommandAfterWakePhrase(
                raw = trimmed,
                wakePhraseRequired = mustRequireWakePhrase,
                wakePhrase = settings.wakePhrase,
                awaitingConfirmation = currentPending != null
            ) ?: return@launch

            val localCmd = LocalCommandParser.parseLocalCommand(cleanedCommand)
            if (localCmd != null) {
                executeLocalCommand(localCmd, settings.confirmHighRiskActionsOnly)
                return@launch
            }

            startAiLoop(cleanedCommand, existingSteps = mutableListOf())
        }
    }

    fun triggerKillSwitch() {
        activeLoopJob?.cancel()
        activeLoopJob = null
        confirmationTimeoutJob?.cancel()
        confirmationTimeoutJob = null
        VoiceAgentRuntimeHub.setPendingConfirmation(null)
        executor.stopSpeaking()

        VoiceAgentRuntimeHub.appendLog(
            tier = ExecutionTier.KILL_SWITCH,
            title = "Kill-Switch Triggered",
            detail = "Immediately aborted active AI loop and pending confirmations offline."
        )
        executor.showPill(
            state = PillVisualState.ACTION_CONFIRMATION,
            text = "Stopped",
            autoHideMs = COMPLETION_AUTO_HIDE_MS
        )
        executor.speakFeedback("Stopped")
    }

    fun respondToConfirmation(approved: Boolean) {
        val pending = VoiceAgentRuntimeHub.pendingConfirmation.value ?: return
        confirmationTimeoutJob?.cancel()
        confirmationTimeoutJob = null
        VoiceAgentRuntimeHub.setPendingConfirmation(null)

        if (!approved) {
            VoiceAgentRuntimeHub.appendLog(
                tier = ExecutionTier.SAFETY_GUARDRAIL,
                title = "Action Cancelled",
                detail = "User declined: \"${pending.prompt}\""
            )
            executor.showPill(
                state = PillVisualState.ACTION_CONFIRMATION,
                text = "Cancelled",
                autoHideMs = COMPLETION_AUTO_HIDE_MS
            )
            executor.speakFeedback("Cancelled")
            return
        }

        VoiceAgentRuntimeHub.appendLog(
            tier = ExecutionTier.SAFETY_GUARDRAIL,
            title = "Confirmed by User",
            detail = "Executing confirmed action: ${pending.prompt}"
        )

        val planned = pending.plannedToolCall
        if (planned != null) {
            activeLoopJob?.cancel()
            activeLoopJob = scope.launch {
                val outcomeText = executeToolCallDirectly(planned)
                activeStepsForConfirmation.add(
                    AgentActionStep(
                        stepNumber = activeStepsForConfirmation.size + 1,
                        toolName = toolNameOf(planned),
                        argsSummary = "confirmed",
                        outcome = outcomeText
                    )
                )
                executor.showPill(
                    state = PillVisualState.ACTION_CONFIRMATION,
                    text = outcomeText,
                    autoHideMs = COMPLETION_AUTO_HIDE_MS
                )
                executor.speakFeedback(outcomeText)
            }
        } else {
            activeStepsForConfirmation.add(
                AgentActionStep(
                    stepNumber = activeStepsForConfirmation.size + 1,
                    toolName = "ask_user_confirmation",
                    argsSummary = pending.prompt,
                    outcome = "User said Yes"
                )
            )
            startAiLoop(activeGoalForConfirmation, activeStepsForConfirmation)
        }
    }

    private fun executeLocalCommand(cmd: LocalCommandResult, confirmHighRiskOnly: Boolean = true) {
        when (cmd) {
            LocalCommandResult.EmergencyStop -> triggerKillSwitch()
            LocalCommandResult.ConfirmYes -> respondToConfirmation(true)
            LocalCommandResult.ConfirmNo -> respondToConfirmation(false)
            LocalCommandResult.EnterSleepMode -> {
                executor.setSleepMode(true)
                finishLocal("Sleep mode (wake phrase only)", "Entered quiet sleep mode — say wake phrase or 'Wake up'")
            }
            LocalCommandResult.WakeUp -> {
                executor.setSleepMode(false)
                finishLocal("Listening resumed", "Resumed continuous hands-free Normal mode")
            }
            LocalCommandResult.GoBack -> {
                executor.performSystemAction("back")
                finishLocal("Going back", "GLOBAL_ACTION_BACK (0ms, $0)")
            }
            LocalCommandResult.GoHome -> {
                executor.performSystemAction("home")
                finishLocal("Home", "GLOBAL_ACTION_HOME (0ms, $0)")
            }
            LocalCommandResult.RecentApps -> {
                executor.performSystemAction("recents")
                finishLocal("Recent apps", "GLOBAL_ACTION_RECENTS (0ms, $0)")
            }
            LocalCommandResult.OpenNotifications -> {
                executor.performSystemAction("notifications")
                finishLocal("Notifications", "GLOBAL_ACTION_NOTIFICATIONS (0ms, $0)")
            }
            LocalCommandResult.ScrollDown -> {
                executor.performScroll("down")
                finishLocal("Scrolled down", "dispatchGesture scroll down (0ms, $0)")
            }
            LocalCommandResult.ScrollUp -> {
                executor.performScroll("up")
                finishLocal("Scrolled up", "dispatchGesture scroll up (0ms, $0)")
            }
            LocalCommandResult.VolumeUp -> {
                executor.adjustVolume(directionUp = true)
                finishLocal("Volume up", "AudioManager ADJUST_RAISE (0ms, $0)")
            }
            LocalCommandResult.VolumeDown -> {
                executor.adjustVolume(directionUp = false)
                finishLocal("Volume down", "AudioManager ADJUST_LOWER (0ms, $0)")
            }
            LocalCommandResult.LockScreen -> {
                val ok = executor.performSystemAction("lock_screen")
                val msg = if (ok) "Locking screen" else "Lock screen requires Android 9+"
                finishLocal(msg, "GLOBAL_ACTION_LOCK_SCREEN (0ms, $0)")
            }
            LocalCommandResult.ShowNumbers -> {
                val snapshot = executor.capturePrunedScreen()
                if (snapshot.isProtectedScreen) {
                    showProtectedBlocked(snapshot.protectedReason)
                    return
                }
                executor.showNumbersOverlay(snapshot)
                finishLocal(
                    "Showing ${snapshot.nodes.size} numbers",
                    "Numbers Mode ON (${snapshot.nodes.size} clickable targets)"
                )
            }
            LocalCommandResult.HideNumbers -> {
                executor.hideNumbersOverlay()
                finishLocal("Numbers hidden", "Numbers Mode OFF")
            }
            is LocalCommandResult.TapNumber -> {
                val snapshot = executor.capturePrunedScreen()
                val target = VoiceAgentRuntimeHub.numberedNodes.value.firstOrNull { it.id == cmd.number }
                    ?: snapshot.nodes.firstOrNull { it.id == cmd.number }
                val verdict = SafetyGuardrail.evaluate(
                    toolCall = AgentToolCall.ClickNode(cmd.number),
                    screenSnapshot = snapshot,
                    userGoal = "Tap ${cmd.number}",
                    targetNode = target,
                    confirmHighRiskOnly = confirmHighRiskOnly
                )
                when (verdict) {
                    is GuardrailVerdict.BlockedProtectedScreen -> showProtectedBlocked(verdict.reason)
                    is GuardrailVerdict.RequiresConfirmation -> requestUserConfirmation(
                        prompt = verdict.prompt,
                        plannedTool = AgentToolCall.ClickNode(cmd.number),
                        userGoal = "Tap ${cmd.number}",
                        steps = mutableListOf()
                    )
                    GuardrailVerdict.Allowed -> {
                        val tapped = executor.clickNodeById(cmd.number)
                        val label = target?.label?.takeIf { it != "unlabeled" } ?: "#${cmd.number}"
                        if (tapped) {
                            finishLocal("Tapped $label", "Tier 1 Tap #${cmd.number} ($label)")
                        } else {
                            executor.showPill(
                                state = PillVisualState.WARNING_ERROR,
                                text = "Number ${cmd.number} not found",
                                autoHideMs = COMPLETION_AUTO_HIDE_MS
                            )
                            VoiceAgentRuntimeHub.appendLog(
                                tier = ExecutionTier.TIER_1_OFFLINE,
                                title = "Tap #${cmd.number} missed",
                                detail = "No clickable node matched #${cmd.number}",
                                isWarning = true
                            )
                        }
                    }
                }
            }
            LocalCommandResult.StopListening -> {
                executor.pauseVoiceListening()
                finishLocal("Listening stopped", "Silent microphone listener stopped offline")
            }
        }
    }

    private fun finishLocal(pillText: String, logDetail: String) {
        VoiceAgentRuntimeHub.appendLog(
            tier = ExecutionTier.TIER_1_OFFLINE,
            title = pillText,
            detail = logDetail
        )
        executor.showPill(
            state = PillVisualState.ACTION_CONFIRMATION,
            text = pillText,
            autoHideMs = COMPLETION_AUTO_HIDE_MS
        )
        executor.speakFeedback(pillText)
    }

    private fun startAiLoop(
        userGoal: String,
        existingSteps: MutableList<AgentActionStep>
    ) {
        activeLoopJob?.cancel()
        activeGoalForConfirmation = userGoal
        activeStepsForConfirmation = existingSteps

        activeLoopJob = scope.launch {
            try {
                val providers = providerRepository.getProviders()
                val confirmHighRiskOnly = providerRepository.getSettings().confirmHighRiskActionsOnly
                val steps = existingSteps.toMutableList()
                var forceVisionNext = false

                for (stepIdx in (steps.size + 1)..MAX_AI_STEPS) {
                    val snapshot = executor.capturePrunedScreen()
                    if (snapshot.isProtectedScreen) {
                        showProtectedBlocked(snapshot.protectedReason)
                        return@launch
                    }

                    val needVision = forceVisionNext || !snapshot.hasUsefulLabels
                    forceVisionNext = false

                    val screenshotBase64 = if (needVision) {
                        executor.showPill(
                            state = PillVisualState.ACTION_CONFIRMATION,
                            text = "Inspecting screen…",
                            autoHideMs = CONFIRMATION_SILENCE_TIMEOUT_MS
                        )
                        executor.captureCompressedScreenshotBase64()
                    } else {
                        executor.showPill(
                            state = PillVisualState.ACTION_CONFIRMATION,
                            text = "Thinking…",
                            autoHideMs = CONFIRMATION_SILENCE_TIMEOUT_MS
                        )
                        null
                    }

                    val routeWithVision = screenshotBase64 != null
                    VoiceAgentRuntimeHub.appendLog(
                        tier = ExecutionTier.TIER_2_AI,
                        title = "Step $stepIdx · ${if (routeWithVision) "Vision" else "Text"} (${snapshot.estimatedTokens} tok)",
                        detail = "Goal: \"$userGoal\" · ${snapshot.nodes.size} pruned nodes · window=${steps.takeLast(3).size}"
                    )

                    val outcome = router.routeStep(
                        providers = providers,
                        userGoal = userGoal,
                        screenSnapshot = snapshot,
                        recentSteps = steps.takeLast(3),
                        screenshotBase64Jpeg = screenshotBase64,
                        requireVision = routeWithVision,
                        onFailover = { from, to, reason, cooldownSec ->
                            val banner = when {
                                cooldownSec != null && to != null -> "${from.name} busy, switching to ${to.name}"
                                cooldownSec != null -> "${from.name} rate limited (${cooldownSec}s)"
                                to != null -> "${from.name} error, trying ${to.name}"
                                else -> "${from.name}: $reason"
                            }
                            val cooldownNote = cooldownSec?.let { " · ${it}s cooldown (429/503)" } ?: " · no cooldown applied"
                            VoiceAgentRuntimeHub.appendLog(
                                tier = ExecutionTier.FAILOVER,
                                title = banner,
                                detail = "${from.name} ($reason)$cooldownNote",
                                isWarning = true
                            )
                            executor.showPill(
                                state = PillVisualState.WARNING_ERROR,
                                text = banner.take(64),
                                autoHideMs = 3500L
                            )
                        }
                    )

                    when (outcome) {
                        is RouterOutcome.AllProvidersExhausted -> {
                            val simulatedGuardrailPrompt = SafetyGuardrail.requiresConfirmationForHighRiskIntent(
                                userGoal = userGoal,
                                confirmHighRiskOnly = confirmHighRiskOnly
                            )
                            if (outcome.reason.contains("No enabled", ignoreCase = true) && simulatedGuardrailPrompt != null) {
                                requestUserConfirmation(
                                    prompt = simulatedGuardrailPrompt,
                                    plannedTool = AgentToolCall.TaskComplete("Confirmed: $userGoal"),
                                    userGoal = userGoal,
                                    steps = steps
                                )
                                return@launch
                            }

                            VoiceAgentRuntimeHub.appendLog(
                                tier = ExecutionTier.FAILOVER,
                                title = "AI Request Failed",
                                detail = outcome.reason,
                                isWarning = true
                            )
                            executor.showPill(
                                state = PillVisualState.WARNING_ERROR,
                                text = outcome.reason.take(64),
                                autoHideMs = 4000L
                            )
                            executor.speakFeedback("Request failed")
                            return@launch
                        }

                        is RouterOutcome.ToolSelected -> {
                            val tool = outcome.toolCall
                            VoiceAgentRuntimeHub.appendLog(
                                tier = ExecutionTier.TIER_2_AI,
                                title = "${outcome.provider.name} -> ${toolNameOf(tool)}",
                                detail = describeTool(tool)
                            )

                            if (tool is AgentToolCall.TakeScreenshot) {
                                forceVisionNext = true
                                steps.add(
                                    AgentActionStep(stepIdx, "take_screenshot", "", "Requested vision screenshot")
                                )
                                continue
                            }

                            if (tool is AgentToolCall.TaskComplete) {
                                val summary = tool.summary.ifBlank { "Done" }
                                executor.showPill(
                                    state = PillVisualState.ACTION_CONFIRMATION,
                                    text = summary,
                                    autoHideMs = COMPLETION_AUTO_HIDE_MS
                                )
                                executor.speakFeedback(summary)
                                return@launch
                            }

                            val verdict = SafetyGuardrail.evaluate(
                                toolCall = tool,
                                screenSnapshot = snapshot,
                                userGoal = userGoal,
                                confirmHighRiskOnly = confirmHighRiskOnly
                            )
                            when (verdict) {
                                is GuardrailVerdict.BlockedProtectedScreen -> {
                                    showProtectedBlocked(verdict.reason)
                                    return@launch
                                }
                                is GuardrailVerdict.RequiresConfirmation -> {
                                    val planned = if (tool is AgentToolCall.AskUserConfirmation) null else tool
                                    requestUserConfirmation(
                                        prompt = verdict.prompt,
                                        plannedTool = planned,
                                        userGoal = userGoal,
                                        steps = steps
                                    )
                                    return@launch
                                }
                                GuardrailVerdict.Allowed -> {
                                    val actionOutcome = executeToolCallDirectly(tool)
                                    steps.add(
                                        AgentActionStep(
                                            stepNumber = stepIdx,
                                            toolName = toolNameOf(tool),
                                            argsSummary = describeTool(tool),
                                            outcome = actionOutcome
                                        )
                                    )
                                    executor.showPill(
                                        state = PillVisualState.ACTION_CONFIRMATION,
                                        text = actionOutcome,
                                        autoHideMs = CONFIRMATION_SILENCE_TIMEOUT_MS
                                    )
                                    delay(650L)
                                }
                            }
                        }
                    }
                }

                executor.showPill(
                    state = PillVisualState.ACTION_CONFIRMATION,
                    text = "Finished steps",
                    autoHideMs = COMPLETION_AUTO_HIDE_MS
                )
            } catch (_: CancellationException) {
                // Immediately stopped by emergency kill-switch
            }
        }
    }

    private fun requestUserConfirmation(
        prompt: String,
        plannedTool: AgentToolCall?,
        userGoal: String,
        steps: MutableList<AgentActionStep>
    ) {
        activeGoalForConfirmation = userGoal
        activeStepsForConfirmation = steps
        VoiceAgentRuntimeHub.setPendingConfirmation(
            PendingConfirmation(prompt = prompt, plannedToolCall = plannedTool)
        )
        VoiceAgentRuntimeHub.appendLog(
            tier = ExecutionTier.SAFETY_GUARDRAIL,
            title = "Confirmation Required",
            detail = prompt
        )
        executor.showPill(
            state = PillVisualState.ACTION_CONFIRMATION,
            text = prompt,
            awaitingConfirmation = true,
            autoHideMs = CONFIRMATION_SILENCE_TIMEOUT_MS
        )
        executor.speakFeedback(prompt)

        confirmationTimeoutJob?.cancel()
        confirmationTimeoutJob = scope.launch {
            delay(CONFIRMATION_SILENCE_TIMEOUT_MS)
            if (VoiceAgentRuntimeHub.pendingConfirmation.value != null) {
                VoiceAgentRuntimeHub.setPendingConfirmation(null)
                executor.hidePill()
                VoiceAgentRuntimeHub.appendLog(
                    tier = ExecutionTier.SAFETY_GUARDRAIL,
                    title = "Confirmation Timed Out",
                    detail = "15s silence reached; action safely cancelled."
                )
            }
        }
    }

    private fun showProtectedBlocked(reason: String?) {
        val msg = reason ?: "Protected PIN/password screen"
        VoiceAgentRuntimeHub.appendLog(
            tier = ExecutionTier.SAFETY_GUARDRAIL,
            title = "Protected Screen Blocked",
            detail = msg,
            isWarning = true
        )
        executor.showPill(
            state = PillVisualState.WARNING_ERROR,
            text = "Protected screen — hands-free paused",
            autoHideMs = 3500L
        )
        executor.speakFeedback("Protected screen cannot be automated")
    }

    private fun executeToolCallDirectly(tool: AgentToolCall): String {
        return when (tool) {
            is AgentToolCall.ClickNode -> {
                if (executor.clickNodeById(tool.id)) "Tapped #${tool.id}" else "Could not tap #${tool.id}"
            }
            is AgentToolCall.TapCoordinates -> {
                if (executor.tapCoordinates(tool.x, tool.y)) "Tapped (${tool.x}, ${tool.y})" else "Tap failed"
            }
            is AgentToolCall.TypeText -> {
                if (executor.typeTextIntoFocused(tool.text)) "Typed text" else "No focused text field"
            }
            is AgentToolCall.Scroll -> {
                if (executor.performScroll(tool.direction)) "Scrolled ${tool.direction}" else "Scroll failed"
            }
            is AgentToolCall.OpenApp -> {
                if (executor.openApp(tool.appNameOrPackage)) "Opened ${tool.appNameOrPackage}" else "App not found: ${tool.appNameOrPackage}"
            }
            is AgentToolCall.GlobalAction -> {
                if (executor.performSystemAction(tool.action)) "Executed ${tool.action}" else "Action unavailable"
            }
            AgentToolCall.TakeScreenshot -> "Captured screenshot"
            is AgentToolCall.AskUserConfirmation -> tool.message
            is AgentToolCall.TaskComplete -> tool.summary
        }
    }

    private fun toolNameOf(tool: AgentToolCall): String = when (tool) {
        is AgentToolCall.ClickNode -> "click_node"
        is AgentToolCall.TapCoordinates -> "tap_coordinates"
        is AgentToolCall.TypeText -> "type_text"
        is AgentToolCall.Scroll -> "scroll"
        is AgentToolCall.OpenApp -> "open_app"
        is AgentToolCall.GlobalAction -> "global_action"
        AgentToolCall.TakeScreenshot -> "take_screenshot"
        is AgentToolCall.AskUserConfirmation -> "ask_user_confirmation"
        is AgentToolCall.TaskComplete -> "task_complete"
    }

    private fun describeTool(tool: AgentToolCall): String = when (tool) {
        is AgentToolCall.ClickNode -> "id=${tool.id}"
        is AgentToolCall.TapCoordinates -> "x=${tool.x}, y=${tool.y}"
        is AgentToolCall.TypeText -> "\"${tool.text.take(40)}\""
        is AgentToolCall.Scroll -> "direction=${tool.direction}"
        is AgentToolCall.OpenApp -> "app=${tool.appNameOrPackage}"
        is AgentToolCall.GlobalAction -> "action=${tool.action}"
        AgentToolCall.TakeScreenshot -> "vision fallback"
        is AgentToolCall.AskUserConfirmation -> tool.message
        is AgentToolCall.TaskComplete -> tool.summary
    }

    fun release() {
        activeLoopJob?.cancel()
        confirmationTimeoutJob?.cancel()
    }

    companion object {
        const val MAX_AI_STEPS = 6
        const val COMPLETION_AUTO_HIDE_MS = 2_000L
        const val CONFIRMATION_SILENCE_TIMEOUT_MS = 15_000L
    }
}

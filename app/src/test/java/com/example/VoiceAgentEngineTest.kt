package com.example

import com.example.ai.AiProviderRouter
import com.example.ai.OpenAiCompatibleClient
import com.example.data.AgentToolCall
import com.example.data.AiProviderConfig
import com.example.data.ModelPresets
import com.example.data.ProviderRuntimeStatus
import com.example.data.PrunedScreenSnapshot
import com.example.data.UiNodeSnapshot
import com.example.engine.GuardrailVerdict
import com.example.engine.LocalCommandParser
import com.example.engine.LocalCommandResult
import com.example.engine.SafetyGuardrail
import com.example.engine.UiTreePruner
import com.example.voice.SilentAudioVadRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAgentEngineTest {

    @Test
    fun localCommandParser_handlesTier1SleepWakeAndSmartWakePhrase() {
        assertTrue(LocalCommandParser.isEmergencyKillSwitch("Stop"))
        assertTrue(LocalCommandParser.isEmergencyKillSwitch("Cancel"))
        assertEquals(LocalCommandResult.EnterSleepMode, LocalCommandParser.parseLocalCommand("Sleep"))
        assertEquals(LocalCommandResult.EnterSleepMode, LocalCommandParser.parseLocalCommand("Pause listening"))
        assertEquals(LocalCommandResult.WakeUp, LocalCommandParser.parseLocalCommand("Wake up"))
        assertEquals(LocalCommandResult.GoBack, LocalCommandParser.parseLocalCommand("Go back"))
        assertEquals(LocalCommandResult.ShowNumbers, LocalCommandParser.parseLocalCommand("Show numbers"))
        assertEquals(LocalCommandResult.HideNumbers, LocalCommandParser.parseLocalCommand("Hide numbers"))
        assertEquals(LocalCommandResult.TapNumber(12), LocalCommandParser.parseLocalCommand("Tap twelve"))

        // During media/quiet mode (wakePhraseRequired = true), random video speech is ignored
        assertNull(
            LocalCommandParser.extractCommandAfterWakePhrase(
                raw = "subscribe to our channel and go back",
                wakePhraseRequired = true,
                wakePhrase = "Hey Assistant",
                awaitingConfirmation = false
            )
        )
        // Speaking the wake phrase passes through cleanly
        assertEquals(
            "scroll down",
            LocalCommandParser.extractCommandAfterWakePhrase(
                raw = "Hey Assistant scroll down",
                wakePhraseRequired = true,
                wakePhrase = "Hey Assistant",
                awaitingConfirmation = false
            )
        )
        // Saying "Wake up" always resumes normal mode
        assertEquals(
            "wake up",
            LocalCommandParser.extractCommandAfterWakePhrase(
                raw = "Wake up",
                wakePhraseRequired = true,
                wakePhrase = "Hey Assistant",
                awaitingConfirmation = false
            )
        )
    }

    @Test
    fun cooldownRules_onlyTriggerOnHttp429And503AndRecordExactErrorsOtherwise() {
        assertTrue(OpenAiCompatibleClient.shouldTriggerCooldown(429))
        assertTrue(OpenAiCompatibleClient.shouldTriggerCooldown(503))
        assertFalse(OpenAiCompatibleClient.shouldTriggerCooldown(400))
        assertFalse(OpenAiCompatibleClient.shouldTriggerCooldown(401))
        assertFalse(OpenAiCompatibleClient.shouldTriggerCooldown(403))
        assertFalse(OpenAiCompatibleClient.shouldTriggerCooldown(404))
        assertFalse(OpenAiCompatibleClient.shouldTriggerCooldown(500))

        var fakeNow = 1_000_000L
        val router = AiProviderRouter(nowProvider = { fakeNow })
        val providers = listOf(
            AiProviderConfig("groq", "Groq", "https://api.groq.com/openai/v1", "sk-1", "openai/gpt-oss-120b", false),
            AiProviderConfig("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "sk-2", "google/gemini-2.0-flash-exp:free", true)
        )

        // 401 unauthorized must show ERROR status with exact HTTP code and 0s cooldown
        router.recordNonCooldownError("groq", 401, "Invalid API key")
        val after401 = router.computeStatuses(providers)
        assertEquals(ProviderRuntimeStatus.ERROR, after401[0].status)
        assertEquals(0L, after401[0].cooldownRemainingSeconds)
        assertEquals("HTTP 401: Invalid API key", after401[0].lastError?.formattedSummary)
        assertEquals(ProviderRuntimeStatus.ACTIVE, after401[1].status)

        // Reset clears error
        router.clearAllCooldowns()
        assertEquals(ProviderRuntimeStatus.ACTIVE, router.computeStatuses(providers)[0].status)

        // Explicit 429 triggers cooldown
        router.markProviderCooldown("groq", 60L)
        val after429 = router.computeStatuses(providers)
        assertEquals(ProviderRuntimeStatus.COOLDOWN, after429[0].status)
        assertEquals(60L, after429[0].cooldownRemainingSeconds)
        assertEquals(ProviderRuntimeStatus.ACTIVE, after429[1].status)

        fakeNow += 61_000L
        assertEquals(ProviderRuntimeStatus.ACTIVE, router.computeStatuses(providers)[0].status)
    }

    @Test
    fun modelPresets_matchGroqOpenRouterAndNvidiaCatalog() {
        assertEquals(
            listOf("openai/gpt-oss-120b", "llama-3.3-70b-versatile", "llama-3.1-8b-instant"),
            ModelPresets.presetsForProvider("Groq", "https://api.groq.com/openai/v1")
        )
        assertEquals(
            listOf("google/gemini-2.0-flash-exp:free", "meta-llama/llama-3.3-70b-instruct:free"),
            ModelPresets.presetsForProvider("OpenRouter", "https://openrouter.ai/api/v1")
        )
        assertEquals(
            listOf("meta/llama-3.3-70b-instruct"),
            ModelPresets.presetsForProvider("NVIDIA NIM", "https://integrate.api.nvidia.com/v1")
        )
    }

    @Test
    fun silentVadRecorder_computesRmsAndValidWavHeaderAndSensitiveThresholds() {
        assertEquals(400.0, SilentAudioVadRecorder.SPEECH_START_RMS, 0.01)
        assertTrue(SilentAudioVadRecorder.TRAILING_SILENCE_FRAMES * 32 >= 1200)

        val silence = ShortArray(512) { 0 }
        val loud = ShortArray(512) { 4000 }
        assertEquals(0.0, SilentAudioVadRecorder.computeRms(silence), 0.01)
        assertEquals(4000.0, SilentAudioVadRecorder.computeRms(loud), 0.01)

        val pcm = ByteArray(100) { 1 }
        val wav = SilentAudioVadRecorder.encodePcmToWav(pcm)
        assertEquals(144, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    @Test
    fun reasoningModelConfig_usesHighMaxTokensAndStripsThinkTags() {
        assertTrue(OpenAiCompatibleClient.MIN_MAX_TOKENS >= 1024)
        val client = OpenAiCompatibleClient()
        assertEquals(
            "OK",
            client.stripThinkBlocks("<think>User asked me to reply with OK.</think>\nOK")
        )
        assertEquals(
            "Done",
            client.stripThinkBlocks("Done<think>unfinished thought")
        )
    }

    @Test
    fun safetyGuardrail_executesNormalActionsImmediatelyAndConfirmsHighRiskOnly() {
        val snapshot = PrunedScreenSnapshot(
            packageName = "com.whatsapp",
            isProtectedScreen = false,
            nodes = listOf(
                UiNodeSnapshot(1, "Send", "btn", clickable = true, editable = false, 10, 10, 100, 100),
                UiNodeSnapshot(2, "Call Mom", "btn", clickable = true, editable = false, 10, 120, 200, 200),
                UiNodeSnapshot(3, "Search YouTube", "inp", clickable = true, editable = true, 10, 220, 400, 300),
                UiNodeSnapshot(4, "Pay Now", "btn", clickable = true, editable = false, 10, 320, 300, 400),
                UiNodeSnapshot(5, "Send Money", "btn", clickable = true, editable = false, 10, 420, 300, 500),
                UiNodeSnapshot(6, "Uninstall", "btn", clickable = true, editable = false, 10, 520, 300, 600),
                UiNodeSnapshot(7, "Delete Account", "btn", clickable = true, editable = false, 10, 620, 300, 700),
                UiNodeSnapshot(8, "Change Password", "btn", clickable = true, editable = false, 10, 720, 300, 800)
            ),
            compactRepresentation = "1|btn|C|\"Send\"|[10,10,100,100]",
            estimatedTokens = 20
        )

        // Normal actions MUST execute immediately without confirmation
        assertEquals(GuardrailVerdict.Allowed, SafetyGuardrail.evaluate(AgentToolCall.TypeText("lo-fi music"), snapshot, "Search music"))
        assertEquals(GuardrailVerdict.Allowed, SafetyGuardrail.evaluate(AgentToolCall.ClickNode(1), snapshot, "Send message to Mom"))
        assertEquals(GuardrailVerdict.Allowed, SafetyGuardrail.evaluate(AgentToolCall.ClickNode(2), snapshot, "Call Mom"))
        assertEquals(GuardrailVerdict.Allowed, SafetyGuardrail.evaluate(AgentToolCall.ClickNode(3), snapshot, "Search YouTube"))
        assertEquals(GuardrailVerdict.Allowed, SafetyGuardrail.evaluate(AgentToolCall.OpenApp("YouTube"), snapshot, "Open YouTube"))

        // High-risk actions MUST prompt "Say Yes or Cancel" when confirmHighRiskOnly = true
        assertTrue(SafetyGuardrail.evaluate(AgentToolCall.ClickNode(4), snapshot, "Pay", confirmHighRiskOnly = true) is GuardrailVerdict.RequiresConfirmation)
        assertTrue(SafetyGuardrail.evaluate(AgentToolCall.ClickNode(5), snapshot, "Send Money", confirmHighRiskOnly = true) is GuardrailVerdict.RequiresConfirmation)
        assertTrue(SafetyGuardrail.evaluate(AgentToolCall.ClickNode(6), snapshot, "Uninstall", confirmHighRiskOnly = true) is GuardrailVerdict.RequiresConfirmation)
        assertTrue(SafetyGuardrail.evaluate(AgentToolCall.ClickNode(7), snapshot, "Delete Account", confirmHighRiskOnly = true) is GuardrailVerdict.RequiresConfirmation)
        assertTrue(SafetyGuardrail.evaluate(AgentToolCall.ClickNode(8), snapshot, "Change Password", confirmHighRiskOnly = true) is GuardrailVerdict.RequiresConfirmation)

        // When toggle is OFF, even high-risk clicks proceed directly
        assertEquals(GuardrailVerdict.Allowed, SafetyGuardrail.evaluate(AgentToolCall.ClickNode(4), snapshot, "Pay", confirmHighRiskOnly = false))

        // Token budget still strictly under 500 tokens
        val manyNodes = (1..60).map { id ->
            UiNodeSnapshot(id, "Button $id description", "btn", true, false, 0, id * 40, 1000, id * 40 + 36)
        }
        assertTrue(UiTreePruner.buildCompactRepresentation(manyNodes).length / 4 < 500)
    }
}

package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val Context.voiceAiDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "voice_ai_secure_prefs"
)

class ProviderRepository(
    context: Context,
    private val cryptoManager: CryptoManager = CryptoManager()
) {
    private val dataStore = context.applicationContext.voiceAiDataStore

    val providersFlow: Flow<List<AiProviderConfig>> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_PROVIDERS_JSON]
        if (raw.isNullOrBlank()) {
            defaultPresets()
        } else {
            deserializeProviders(raw).ifEmpty { defaultPresets() }
        }
    }

    val settingsFlow: Flow<AppSettingsPreferences> = dataStore.data.map { prefs ->
        val sttModeName = prefs[KEY_STT_ENGINE_MODE] ?: SttEngineMode.SILENT_AUDIO_WHISPER.name
        val sttMode = runCatching { SttEngineMode.valueOf(sttModeName) }
            .getOrDefault(SttEngineMode.SILENT_AUDIO_WHISPER)
        AppSettingsPreferences(
            wakePhrase = prefs[KEY_WAKE_PHRASE]?.takeIf { it.isNotBlank() } ?: "Hey Assistant",
            wakePhraseRequired = prefs[KEY_WAKE_PHRASE_REQUIRED] ?: false,
            continuousListeningEnabled = prefs[KEY_CONTINUOUS_LISTENING] ?: true,
            autoPauseDuringCalls = prefs[KEY_AUTO_PAUSE_CALLS] ?: true,
            wakePhraseOnlyDuringVideos = prefs[KEY_WAKE_DURING_VIDEOS] ?: true,
            zeroBeepSilentMode = prefs[KEY_ZERO_BEEP_MODE] ?: true,
            confirmHighRiskActionsOnly = prefs[KEY_CONFIRM_HIGH_RISK_ONLY] ?: true,
            sttEngineMode = sttMode
        )
    }

    suspend fun getProviders(): List<AiProviderConfig> = providersFlow.first()

    suspend fun getSettings(): AppSettingsPreferences = settingsFlow.first()

    suspend fun saveProviders(providers: List<AiProviderConfig>) {
        val serialized = serializeProviders(providers)
        dataStore.edit { prefs ->
            prefs[KEY_PROVIDERS_JSON] = serialized
        }
    }

    suspend fun upsertProvider(provider: AiProviderConfig) {
        val current = getProviders().toMutableList()
        val index = current.indexOfFirst { it.id == provider.id }
        val sanitized = provider.copy(
            id = provider.id.ifBlank { UUID.randomUUID().toString() },
            name = provider.name.trim(),
            baseUrl = provider.baseUrl.trim().trimEnd('/'),
            apiKey = provider.apiKey.trim(),
            modelId = provider.modelId.trim()
        )
        if (index >= 0) {
            current[index] = sanitized
        } else {
            current.add(sanitized)
        }
        saveProviders(current)
    }

    suspend fun updateProviderModel(providerId: String, newModelId: String) {
        val trimmed = newModelId.trim()
        if (trimmed.isEmpty()) return
        val updated = getProviders().map {
            if (it.id == providerId) it.copy(modelId = trimmed) else it
        }
        saveProviders(updated)
    }

    suspend fun deleteProvider(providerId: String) {
        val updated = getProviders().filterNot { it.id == providerId }
        saveProviders(updated)
    }

    suspend fun moveProvider(providerId: String, direction: Int) {
        val current = getProviders().toMutableList()
        val index = current.indexOfFirst { it.id == providerId }
        if (index < 0) return
        val targetIndex = (index + direction).coerceIn(0, current.lastIndex)
        if (targetIndex == index) return
        val item = current.removeAt(index)
        current.add(targetIndex, item)
        saveProviders(current)
    }

    suspend fun toggleProviderEnabled(providerId: String, enabled: Boolean) {
        val updated = getProviders().map {
            if (it.id == providerId) it.copy(enabled = enabled) else it
        }
        saveProviders(updated)
    }

    suspend fun setWakePhrase(phrase: String) {
        val cleaned = phrase.trim().ifBlank { "Hey Assistant" }
        dataStore.edit { prefs ->
            prefs[KEY_WAKE_PHRASE] = cleaned
        }
    }

    suspend fun setWakePhraseRequired(required: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_WAKE_PHRASE_REQUIRED] = required
        }
    }

    suspend fun setContinuousListeningEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_CONTINUOUS_LISTENING] = enabled
        }
    }

    suspend fun setAutoPauseDuringCalls(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_PAUSE_CALLS] = enabled
        }
    }

    suspend fun setWakePhraseOnlyDuringVideos(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_WAKE_DURING_VIDEOS] = enabled
        }
    }

    suspend fun setZeroBeepSilentMode(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_ZERO_BEEP_MODE] = enabled
        }
    }

    suspend fun setConfirmHighRiskActionsOnly(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_CONFIRM_HIGH_RISK_ONLY] = enabled
        }
    }

    suspend fun setSttEngineMode(mode: SttEngineMode) {
        dataStore.edit { prefs ->
            prefs[KEY_STT_ENGINE_MODE] = mode.name
        }
    }

    private fun serializeProviders(providers: List<AiProviderConfig>): String {
        val array = JSONArray()
        providers.forEach { p ->
            val obj = JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("baseUrl", p.baseUrl)
                put("encryptedApiKey", cryptoManager.encrypt(p.apiKey))
                put("modelId", p.modelId)
                put("supportsVision", p.supportsVision)
                put("enabled", p.enabled)
                put("isPreset", p.isPreset)
            }
            array.put(obj)
        }
        return array.toString()
    }

    private fun deserializeProviders(raw: String): List<AiProviderConfig> {
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        AiProviderConfig(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            name = obj.optString("name", "Custom Provider"),
                            baseUrl = obj.optString("baseUrl", ""),
                            apiKey = cryptoManager.decrypt(obj.optString("encryptedApiKey", "")),
                            modelId = obj.optString("modelId", ""),
                            supportsVision = obj.optBoolean("supportsVision", false),
                            enabled = obj.optBoolean("enabled", true),
                            isPreset = obj.optBoolean("isPreset", false)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            defaultPresets()
        }
    }

    companion object {
        private val KEY_PROVIDERS_JSON = stringPreferencesKey("encrypted_providers_json")
        private val KEY_WAKE_PHRASE_REQUIRED = booleanPreferencesKey("wake_phrase_required")
        private val KEY_WAKE_PHRASE = stringPreferencesKey("wake_phrase_text")
        private val KEY_CONTINUOUS_LISTENING = booleanPreferencesKey("continuous_listening_enabled")
        private val KEY_AUTO_PAUSE_CALLS = booleanPreferencesKey("auto_pause_during_calls")
        private val KEY_WAKE_DURING_VIDEOS = booleanPreferencesKey("wake_phrase_during_videos")
        private val KEY_ZERO_BEEP_MODE = booleanPreferencesKey("zero_beep_silent_mode")
        private val KEY_CONFIRM_HIGH_RISK_ONLY = booleanPreferencesKey("confirm_high_risk_actions_only")
        private val KEY_STT_ENGINE_MODE = stringPreferencesKey("stt_engine_mode")

        fun defaultPresets(): List<AiProviderConfig> = listOf(
            AiProviderConfig(
                id = "preset_groq",
                name = "Groq",
                baseUrl = "https://api.groq.com/openai/v1",
                apiKey = "",
                modelId = ModelPresets.GROQ_MODELS.first(),
                supportsVision = false,
                enabled = true,
                isPreset = true
            ),
            AiProviderConfig(
                id = "preset_openrouter",
                name = "OpenRouter",
                baseUrl = "https://openrouter.ai/api/v1",
                apiKey = "",
                modelId = ModelPresets.OPENROUTER_MODELS.first(),
                supportsVision = true,
                enabled = true,
                isPreset = true
            ),
            AiProviderConfig(
                id = "preset_nvidia_nim",
                name = "NVIDIA NIM",
                baseUrl = "https://integrate.api.nvidia.com/v1",
                apiKey = "",
                modelId = ModelPresets.NVIDIA_NIM_MODELS.first(),
                supportsVision = false,
                enabled = true,
                isPreset = true
            )
        )
    }
}

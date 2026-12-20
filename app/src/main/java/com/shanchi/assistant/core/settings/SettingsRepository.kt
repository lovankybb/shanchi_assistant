package com.shanchi.assistant.core.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.shanchi.assistant.BuildConfig
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.BubbleDisplayMode
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.core.model.LlmProviderType
import com.shanchi.assistant.core.model.MemorySessionTimeout
import com.shanchi.assistant.core.model.SttMode
import com.shanchi.assistant.core.model.TtsMode
import com.shanchi.assistant.core.model.WakeWordModelMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.shanchiDataStore: DataStore<Preferences> by preferencesDataStore(name = "shanchi_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val PROVIDER_TYPE = stringPreferencesKey("provider_type")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val OPENAI_BASE_URL = stringPreferencesKey("openai_base_url")
        val OPENAI_API_KEY = stringPreferencesKey("openai_api_key")
        val OPENAI_MODEL = stringPreferencesKey("openai_model")
        val SPEECH_LANGUAGE = stringPreferencesKey("speech_language")
        val STT_MODE = stringPreferencesKey("stt_mode")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val TTS_MODE = stringPreferencesKey("tts_mode")
        val CLOUD_TTS_VOICE = stringPreferencesKey("cloud_tts_voice")
        val PREFER_LOCAL_ROUTER = booleanPreferencesKey("prefer_local_router")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val WAKE_WORD_BACKGROUND_ENABLED = booleanPreferencesKey("wake_word_background_enabled")
        val WAKE_WORD_MODEL_MODE = stringPreferencesKey("wake_word_model_mode")
        val WAKE_WORD_BEEP_ENABLED = booleanPreferencesKey("wake_word_beep_enabled")
        val COMMAND_SILENCE_TIMEOUT_MS = longPreferencesKey("command_silence_timeout_ms")
        val COMMAND_MAX_DURATION_MS = longPreferencesKey("command_max_duration_ms")
        val COMMAND_NO_SPEECH_TIMEOUT_MS = longPreferencesKey("command_no_speech_timeout_ms")
        val BUBBLE_STYLE = stringPreferencesKey("bubble_style")
        val BUBBLE_DISPLAY_MODE = stringPreferencesKey("bubble_display_mode")
        val BUBBLE_SIZE_SCALE = floatPreferencesKey("bubble_size_scale")
        val CONVERSATION_MEMORY_ENABLED = booleanPreferencesKey("conversation_memory_enabled")
        val MEMORY_SESSION_TIMEOUT = stringPreferencesKey("memory_session_timeout")
        val CONTINUOUS_FOLLOW_UP_ENABLED = booleanPreferencesKey("continuous_follow_up_enabled")
        val CUSTOM_VN_WAKE_VARIANTS = stringPreferencesKey("custom_vn_wake_variants")
        val CUSTOM_EN_WAKE_VARIANTS = stringPreferencesKey("custom_en_wake_variants")
        val WAKE_MIN_AUDIO_PEAK = intPreferencesKey("wake_min_audio_peak")
    }

    val configFlow: Flow<AssistantConfig> = context.shanchiDataStore.data.map { prefs ->
        val provider = prefs[Keys.PROVIDER_TYPE]
            ?.let { runCatching { LlmProviderType.valueOf(it) }.getOrNull() }
            ?: LlmProviderType.GEMINI

        val storedGeminiKey = prefs[Keys.GEMINI_API_KEY].orEmpty()
        val storedOpenAiKey = prefs[Keys.OPENAI_API_KEY].orEmpty()

        val sttMode = prefs[Keys.STT_MODE]
            ?.let { runCatching { SttMode.valueOf(it) }.getOrNull() }
            ?: SttMode.AUTO

        val ttsMode = prefs[Keys.TTS_MODE]
            ?.let { runCatching { TtsMode.valueOf(it) }.getOrNull() }
            ?: TtsMode.AUTO

        val wakeWordModelMode = prefs[Keys.WAKE_WORD_MODEL_MODE]
            ?.let { runCatching { WakeWordModelMode.valueOf(it) }.getOrNull() }
            ?: WakeWordModelMode.AUTO

        val bubbleStyle = prefs[Keys.BUBBLE_STYLE]
            ?.let { runCatching { BubbleStyle.valueOf(it) }.getOrNull() }
            ?: BubbleStyle.CORGI

        val bubbleDisplayMode = prefs[Keys.BUBBLE_DISPLAY_MODE]
            ?.let { runCatching { BubbleDisplayMode.valueOf(it) }.getOrNull() }
            ?: BubbleDisplayMode.DEFAULT

        val bubbleSizeScale = AssistantConfig.clampBubbleSizeScale(
            prefs[Keys.BUBBLE_SIZE_SCALE] ?: AssistantConfig.DEFAULT_BUBBLE_SIZE_SCALE
        )

        val memorySessionTimeout = prefs[Keys.MEMORY_SESSION_TIMEOUT]
            ?.let { runCatching { MemorySessionTimeout.valueOf(it) }.getOrNull() }
            ?: MemorySessionTimeout.MINUTES_15

        AssistantConfig(
            providerType = provider,
            geminiApiKey = storedGeminiKey.ifBlank { BuildConfig.DEFAULT_GEMINI_API_KEY },
            geminiModel = AssistantConfig.normalizeGeminiModel(prefs[Keys.GEMINI_MODEL]),
            openAiBaseUrl = prefs[Keys.OPENAI_BASE_URL].orEmpty().ifBlank { "https://api.openai.com/v1" },
            openAiApiKey = storedOpenAiKey.ifBlank { BuildConfig.DEFAULT_OPENAI_API_KEY },
            openAiModel = prefs[Keys.OPENAI_MODEL].orEmpty().ifBlank { "gpt-4o-mini" },
            speechLanguage = prefs[Keys.SPEECH_LANGUAGE].orEmpty().ifBlank { "vi-VN" },
            sttMode = sttMode,
            ttsEnabled = prefs[Keys.TTS_ENABLED] ?: true,
            ttsMode = ttsMode,
            cloudTtsVoice = prefs[Keys.CLOUD_TTS_VOICE].orEmpty().ifBlank { AssistantConfig.DEFAULT_CLOUD_TTS_VOICE },
            preferLocalRouter = prefs[Keys.PREFER_LOCAL_ROUTER] ?: true,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            wakeWordBackgroundEnabled = prefs[Keys.WAKE_WORD_BACKGROUND_ENABLED] ?: true,
            wakeWordModelMode = wakeWordModelMode,
            wakeWordBeepEnabled = prefs[Keys.WAKE_WORD_BEEP_ENABLED] ?: true,
            commandSilenceTimeoutMs = AssistantConfig.clampSilenceTimeoutMs(
                prefs[Keys.COMMAND_SILENCE_TIMEOUT_MS] ?: AssistantConfig.DEFAULT_COMMAND_SILENCE_MS
            ),
            commandMaxDurationMs = AssistantConfig.clampMaxDurationMs(
                prefs[Keys.COMMAND_MAX_DURATION_MS] ?: AssistantConfig.DEFAULT_COMMAND_MAX_DURATION_MS
            ),
            commandNoSpeechTimeoutMs = AssistantConfig.clampNoSpeechTimeoutMs(
                prefs[Keys.COMMAND_NO_SPEECH_TIMEOUT_MS] ?: AssistantConfig.DEFAULT_COMMAND_NO_SPEECH_MS
            ),
            bubbleStyle = bubbleStyle,
            bubbleDisplayMode = bubbleDisplayMode,
            bubbleSizeScale = bubbleSizeScale,
            conversationMemoryEnabled = prefs[Keys.CONVERSATION_MEMORY_ENABLED] ?: true,
            memorySessionTimeout = memorySessionTimeout,
            continuousFollowUpEnabled = prefs[Keys.CONTINUOUS_FOLLOW_UP_ENABLED] ?: true,
            customVnWakeVariants = decodeVariants(prefs[Keys.CUSTOM_VN_WAKE_VARIANTS]),
            customEnWakeVariants = decodeVariants(prefs[Keys.CUSTOM_EN_WAKE_VARIANTS]),
            wakeMinAudioPeak = AssistantConfig.clampWakeMinAudioPeak(
                prefs[Keys.WAKE_MIN_AUDIO_PEAK] ?: AssistantConfig.DEFAULT_WAKE_MIN_AUDIO_PEAK
            )
        )
    }

    suspend fun currentConfig(): AssistantConfig = configFlow.first()

    suspend fun updateConfig(transform: (AssistantConfig) -> AssistantConfig) {
        val updated = transform(currentConfig())
        context.shanchiDataStore.edit { prefs ->
            prefs[Keys.PROVIDER_TYPE] = updated.providerType.name
            prefs[Keys.GEMINI_API_KEY] = updated.geminiApiKey.trim()
            prefs[Keys.GEMINI_MODEL] = AssistantConfig.normalizeGeminiModel(updated.geminiModel)
            prefs[Keys.OPENAI_BASE_URL] = updated.openAiBaseUrl.trim()
            prefs[Keys.OPENAI_API_KEY] = updated.openAiApiKey.trim()
            prefs[Keys.OPENAI_MODEL] = updated.openAiModel.trim()
            prefs[Keys.SPEECH_LANGUAGE] = updated.speechLanguage
            prefs[Keys.STT_MODE] = updated.sttMode.name
            prefs[Keys.TTS_ENABLED] = updated.ttsEnabled
            prefs[Keys.TTS_MODE] = updated.ttsMode.name
            prefs[Keys.CLOUD_TTS_VOICE] = updated.cloudTtsVoice.ifBlank { AssistantConfig.DEFAULT_CLOUD_TTS_VOICE }
            prefs[Keys.PREFER_LOCAL_ROUTER] = updated.preferLocalRouter
            prefs[Keys.WAKE_WORD_ENABLED] = updated.wakeWordEnabled
            prefs[Keys.WAKE_WORD_BACKGROUND_ENABLED] = updated.wakeWordBackgroundEnabled
            prefs[Keys.WAKE_WORD_MODEL_MODE] = updated.wakeWordModelMode.name
            prefs[Keys.WAKE_WORD_BEEP_ENABLED] = updated.wakeWordBeepEnabled
            prefs[Keys.COMMAND_SILENCE_TIMEOUT_MS] = AssistantConfig.clampSilenceTimeoutMs(updated.commandSilenceTimeoutMs)
            prefs[Keys.COMMAND_MAX_DURATION_MS] = AssistantConfig.clampMaxDurationMs(updated.commandMaxDurationMs)
            prefs[Keys.COMMAND_NO_SPEECH_TIMEOUT_MS] = AssistantConfig.clampNoSpeechTimeoutMs(updated.commandNoSpeechTimeoutMs)
            prefs[Keys.BUBBLE_STYLE] = updated.bubbleStyle.name
            prefs[Keys.BUBBLE_DISPLAY_MODE] = updated.bubbleDisplayMode.name
            prefs[Keys.BUBBLE_SIZE_SCALE] = AssistantConfig.clampBubbleSizeScale(updated.bubbleSizeScale)
            prefs[Keys.CONVERSATION_MEMORY_ENABLED] = updated.conversationMemoryEnabled
            prefs[Keys.MEMORY_SESSION_TIMEOUT] = updated.memorySessionTimeout.name
            prefs[Keys.CONTINUOUS_FOLLOW_UP_ENABLED] = updated.continuousFollowUpEnabled
            prefs[Keys.CUSTOM_VN_WAKE_VARIANTS] = encodeVariants(updated.customVnWakeVariants)
            prefs[Keys.CUSTOM_EN_WAKE_VARIANTS] = encodeVariants(updated.customEnWakeVariants)
            prefs[Keys.WAKE_MIN_AUDIO_PEAK] = AssistantConfig.clampWakeMinAudioPeak(updated.wakeMinAudioPeak)
        }
    }

    private fun decodeVariants(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { Json.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun encodeVariants(variants: List<String>): String {
        val cleaned = variants.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return Json.encodeToString(cleaned)
    }
}

package com.shanchi.assistant.brain

import android.speech.SpeechRecognizer
import android.util.Log
import com.shanchi.assistant.brain.llm.GeminiLlmProvider
import com.shanchi.assistant.brain.llm.LlmContext
import com.shanchi.assistant.brain.llm.LlmPlanResult
import com.shanchi.assistant.brain.llm.LlmProvider
import com.shanchi.assistant.brain.llm.OpenAiCompatibleProvider
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.core.model.ConversationEntry
import com.shanchi.assistant.core.model.LlmProviderType
import com.shanchi.assistant.core.model.PlanSource
import com.shanchi.assistant.core.model.ToolCall
import com.shanchi.assistant.core.settings.SettingsRepository
import com.shanchi.assistant.execution.ToolRegistry
import com.shanchi.assistant.voice.CloudAudioSttEngine
import com.shanchi.assistant.voice.SpeechToTextEngine
import com.shanchi.assistant.voice.TextToSpeechEngine
import com.shanchi.assistant.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

class AssistantOrchestrator(
    private val settingsRepository: SettingsRepository,
    private val appCatalog: AppCatalog,
    private val localRouter: FastLocalRouter,
    private val toolRegistry: ToolRegistry,
    private val safetyGate: SafetyGate,
    private val sttEngine: SpeechToTextEngine,
    private val ttsEngine: TextToSpeechEngine,
    private val contextSnapshotProvider: () -> LlmContext,
    private val beforeStartMic: (suspend () -> Unit)? = null,
    private val beforeSpeak: (suspend () -> Unit)? = null,
    private val onListeningEnded: (() -> Unit)? = null,
    private val onSessionEnded: (() -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val entryCounter = AtomicLong(1L)

    private val _state = MutableStateFlow<AssistantState>(AssistantState.Idle)
    val state: StateFlow<AssistantState> = _state.asStateFlow()

    val audioLevel: StateFlow<Float> = sttEngine.audioLevel

    private val _history = MutableStateFlow<List<ConversationEntry>>(emptyList())
    val history: StateFlow<List<ConversationEntry>> = _history.asStateFlow()

    private val _ttsError = MutableStateFlow<String?>(null)
    val ttsError: StateFlow<String?> = _ttsError.asStateFlow()

    private var activeJob: Job? = null
    private var wakeTriggeredSession: Boolean = false
    private var remainingQueue: List<ToolCall> = emptyList()
    private var activeTranscript: String = ""
    private var activeSource: PlanSource? = null
    private var activeReplies: MutableList<String> = mutableListOf()
    private var activeToolNames: MutableList<String> = mutableListOf()

    init {
        scope.launch {
            sttEngine.state.collect { listeningState ->
                when (listeningState) {
                    VoiceListeningState.Idle -> Unit
                    VoiceListeningState.Listening -> {
                        if (_state.value !is AssistantState.Listening) {
                            _state.value = AssistantState.Listening()
                        }
                    }
                    is VoiceListeningState.PartialResult -> {
                        _state.value = AssistantState.Listening(listeningState.text)
                    }
                    is VoiceListeningState.FinalResult -> {
                        Log.i("ShanchiOrch", "Final transcript: ${listeningState.text}")
                        wakeTriggeredSession = false
                        onListeningEnded?.invoke()
                        handleCommand(listeningState.text)
                    }
                    is VoiceListeningState.Error -> {
                        Log.w("ShanchiOrch", "STT error (${listeningState.code}): ${listeningState.userMessage}")
                        onListeningEnded?.invoke()
                        if (_state.value is AssistantState.Listening) {
                            val isNoSpeechTimeout = listeningState.code in NO_SPEECH_ERROR_CODES
                            if (wakeTriggeredSession && isNoSpeechTimeout) {
                                wakeTriggeredSession = false
                                _state.value = AssistantState.Idle
                            } else {
                                wakeTriggeredSession = false
                                _state.value = AssistantState.Error(listeningState.userMessage)
                            }
                            onSessionEnded?.invoke()
                        }
                    }
                }
            }
        }
    }

    fun startVoiceCommand() {
        val current = _state.value
        if (current is AssistantState.Listening) {
            sttEngine.stopListening()
            return
        }
        if (current is AssistantState.Speaking) {
            ttsEngine.stop()
        }
        cancelActive()
        wakeTriggeredSession = false
        launchVoiceListening()
    }

    fun startVoiceCommandFromWakeWord() {
        val current = _state.value
        if (current !is AssistantState.Idle && current !is AssistantState.Error) {
            return
        }
        activeJob?.cancel()
        activeJob = null
        wakeTriggeredSession = true
        launchVoiceListening()
    }

    private fun launchVoiceListening() {
        activeJob = scope.launch {
            beforeStartMic?.invoke()
            val config = settingsRepository.currentConfig()
            _state.value = AssistantState.Listening()
            sttEngine.startListening(config.speechLanguage)
        }
    }

    fun submitTextCommand(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        wakeTriggeredSession = false
        ttsEngine.stop()
        sttEngine.cancel()
        handleCommand(clean)
    }

    fun confirmPending() {
        val current = _state.value as? AssistantState.AwaitingConfirmation ?: return
        activeJob?.cancel()
        activeJob = scope.launch {
            val config = settingsRepository.currentConfig()
            val call = current.confirmation.toolCall
            _state.value = AssistantState.Executing(activeTranscript, call.toolName)
            val result = toolRegistry.execute(call)
            activeToolNames.add(result.toolName)
            activeReplies.add(result.spokenMessage)
            continueQueue(config, overallSuccess = result.success)
        }
    }

    fun rejectPending() {
        val current = _state.value as? AssistantState.AwaitingConfirmation ?: return
        remainingQueue = emptyList()
        val msg = "Đã hủy tác vụ ${current.confirmation.toolCall.toolName}."
        appendHistory(
            userText = current.transcript,
            reply = msg,
            source = activeSource,
            toolNames = activeToolNames.toList(),
            success = false
        )
        scope.launch {
            val config = settingsRepository.currentConfig()
            speakAndFinish(msg, config)
        }
    }

    fun cancelActive() {
        wakeTriggeredSession = false
        activeJob?.cancel()
        activeJob = null
        remainingQueue = emptyList()
        sttEngine.cancel()
        ttsEngine.stop()
        _state.value = AssistantState.Idle
        onSessionEnded?.invoke()
    }

    fun clearHistory() {
        _history.value = emptyList()
    }

    fun clearTtsError() {
        _ttsError.value = null
    }

    fun speakMessage(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        cancelActive()
        _ttsError.value = null
        activeJob = scope.launch {
            val config = settingsRepository.currentConfig()
            beforeSpeak?.invoke()
            _state.value = AssistantState.Speaking(clean)
            try {
                val spoken = ttsEngine.speak(clean, config.speechLanguage)
                if (!spoken) {
                    _ttsError.value = ttsEngine.lastError.value
                }
            } finally {
                if (_state.value is AssistantState.Speaking) {
                    _state.value = AssistantState.Idle
                }
                onSessionEnded?.invoke()
            }
        }
    }

    private fun handleCommand(transcript: String) {
        activeJob?.cancel()
        activeJob = scope.launch {
            val config = settingsRepository.currentConfig()
            activeTranscript = transcript
            activeReplies = mutableListOf()
            activeToolNames = mutableListOf()
            remainingQueue = emptyList()
            _state.value = AssistantState.Thinking(transcript)

            // 1. Fast local router (offline, instant)
            if (config.preferLocalRouter) {
                val localCall = localRouter.tryRoute(transcript)
                if (localCall != null) {
                    activeSource = PlanSource.LOCAL_ROUTER
                    remainingQueue = listOf(localCall)
                    continueQueue(config, overallSuccess = true)
                    return@launch
                }
            }

            // 2. Cloud LLM fallback
            if (config.providerType == LlmProviderType.LOCAL_ONLY) {
                val msg = "Chế độ Local không hiểu lệnh này. Bạn thử nói đơn giản hơn hoặc bật Cloud LLM trong Cài đặt nhé."
                appendHistory(transcript, msg, PlanSource.LOCAL_ROUTER, emptyList(), success = false)
                speakAndFinish(msg, config)
                return@launch
            }

            val llmProvider = buildLlmProvider(config)
            val context = contextSnapshotProvider().copy(
                currentTimeIso = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                installedAppNames = appCatalog.getInstalledApps().map { it.label },
                languageTag = config.speechLanguage
            )

            when (val result = llmProvider.plan(transcript, context)) {
                is LlmPlanResult.Failure -> {
                    appendHistory(transcript, result.userMessage, PlanSource.CLOUD_LLM, emptyList(), success = false)
                    speakAndFinish(result.userMessage, config, isError = true)
                }
                is LlmPlanResult.Success -> {
                    activeSource = PlanSource.CLOUD_LLM
                    result.spokenReply?.let { activeReplies.add(it) }
                    remainingQueue = result.toolCalls
                    if (remainingQueue.isEmpty()) {
                        val reply = activeReplies.joinToString(" ").ifBlank { "Mình đã ghi nhận." }
                        appendHistory(transcript, reply, PlanSource.CLOUD_LLM, emptyList(), success = true)
                        speakAndFinish(reply, config)
                    } else {
                        continueQueue(config, overallSuccess = true)
                    }
                }
            }
        }
    }

    private suspend fun continueQueue(config: AssistantConfig, overallSuccess: Boolean) {
        var successSoFar = overallSuccess
        while (remainingQueue.isNotEmpty()) {
            val next = remainingQueue.first()
            remainingQueue = remainingQueue.drop(1)

            when (val decision = safetyGate.evaluate(next)) {
                is SafetyDecision.RequireConfirmation -> {
                    _state.value = AssistantState.AwaitingConfirmation(
                        transcript = activeTranscript,
                        confirmation = decision.confirmation
                    )
                    if (config.ttsEnabled) {
                        beforeSpeak?.invoke()
                        val spoken = ttsEngine.speak(decision.confirmation.prompt, config.speechLanguage)
                        if (!spoken) {
                            _ttsError.value = ttsEngine.lastError.value
                        }
                    }
                    return
                }
                SafetyDecision.Allow -> {
                    _state.value = AssistantState.Executing(activeTranscript, next.toolName)
                    val result = toolRegistry.execute(next)
                    activeToolNames.add(result.toolName)
                    if (result.spokenMessage.isNotBlank()) {
                        activeReplies.add(result.spokenMessage)
                    }
                    if (!result.success) {
                        successSoFar = false
                    }
                }
            }
        }

        val finalReply = activeReplies.distinct().joinToString(" ").ifBlank { "Đã xong." }
        appendHistory(
            userText = activeTranscript,
            reply = finalReply,
            source = activeSource,
            toolNames = activeToolNames.toList(),
            success = successSoFar
        )
        speakAndFinish(finalReply, config)
    }

    private suspend fun speakAndFinish(text: String, config: AssistantConfig, isError: Boolean = false) {
        if (config.ttsEnabled && text.isNotBlank()) {
            _ttsError.value = null
            beforeSpeak?.invoke()
            _state.value = AssistantState.Speaking(text)
            val spoken = ttsEngine.speak(text, config.speechLanguage)
            if (!spoken) {
                _ttsError.value = ttsEngine.lastError.value
            }
        }
        _state.value = if (isError) AssistantState.Error(text) else AssistantState.Idle
        onSessionEnded?.invoke()
    }

    private fun buildLlmProvider(config: AssistantConfig): LlmProvider = when (config.providerType) {
        LlmProviderType.GEMINI -> GeminiLlmProvider(
            apiKey = config.geminiApiKey,
            model = config.geminiModel,
            toolRegistry = toolRegistry
        )
        LlmProviderType.OPENAI_COMPATIBLE -> OpenAiCompatibleProvider(
            baseUrl = config.openAiBaseUrl,
            apiKey = config.openAiApiKey,
            model = config.openAiModel,
            toolRegistry = toolRegistry
        )
        LlmProviderType.LOCAL_ONLY -> error("Should not build LLM provider in LOCAL_ONLY mode")
    }

    private fun appendHistory(
        userText: String,
        reply: String,
        source: PlanSource?,
        toolNames: List<String>,
        success: Boolean
    ) {
        val entry = ConversationEntry(
            id = entryCounter.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            userText = userText,
            assistantReply = reply,
            source = source,
            toolNames = toolNames,
            success = success
        )
        _history.update { (listOf(entry) + it).take(30) }
    }

    companion object {
        private val NO_SPEECH_ERROR_CODES = setOf(
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            CloudAudioSttEngine.NO_SPEECH_TIMEOUT_CODE
        )
    }
}

package com.shanchi.assistant.brain

import android.speech.SpeechRecognizer
import android.util.Log
import com.shanchi.assistant.brain.llm.GeminiLlmProvider
import com.shanchi.assistant.brain.llm.LlmContext
import com.shanchi.assistant.brain.llm.LlmPlanResult
import com.shanchi.assistant.brain.llm.LlmProvider
import com.shanchi.assistant.brain.llm.OpenAiCompatibleProvider
import com.shanchi.assistant.brain.memory.ConversationHistoryStore
import com.shanchi.assistant.brain.memory.ConversationMemoryManager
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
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
    private val historyStore: ConversationHistoryStore? = null,
    private val memoryManager: ConversationMemoryManager = ConversationMemoryManager(),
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
    private var followUpNoResponseJob: Job? = null
    private var wakeTriggeredSession: Boolean = false
    private var listeningWasFollowUp: Boolean = false
    private var lastInputWasVoice: Boolean = false
    private var remainingQueue: List<ToolCall> = emptyList()
    private var activeTranscript: String = ""
    private var activeSource: PlanSource? = null
    private var activeReplies: MutableList<String> = mutableListOf()
    private var activeToolNames: MutableList<String> = mutableListOf()
    private var activeToolCalls: MutableList<ToolCall> = mutableListOf()

    init {
        historyStore?.let { store ->
            scope.launch {
                val loaded = store.load()
                if (loaded.isNotEmpty() && _history.value.isEmpty()) {
                    val maxId = loaded.maxOfOrNull { it.id } ?: 0L
                    entryCounter.set(maxId + 1L)
                    _history.value = loaded
                }
            }
        }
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
                        if (listeningState.text.isNotBlank()) {
                            cancelFollowUpNoResponseTimeout()
                        }
                        _state.value = AssistantState.Listening(listeningState.text)
                    }
                    is VoiceListeningState.FinalResult -> {
                        Log.i("ShanchiOrch", "Final transcript: ${listeningState.text}")
                        cancelFollowUpNoResponseTimeout()
                        val wasFollowUp = listeningWasFollowUp
                        listeningWasFollowUp = false
                        wakeTriggeredSession = false
                        onListeningEnded?.invoke()
                        if (isFollowUpDismissal(listeningState.text, wasFollowUp)) {
                            handleFollowUpDismissal()
                        } else {
                            handleCommand(listeningState.text)
                        }
                    }
                    is VoiceListeningState.Error -> {
                        Log.w("ShanchiOrch", "STT error (${listeningState.code}): ${listeningState.userMessage}")
                        cancelFollowUpNoResponseTimeout()
                        onListeningEnded?.invoke()
                        if (_state.value is AssistantState.Listening) {
                            val wasWakeTriggered = wakeTriggeredSession
                            val wasFollowUp = listeningWasFollowUp
                            val isNoSpeechTimeout = listeningState.code in NO_SPEECH_ERROR_CODES
                            wakeTriggeredSession = false
                            listeningWasFollowUp = false
                            if (wasFollowUp && isNoSpeechTimeout) {
                                handleFollowUpNoResponseTimeout()
                            } else if (wasWakeTriggered && isNoSpeechTimeout) {
                                _state.value = AssistantState.Idle
                                onSessionEnded?.invoke()
                            } else {
                                _state.value = AssistantState.Error(listeningState.userMessage)
                                onSessionEnded?.invoke()
                            }
                        }
                    }
                }
            }
        }
    }

    fun startVoiceCommand() {
        val current = _state.value
        if (current is AssistantState.Listening) {
            cancelFollowUpNoResponseTimeout()
            sttEngine.stopListening()
            return
        }
        if (current is AssistantState.Speaking) {
            ttsEngine.stop()
        }
        cancelActive()
        wakeTriggeredSession = false
        lastInputWasVoice = true
        launchVoiceListening(isFollowUp = false)
    }

    fun startVoiceCommandFromWakeWord() {
        val current = _state.value
        if (current !is AssistantState.Idle && current !is AssistantState.Error) {
            return
        }
        activeJob?.cancel()
        activeJob = null
        wakeTriggeredSession = true
        lastInputWasVoice = true
        launchVoiceListening(isFollowUp = false)
    }

    private fun launchVoiceListening(isFollowUp: Boolean) {
        activeJob = scope.launch {
            beginListeningSession(isFollowUp)
        }
    }

    private suspend fun beginListeningSession(isFollowUp: Boolean) {
        cancelFollowUpNoResponseTimeout()
        listeningWasFollowUp = isFollowUp
        lastInputWasVoice = true
        beforeStartMic?.invoke()
        val config = settingsRepository.currentConfig()
        _state.value = AssistantState.Listening()
        sttEngine.startListening(config.speechLanguage)
        if (isFollowUp) {
            scheduleFollowUpNoResponseTimeout()
        }
    }

    private fun scheduleFollowUpNoResponseTimeout() {
        followUpNoResponseJob?.cancel()
        followUpNoResponseJob = scope.launch {
            delay(FOLLOW_UP_NO_RESPONSE_TIMEOUT_MS)
            if (!listeningWasFollowUp || _state.value !is AssistantState.Listening) {
                return@launch
            }
            Log.i("ShanchiOrch", "Follow-up no-response timeout after ${FOLLOW_UP_NO_RESPONSE_TIMEOUT_MS}ms")
            listeningWasFollowUp = false
            wakeTriggeredSession = false
            sttEngine.cancel()
            onListeningEnded?.invoke()
            handleFollowUpNoResponseTimeout()
        }
    }

    private fun cancelFollowUpNoResponseTimeout() {
        followUpNoResponseJob?.cancel()
        followUpNoResponseJob = null
    }

    fun submitTextCommand(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        cancelFollowUpNoResponseTimeout()
        wakeTriggeredSession = false
        listeningWasFollowUp = false
        lastInputWasVoice = false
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
            activeToolCalls.add(call)
            activeReplies.add(result.spokenMessage)
            continueQueue(config, overallSuccess = result.success)
        }
    }

    fun rejectPending() {
        val current = _state.value as? AssistantState.AwaitingConfirmation ?: return
        remainingQueue = emptyList()
        val msg = "Dạ đã hủy tác vụ ${current.confirmation.toolCall.toolName} rồi ạ, Sếp."
        appendHistory(
            userText = current.transcript,
            reply = msg,
            source = activeSource,
            toolNames = activeToolNames.toList(),
            success = false
        )
        activeJob?.cancel()
        activeJob = scope.launch {
            val config = settingsRepository.currentConfig()
            speakAndFinish(msg, config, allowFollowUp = lastInputWasVoice)
        }
    }

    fun cancelActive() {
        cancelFollowUpNoResponseTimeout()
        wakeTriggeredSession = false
        listeningWasFollowUp = false
        lastInputWasVoice = false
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
        historyStore?.let { store ->
            scope.launch { store.clear() }
        }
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
            activeToolCalls = mutableListOf()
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
                val msg = "Chế độ Local chưa hiểu lệnh này. Sếp thử nói đơn giản hơn hoặc bật Cloud LLM trong Cài đặt nhé."
                appendHistory(transcript, msg, PlanSource.LOCAL_ROUTER, emptyList(), success = false)
                speakAndFinish(msg, config, allowFollowUp = lastInputWasVoice)
                return@launch
            }

            val llmProvider = buildLlmProvider(config)
            val memorySnapshot = memoryManager.buildContext(
                historyNewestFirst = _history.value,
                nowMs = System.currentTimeMillis(),
                config = config
            )
            val context = contextSnapshotProvider().copy(
                currentTimeIso = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                installedAppNames = appCatalog.getInstalledApps().map { it.label },
                languageTag = config.speechLanguage,
                recentTurns = memorySnapshot.recentTurns,
                sessionSummary = memorySnapshot.sessionSummary
            )

            when (val result = llmProvider.plan(transcript, context)) {
                is LlmPlanResult.Failure -> {
                    appendHistory(transcript, result.userMessage, PlanSource.CLOUD_LLM, emptyList(), success = false)
                    speakAndFinish(result.userMessage, config, isError = true, allowFollowUp = false)
                }
                is LlmPlanResult.Success -> {
                    activeSource = PlanSource.CLOUD_LLM
                    result.spokenReply?.let { activeReplies.add(it) }
                    remainingQueue = result.toolCalls
                    if (remainingQueue.isEmpty()) {
                        val reply = activeReplies.joinToString(" ").ifBlank { "Dạ em đã ghi nhận ạ, Sếp." }
                        appendHistory(transcript, reply, PlanSource.CLOUD_LLM, emptyList(), success = true)
                        speakAndFinish(reply, config, allowFollowUp = lastInputWasVoice)
                    } else {
                        continueQueue(config, overallSuccess = true)
                    }
                }
            }
        }
    }

    private fun handleFollowUpDismissal() {
        speakFarewellAndFinish(::dismissalFarewellFor)
    }

    private fun handleFollowUpNoResponseTimeout() {
        speakFarewellAndFinish(::noResponseFarewellFor)
    }

    private fun speakFarewellAndFinish(farewellForLanguage: (String) -> String) {
        activeJob?.cancel()
        activeJob = scope.launch {
            val config = settingsRepository.currentConfig()
            speakAndFinish(
                text = farewellForLanguage(config.speechLanguage),
                config = config,
                isError = false,
                allowFollowUp = false
            )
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
                    activeToolCalls.add(next)
                    if (result.spokenMessage.isNotBlank()) {
                        activeReplies.add(result.spokenMessage)
                    }
                    if (!result.success) {
                        successSoFar = false
                    }
                }
            }
        }

        val finalReply = activeReplies.distinct().joinToString(" ").ifBlank { "Dạ xong rồi ạ, Sếp." }
        appendHistory(
            userText = activeTranscript,
            reply = finalReply,
            source = activeSource,
            toolNames = activeToolNames.toList(),
            success = successSoFar,
            actionSummary = memoryManager.summarizeToolCalls(activeToolCalls)
        )
        speakAndFinish(finalReply, config, allowFollowUp = lastInputWasVoice)
    }

    private suspend fun speakAndFinish(
        text: String,
        config: AssistantConfig,
        isError: Boolean = false,
        allowFollowUp: Boolean = false
    ) {
        if (config.ttsEnabled && text.isNotBlank()) {
            _ttsError.value = null
            beforeSpeak?.invoke()
            _state.value = AssistantState.Speaking(text)
            val spoken = ttsEngine.speak(text, config.speechLanguage)
            if (!spoken) {
                _ttsError.value = ttsEngine.lastError.value
            }
        }

        val lockedScreen = activeToolCalls.any { call ->
            call.toolName == "global_action" &&
                call.args["action"]?.jsonPrimitive?.content == "lock_screen"
        }
        val shouldFollowUp = allowFollowUp &&
            !isError &&
            config.continuousFollowUpEnabled &&
            !lockedScreen &&
            kotlin.coroutines.coroutineContext.isActive

        if (shouldFollowUp) {
            if (config.ttsEnabled && text.isNotBlank()) {
                delay(FOLLOW_UP_MIC_DELAY_MS)
            }
            if (kotlin.coroutines.coroutineContext.isActive) {
                beginListeningSession(isFollowUp = true)
                return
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
        success: Boolean,
        actionSummary: String? = null
    ) {
        val entry = ConversationEntry(
            id = entryCounter.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            userText = userText,
            assistantReply = reply,
            source = source,
            toolNames = toolNames,
            success = success,
            actionSummary = actionSummary
        )
        var updatedHistory: List<ConversationEntry> = emptyList()
        _history.update { current ->
            (listOf(entry) + current).take(30).also { updatedHistory = it }
        }
        historyStore?.let { store ->
            scope.launch { store.save(updatedHistory) }
        }
    }

    companion object {
        private const val FOLLOW_UP_MIC_DELAY_MS = 140L
        internal const val FOLLOW_UP_NO_RESPONSE_TIMEOUT_MS = 5_000L

        internal fun dismissalFarewellFor(languageTag: String): String =
            if (languageTag.startsWith("en", ignoreCase = true)) {
                "Got it, Boss. Call me anytime!"
            } else {
                "Dạ vâng, cần gì Sếp cứ gọi em nhé!"
            }

        internal fun noResponseFarewellFor(languageTag: String): String =
            if (languageTag.startsWith("en", ignoreCase = true)) {
                "If you need any help, just call me!"
            } else {
                "Cần gì hỗ trợ thì gọi em nhé."
            }

        private val NO_SPEECH_ERROR_CODES = setOf(
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            CloudAudioSttEngine.NO_SPEECH_TIMEOUT_CODE
        )

        private val EXPLICIT_DISMISSALS = setOf(
            "khong",
            "khong a",
            "khong nha",
            "khong nhe",
            "khong dau",
            "khong can",
            "khong can a",
            "khong can dau",
            "khong can nua",
            "khong co",
            "khong co gi",
            "khong co a",
            "thoi",
            "thoi a",
            "thoi nhe",
            "du roi",
            "het roi",
            "xong roi",
            "tam biet",
            "tat cuoc hoi thoai",
            "ket thuc",
            "no",
            "nope",
            "nah",
            "no thanks",
            "no thank you",
            "nothing",
            "nothing else",
            "thats all",
            "that s all",
            "all good",
            "im good",
            "i m good",
            "done",
            "stop",
            "cancel",
            "bye",
            "goodbye"
        )

        private val POLITE_FOLLOW_UP_ENDS = setOf(
            "cam on",
            "cam on em",
            "cam on nha",
            "cam on nhe",
            "thanks",
            "thank you"
        )

        fun isFollowUpDismissal(transcript: String, wasFollowUp: Boolean): Boolean {
            val cleaned = VietnameseTextNormalizer.stripDiacritics(transcript)
                .replace(Regex("[!?.,:;\"']+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleaned.isBlank()) return false
            if (cleaned in EXPLICIT_DISMISSALS) return true
            if (wasFollowUp && cleaned in POLITE_FOLLOW_UP_ENDS) return true
            return false
        }
    }
}

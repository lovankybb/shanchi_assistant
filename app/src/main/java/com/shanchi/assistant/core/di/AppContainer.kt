package com.shanchi.assistant.core.di

import android.content.Context
import com.shanchi.assistant.brain.AppCatalog
import com.shanchi.assistant.brain.AssistantOrchestrator
import com.shanchi.assistant.brain.FastLocalRouter
import com.shanchi.assistant.brain.SafetyGate
import com.shanchi.assistant.brain.llm.LlmContext
import com.shanchi.assistant.brain.llm.ModelSearchService
import com.shanchi.assistant.brain.memory.ConversationHistoryStore
import com.shanchi.assistant.core.permissions.PermissionHelper
import com.shanchi.assistant.core.settings.SettingsRepository
import com.shanchi.assistant.execution.IntentExecutor
import com.shanchi.assistant.execution.SystemControlExecutor
import com.shanchi.assistant.execution.ToolRegistry
import com.shanchi.assistant.execution.tools.CoreTools
import com.shanchi.assistant.voice.AndroidSpeechToTextEngine
import com.shanchi.assistant.voice.AndroidTextToSpeechEngine
import com.shanchi.assistant.voice.AssistantAudioFocusManager
import com.shanchi.assistant.voice.CloudAudioSttEngine
import com.shanchi.assistant.voice.CloudTtsEngine
import com.shanchi.assistant.voice.HybridSpeechToTextEngine
import com.shanchi.assistant.voice.HybridTextToSpeechEngine
import com.shanchi.assistant.voice.SpeechToTextEngine
import com.shanchi.assistant.voice.wakeword.VoskWakeWordEngine
import com.shanchi.assistant.voice.wakeword.WakeWordBeepPlayer
import com.shanchi.assistant.voice.wakeword.WakeWordCalibrationManager
import com.shanchi.assistant.voice.wakeword.WakeWordController
import com.shanchi.assistant.voice.wakeword.WakeWordModelManager
import kotlinx.coroutines.delay

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val settingsRepository = SettingsRepository(appContext)
    val appCatalog = AppCatalog(appContext)
    val intentExecutor = IntentExecutor(appContext)
    val systemControlExecutor = SystemControlExecutor(appContext)

    val modelSearchService = ModelSearchService(
        configProvider = { settingsRepository.currentConfig() }
    )

    val toolRegistry = ToolRegistry(
        CoreTools.createAll(
            appCatalog = appCatalog,
            intentExecutor = intentExecutor,
            systemExecutor = systemControlExecutor,
            modelSearchService = modelSearchService
        )
    )

    val safetyGate = SafetyGate(toolRegistry)
    val localRouter = FastLocalRouter()
    val systemSttEngine = AndroidSpeechToTextEngine(
        context = appContext,
        configProvider = { settingsRepository.currentConfig() }
    )
    val cloudSttEngine = CloudAudioSttEngine(
        context = appContext,
        configProvider = { settingsRepository.currentConfig() }
    )
    val sttEngine: SpeechToTextEngine = HybridSpeechToTextEngine(
        context = appContext,
        systemEngine = systemSttEngine,
        cloudEngine = cloudSttEngine,
        configProvider = { settingsRepository.currentConfig() }
    )
    val systemTtsEngine = AndroidTextToSpeechEngine(appContext)
    val cloudTtsEngine = CloudTtsEngine(
        context = appContext,
        configProvider = { settingsRepository.currentConfig() }
    )
    val ttsEngine = HybridTextToSpeechEngine(
        systemEngine = systemTtsEngine,
        cloudEngine = cloudTtsEngine,
        configProvider = { settingsRepository.currentConfig() },
        configFlow = settingsRepository.configFlow
    )
    val audioFocusManager = AssistantAudioFocusManager(appContext)

    val wakeWordModelManager = WakeWordModelManager(appContext)
    val wakeWordBeepPlayer = WakeWordBeepPlayer(appContext)
    val conversationHistoryStore = ConversationHistoryStore(appContext)
    private val wakeWordEngine = VoskWakeWordEngine(appContext)

    lateinit var wakeWordController: WakeWordController
        private set

    lateinit var wakeWordCalibrationManager: WakeWordCalibrationManager
        private set

    val orchestrator = AssistantOrchestrator(
        settingsRepository = settingsRepository,
        appCatalog = appCatalog,
        localRouter = localRouter,
        toolRegistry = toolRegistry,
        safetyGate = safetyGate,
        sttEngine = sttEngine,
        ttsEngine = ttsEngine,
        historyStore = conversationHistoryStore,
        beforeStartMic = {
            audioFocusManager.acquire()
            if (::wakeWordController.isInitialized) {
                wakeWordController.pauseAndReleaseMic()
            }
            // Allow ~150ms for AudioFocus-aware players (YouTube/Spotify) to pause before fallback mute
            delay(150L)
            audioFocusManager.muteStubbornMediaIfNeeded()
        },
        beforeSpeak = {
            audioFocusManager.acquire()
        },
        onListeningEnded = {
            audioFocusManager.restoreStubbornMediaIfMuted()
        },
        onSessionEnded = {
            audioFocusManager.release()
        },
        contextSnapshotProvider = {
            val status = PermissionHelper.checkStatus(appContext)
            LlmContext(
                currentTimeIso = "",
                installedAppNames = emptyList(),
                accessibilityConnected = status.accessibility,
                writeSettingsGranted = status.writeSettings,
                callPhoneGranted = status.callPhone,
                languageTag = "vi-VN"
            )
        }
    )

    init {
        wakeWordController = WakeWordController(
            context = appContext,
            settingsRepository = settingsRepository,
            modelManager = wakeWordModelManager,
            beepPlayer = wakeWordBeepPlayer,
            engine = wakeWordEngine,
            assistantState = orchestrator.state,
            onAcquireAudioFocus = { audioFocusManager.acquire() },
            onReleaseAudioFocus = { audioFocusManager.release() },
            onTriggerCommand = { orchestrator.startVoiceCommandFromWakeWord() }
        )
        wakeWordCalibrationManager = WakeWordCalibrationManager(
            modelManager = wakeWordModelManager,
            wakeWordEngine = wakeWordEngine,
            wakeWordController = wakeWordController,
            audioFocusManager = audioFocusManager,
            settingsRepository = settingsRepository
        )
    }
}

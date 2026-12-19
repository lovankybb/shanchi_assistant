package com.shanchi.assistant.core.di

import android.content.Context
import com.shanchi.assistant.brain.AppCatalog
import com.shanchi.assistant.brain.AssistantOrchestrator
import com.shanchi.assistant.brain.FastLocalRouter
import com.shanchi.assistant.brain.SafetyGate
import com.shanchi.assistant.brain.llm.LlmContext
import com.shanchi.assistant.core.permissions.PermissionHelper
import com.shanchi.assistant.core.settings.SettingsRepository
import com.shanchi.assistant.execution.IntentExecutor
import com.shanchi.assistant.execution.SystemControlExecutor
import com.shanchi.assistant.execution.ToolRegistry
import com.shanchi.assistant.execution.tools.CoreTools
import com.shanchi.assistant.voice.AndroidSpeechToTextEngine
import com.shanchi.assistant.voice.AndroidTextToSpeechEngine
import com.shanchi.assistant.voice.CloudAudioSttEngine
import com.shanchi.assistant.voice.HybridSpeechToTextEngine
import com.shanchi.assistant.voice.SpeechToTextEngine

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val settingsRepository = SettingsRepository(appContext)
    val appCatalog = AppCatalog(appContext)
    val intentExecutor = IntentExecutor(appContext)
    val systemControlExecutor = SystemControlExecutor(appContext)

    val toolRegistry = ToolRegistry(
        CoreTools.createAll(
            appCatalog = appCatalog,
            intentExecutor = intentExecutor,
            systemExecutor = systemControlExecutor
        )
    )

    val safetyGate = SafetyGate(toolRegistry)
    val localRouter = FastLocalRouter()
    val systemSttEngine = AndroidSpeechToTextEngine(appContext)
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
    val ttsEngine = AndroidTextToSpeechEngine(appContext)

    val orchestrator = AssistantOrchestrator(
        settingsRepository = settingsRepository,
        appCatalog = appCatalog,
        localRouter = localRouter,
        toolRegistry = toolRegistry,
        safetyGate = safetyGate,
        sttEngine = sttEngine,
        ttsEngine = ttsEngine,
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
}

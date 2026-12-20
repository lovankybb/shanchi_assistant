package com.shanchi.assistant.ui

import android.Manifest
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shanchi.assistant.ShanchiApp
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.core.model.LlmProviderType
import com.shanchi.assistant.core.model.SttMode
import com.shanchi.assistant.core.model.WakeWordModelMode
import com.shanchi.assistant.core.permissions.PermissionHelper
import com.shanchi.assistant.service.FloatingOverlayService
import com.shanchi.assistant.service.WakeWordService
import com.shanchi.assistant.ui.home.HomeScreen
import com.shanchi.assistant.ui.settings.SettingsScreen
import com.shanchi.assistant.ui.theme.ShanchiColors
import com.shanchi.assistant.ui.theme.ShanchiTheme
import com.shanchi.assistant.voice.SpeechServiceDiagnostics
import com.shanchi.assistant.voice.wakeword.WakeWordModelLang
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                AndroidColor.TRANSPARENT,
                AndroidColor.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                AndroidColor.WHITE,
                AndroidColor.WHITE
            )
        )
        super.onCreate(savedInstanceState)
        val container = (application as ShanchiApp).container

        setContent {
            ShanchiTheme {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current
                val scope = rememberCoroutineScope()

                val assistantState by container.orchestrator.state.collectAsState()
                val audioLevel by container.orchestrator.audioLevel.collectAsState()
                val history by container.orchestrator.history.collectAsState()
                val ttsError by container.orchestrator.ttsError.collectAsState()
                val config by container.settingsRepository.configFlow.collectAsState(initial = AssistantConfig())
                val overlayRunning by FloatingOverlayService.isRunning.collectAsState()
                val wakeWordState by container.wakeWordController.state.collectAsState()
                val modelInstallStates by container.wakeWordModelManager.installStates.collectAsState()
                val ttsVietnameseReady by container.ttsEngine.isVietnameseAvailable.collectAsState()
                val systemTtsVietnameseReady by container.ttsEngine.systemVietnameseAvailable.collectAsState()

                var selectedTab by remember { mutableIntStateOf(0) }
                var settingsResetToken by remember { mutableIntStateOf(0) }
                var permissionStatus by remember { mutableStateOf(PermissionHelper.checkStatus(context)) }
                var speechServiceInfo by remember { mutableStateOf(SpeechServiceDiagnostics.inspect(context)) }

                val audioPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    permissionStatus = PermissionHelper.checkStatus(context)
                    container.wakeWordController.notifyPermissionChanged()
                    if (granted) {
                        container.orchestrator.startVoiceCommand()
                    }
                }

                val wakeAudioPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) {
                    permissionStatus = PermissionHelper.checkStatus(context)
                    container.wakeWordController.notifyPermissionChanged()
                }

                val notificationPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) {
                    permissionStatus = PermissionHelper.checkStatus(context)
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> {
                                container.wakeWordController.setAppForeground(true)
                            }
                            Lifecycle.Event.ON_RESUME -> {
                                permissionStatus = PermissionHelper.checkStatus(context)
                                speechServiceInfo = SpeechServiceDiagnostics.inspect(context)
                                container.wakeWordController.notifyPermissionChanged()
                            }
                            Lifecycle.Event.ON_STOP -> {
                                container.wakeWordController.setAppForeground(false)
                            }
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        container.wakeWordController.setAppForeground(false)
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                LaunchedEffect(
                    config.wakeWordEnabled,
                    config.wakeWordBackgroundEnabled,
                    config.wakeWordModelMode,
                    permissionStatus.recordAudio,
                    overlayRunning,
                    modelInstallStates
                ) {
                    val modelsReady = container.wakeWordModelManager
                        .missingLangs(config.wakeWordModelMode)
                        .isEmpty()
                    val shouldRunWakeService = config.wakeWordEnabled &&
                        config.wakeWordBackgroundEnabled &&
                        permissionStatus.recordAudio &&
                        modelsReady &&
                        !overlayRunning

                    if (shouldRunWakeService && !WakeWordService.isRunning.value) {
                        WakeWordService.start(context)
                    } else if (!shouldRunWakeService && WakeWordService.isRunning.value) {
                        WakeWordService.stop(context)
                    }
                }

                val modePill = when (config.providerType) {
                    LlmProviderType.GEMINI -> "Gemini"
                    LlmProviderType.OPENAI_COMPATIBLE -> "OpenAI"
                    LlmProviderType.LOCAL_ONLY -> "Local"
                }

                Scaffold(
                    containerColor = ShanchiColors.Background,
                    topBar = {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (selectedTab == 0) "Shanchi" else "Cài đặt",
                                style = MaterialTheme.typography.headlineSmall,
                                color = ShanchiColors.TextPrimary
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = ShanchiColors.SkyBlueMist
                            ) {
                                Text(
                                    text = modePill,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ShanchiColors.SkyBlueDeep,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                            }
                        }
                    },
                    bottomBar = {
                        Column {
                            HorizontalDivider(thickness = 1.dp, color = ShanchiColors.BorderSoft)
                            NavigationBar(
                                containerColor = ShanchiColors.Surface,
                                tonalElevation = 0.dp
                            ) {
                                val navColors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = ShanchiColors.SkyBlueDeep,
                                    selectedTextColor = ShanchiColors.SkyBlueDeep,
                                    indicatorColor = ShanchiColors.SkyBlueMist,
                                    unselectedIconColor = ShanchiColors.TextSecondary,
                                    unselectedTextColor = ShanchiColors.TextSecondary
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    colors = navColors,
                                    icon = { Icon(Icons.Outlined.GraphicEq, contentDescription = "Trợ lý") },
                                    label = { Text("Trợ lý") }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = {
                                        if (selectedTab == 1) {
                                            settingsResetToken += 1
                                        } else {
                                            selectedTab = 1
                                        }
                                    },
                                    colors = navColors,
                                    icon = { Icon(Icons.Outlined.Tune, contentDescription = "Cài đặt") },
                                    label = { Text("Cài đặt") }
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .padding(innerPadding)
                            .imePadding()
                    ) {
                        if (selectedTab == 0) {
                            HomeScreen(
                                assistantState = assistantState,
                                history = history,
                                wakeWordState = wakeWordState,
                                audioLevel = audioLevel,
                                bubbleStyle = config.bubbleStyle,
                                ttsError = ttsError,
                                onDismissTtsError = { container.orchestrator.clearTtsError() },
                                onVoiceClick = {
                                    if (!permissionStatus.recordAudio) {
                                        audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    } else {
                                        container.orchestrator.startVoiceCommand()
                                    }
                                },
                                onCancelClick = { container.orchestrator.cancelActive() },
                                onConfirmPending = { container.orchestrator.confirmPending() },
                                onRejectPending = { container.orchestrator.rejectPending() },
                                onSubmitText = { container.orchestrator.submitTextCommand(it) },
                                onSpeakReply = { container.orchestrator.speakMessage(it) },
                                onClearHistory = { container.orchestrator.clearHistory() }
                            )
                        } else {
                            SettingsScreen(
                                config = config,
                                permissionStatus = permissionStatus,
                                overlayRunning = overlayRunning,
                                wakeWordState = wakeWordState,
                                modelInstallStates = modelInstallStates,
                                ttsVietnameseReady = ttsVietnameseReady,
                                systemTtsVietnameseReady = systemTtsVietnameseReady,
                                speechServiceInfo = speechServiceInfo,
                                resetToRootKey = settingsResetToken,
                                onToggleOverlay = { enable ->
                                    if (enable) {
                                        if (!Settings.canDrawOverlays(context)) {
                                            PermissionHelper.openOverlaySettings(context)
                                        } else {
                                            FloatingOverlayService.start(context)
                                        }
                                    } else {
                                        FloatingOverlayService.stop(context)
                                    }
                                },
                                onSelectBubbleStyle = { style ->
                                    scope.launch {
                                        container.settingsRepository.updateConfig {
                                            it.copy(bubbleStyle = style)
                                        }
                                    }
                                },
                                onSelectBubbleDisplayMode = { mode ->
                                    scope.launch {
                                        container.settingsRepository.updateConfig {
                                            it.copy(bubbleDisplayMode = mode)
                                        }
                                    }
                                },
                                onChangeBubbleSizeScale = { scale ->
                                    scope.launch {
                                        container.settingsRepository.updateConfig {
                                            it.copy(
                                                bubbleSizeScale = AssistantConfig.clampBubbleSizeScale(scale)
                                            )
                                        }
                                    }
                                },
                                onPreviewWakeSound = { style ->
                                    scope.launch {
                                        container.wakeWordBeepPlayer.playWakeBeep(style)
                                    }
                                },
                                onToggleWakeWord = { enable ->
                                    scope.launch {
                                        container.settingsRepository.updateConfig {
                                            it.copy(wakeWordEnabled = enable)
                                        }
                                    }
                                    if (enable && !permissionStatus.recordAudio) {
                                        wakeAudioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                onDownloadModel = { lang ->
                                    container.wakeWordModelManager.downloadModel(lang)
                                    scope.launch {
                                        container.settingsRepository.updateConfig { cur ->
                                            val shouldSwitchAuto =
                                                (lang == WakeWordModelLang.EN && cur.wakeWordModelMode == WakeWordModelMode.VIETNAMESE) ||
                                                    (lang == WakeWordModelLang.VN && cur.wakeWordModelMode == WakeWordModelMode.ENGLISH)
                                            if (shouldSwitchAuto) {
                                                cur.copy(wakeWordModelMode = WakeWordModelMode.AUTO)
                                            } else {
                                                cur
                                            }
                                        }
                                    }
                                },
                                onCancelDownload = { lang ->
                                    container.wakeWordModelManager.cancelDownload(lang)
                                },
                                onDeleteModel = { lang ->
                                    container.wakeWordModelManager.deleteModel(lang)
                                },
                                onDownloadMissingModels = {
                                    container.wakeWordModelManager
                                        .missingLangs(config.wakeWordModelMode)
                                        .forEach { lang ->
                                            container.wakeWordModelManager.downloadModel(lang)
                                        }
                                },
                                onEnableBilingualForAssistant = {
                                    if (container.wakeWordModelManager.getModelDir(WakeWordModelLang.EN) == null) {
                                        container.wakeWordModelManager.downloadModel(WakeWordModelLang.EN)
                                    }
                                    scope.launch {
                                        container.settingsRepository.updateConfig {
                                            it.copy(wakeWordModelMode = WakeWordModelMode.AUTO)
                                        }
                                    }
                                },
                                onRequestAudio = {
                                    audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                onRequestNotifications = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                onOpenOverlay = { PermissionHelper.openOverlaySettings(context) },
                                onOpenAccessibility = { PermissionHelper.openAccessibilitySettings(context) },
                                onOpenWriteSettings = { PermissionHelper.openWriteSettings(context) },
                                onOpenAppDetails = { PermissionHelper.openAppDetails(context) },
                                onOpenTtsSettings = { PermissionHelper.openTtsSettings(context) },
                                onSwitchToAutoStt = {
                                    scope.launch {
                                        container.settingsRepository.updateConfig {
                                            it.copy(sttMode = SttMode.AUTO)
                                        }
                                    }
                                },
                                onClearConversationMemory = {
                                    container.orchestrator.clearHistory()
                                },
                                onToggleTtsEnabled = { enabled ->
                                    if (!enabled) {
                                        container.ttsEngine.stop()
                                    }
                                    scope.launch {
                                        container.settingsRepository.updateConfig {
                                            it.copy(ttsEnabled = enabled)
                                        }
                                    }
                                },
                                onTestTts = { draft ->
                                    val sample = if (draft.speechLanguage.startsWith("en")) {
                                        "Hello! I am Shanchi, your voice assistant."
                                    } else {
                                        "Xin chào, mình là Shanchi, trợ lý giọng nói của bạn."
                                    }
                                    container.orchestrator.cancelActive()
                                    container.audioFocusManager.acquire()
                                    try {
                                        val ok = container.ttsEngine.speakWithConfig(
                                            text = sample,
                                            languageTag = draft.speechLanguage,
                                            config = draft
                                        )
                                        if (ok) {
                                            Result.success("Đã phát giọng nói thử nghiệm thành công!")
                                        } else {
                                            Result.failure(
                                                IllegalStateException(
                                                    container.ttsEngine.lastError.value
                                                        ?: "Không phát được giọng nói. Kiểm tra gói TTS tiếng Việt hoặc API Key Gemini/OpenAI."
                                                )
                                            )
                                        }
                                    } finally {
                                        container.audioFocusManager.release()
                                    }
                                },
                                onSave = { updated ->
                                    runCatching {
                                        if (updated.providerType == LlmProviderType.OPENAI_COMPATIBLE) {
                                            val url = updated.openAiBaseUrl.trim()
                                            require(url.startsWith("http://") || url.startsWith("https://")) {
                                                "Base URL của OpenAI phải bắt đầu bằng http:// hoặc https://."
                                            }
                                        }
                                        container.settingsRepository.updateConfig { updated }
                                        if (updated.wakeWordEnabled && !permissionStatus.recordAudio) {
                                            wakeAudioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                        "Cài đặt mới đã được lưu và áp dụng."
                                    }
                                },
                                calibrationManager = container.wakeWordCalibrationManager,
                                onApplyWakeCalibration = { summary ->
                                    container.settingsRepository.updateConfig { cur ->
                                        cur.copy(
                                            customVnWakeVariants = summary.suggestedVnVariants,
                                            customEnWakeVariants = summary.suggestedEnVariants,
                                            wakeMinAudioPeak = summary.recommendedMinPeak
                                        )
                                    }
                                },
                                onResetWakeCalibration = {
                                    container.settingsRepository.updateConfig { cur ->
                                        cur.copy(
                                            customVnWakeVariants = emptyList(),
                                            customEnWakeVariants = emptyList(),
                                            wakeMinAudioPeak = AssistantConfig.DEFAULT_WAKE_MIN_AUDIO_PEAK
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

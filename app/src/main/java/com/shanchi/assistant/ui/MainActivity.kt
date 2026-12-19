package com.shanchi.assistant.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.shanchi.assistant.core.model.LlmProviderType
import com.shanchi.assistant.core.model.SttMode
import com.shanchi.assistant.core.permissions.PermissionHelper
import com.shanchi.assistant.service.FloatingOverlayService
import com.shanchi.assistant.ui.home.HomeScreen
import com.shanchi.assistant.ui.settings.SettingsScreen
import com.shanchi.assistant.ui.theme.ShanchiColors
import com.shanchi.assistant.ui.theme.ShanchiTheme
import com.shanchi.assistant.voice.SpeechServiceDiagnostics
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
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
                val config by container.settingsRepository.configFlow.collectAsState(initial = AssistantConfig())
                val overlayRunning by FloatingOverlayService.isRunning.collectAsState()
                val ttsVietnameseReady by container.ttsEngine.isVietnameseAvailable.collectAsState()

                var selectedTab by remember { mutableIntStateOf(0) }
                var permissionStatus by remember { mutableStateOf(PermissionHelper.checkStatus(context)) }
                var speechServiceInfo by remember { mutableStateOf(SpeechServiceDiagnostics.inspect(context)) }

                val audioPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    permissionStatus = PermissionHelper.checkStatus(context)
                    if (granted) {
                        container.orchestrator.startVoiceCommand()
                    }
                }

                val notificationPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) {
                    permissionStatus = PermissionHelper.checkStatus(context)
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            permissionStatus = PermissionHelper.checkStatus(context)
                            speechServiceInfo = SpeechServiceDiagnostics.inspect(context)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                                    onClick = { selectedTab = 1 },
                                    colors = navColors,
                                    icon = { Icon(Icons.Outlined.Tune, contentDescription = "Cài đặt") },
                                    label = { Text("Cài đặt") }
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        if (selectedTab == 0) {
                            HomeScreen(
                                assistantState = assistantState,
                                config = config,
                                history = history,
                                permissionStatus = permissionStatus,
                                overlayRunning = overlayRunning,
                                ttsVietnameseReady = ttsVietnameseReady,
                                speechServiceInfo = speechServiceInfo,
                                audioLevel = audioLevel,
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
                                onClearHistory = { container.orchestrator.clearHistory() },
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
                                }
                            )
                        } else {
                            SettingsScreen(
                                config = config,
                                onSave = { updated ->
                                    scope.launch {
                                        container.settingsRepository.updateConfig { updated }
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

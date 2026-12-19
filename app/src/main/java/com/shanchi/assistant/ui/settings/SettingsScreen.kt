package com.shanchi.assistant.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.shanchi.assistant.brain.llm.GeminiHttpHelper
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.LlmProviderType
import com.shanchi.assistant.core.model.SttMode
import com.shanchi.assistant.core.model.TtsMode
import com.shanchi.assistant.core.model.WakeWordModelMode
import com.shanchi.assistant.core.permissions.PermissionStatus
import com.shanchi.assistant.ui.permissions.PermissionsChecklistCard
import com.shanchi.assistant.ui.theme.ShanchiColors
import com.shanchi.assistant.voice.SpeechServiceInfo
import com.shanchi.assistant.voice.wakeword.ModelInstallState
import com.shanchi.assistant.voice.wakeword.WakeWordController
import com.shanchi.assistant.voice.wakeword.WakeWordModelLang
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    config: AssistantConfig,
    permissionStatus: PermissionStatus,
    overlayRunning: Boolean,
    wakeWordState: WakeWordController.WakeWordState,
    modelInstallStates: Map<WakeWordModelLang, ModelInstallState>,
    ttsVietnameseReady: Boolean,
    systemTtsVietnameseReady: Boolean,
    speechServiceInfo: SpeechServiceInfo,
    onToggleOverlay: (Boolean) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onDownloadModel: (WakeWordModelLang) -> Unit,
    onCancelDownload: (WakeWordModelLang) -> Unit,
    onDeleteModel: (WakeWordModelLang) -> Unit,
    onDownloadMissingModels: () -> Unit,
    onEnableBilingualForAssistant: () -> Unit,
    onRequestAudio: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenTtsSettings: () -> Unit,
    onSwitchToAutoStt: () -> Unit,
    onToggleTtsEnabled: (Boolean) -> Unit,
    onTestTts: suspend (AssistantConfig) -> Result<String>,
    onSave: suspend (AssistantConfig) -> Result<String>
) {
    val scope = rememberCoroutineScope()
    var providerType by remember { mutableStateOf(config.providerType) }
    var geminiApiKey by remember { mutableStateOf(config.geminiApiKey) }
    var geminiModel by remember { mutableStateOf(config.geminiModel) }
    var openAiBaseUrl by remember { mutableStateOf(config.openAiBaseUrl) }
    var openAiApiKey by remember { mutableStateOf(config.openAiApiKey) }
    var openAiModel by remember { mutableStateOf(config.openAiModel) }
    var speechLanguage by remember { mutableStateOf(config.speechLanguage) }
    var sttMode by remember { mutableStateOf(config.sttMode) }
    var ttsEnabled by remember { mutableStateOf(config.ttsEnabled) }
    var ttsMode by remember { mutableStateOf(config.ttsMode) }
    var cloudTtsVoice by remember { mutableStateOf(config.cloudTtsVoice) }
    var preferLocalRouter by remember { mutableStateOf(config.preferLocalRouter) }
    var wakeWordEnabled by remember { mutableStateOf(config.wakeWordEnabled) }
    var wakeWordBackgroundEnabled by remember { mutableStateOf(config.wakeWordBackgroundEnabled) }
    var wakeWordModelMode by remember { mutableStateOf(config.wakeWordModelMode) }
    var wakeWordBeepEnabled by remember { mutableStateOf(config.wakeWordBeepEnabled) }
    var commandSilenceTimeoutMs by remember { mutableLongStateOf(config.commandSilenceTimeoutMs) }
    var commandMaxDurationMs by remember { mutableLongStateOf(config.commandMaxDurationMs) }
    var hasUnsavedEdits by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var saveDialogResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingApi by remember { mutableStateOf(false) }
    var ttsTestStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingTts by remember { mutableStateOf(false) }

    LaunchedEffect(config) {
        wakeWordEnabled = config.wakeWordEnabled
        wakeWordModelMode = config.wakeWordModelMode
        sttMode = config.sttMode
        ttsEnabled = config.ttsEnabled
        if (!hasUnsavedEdits) {
            providerType = config.providerType
            geminiApiKey = config.geminiApiKey
            geminiModel = config.geminiModel
            openAiBaseUrl = config.openAiBaseUrl
            openAiApiKey = config.openAiApiKey
            openAiModel = config.openAiModel
            speechLanguage = config.speechLanguage
            ttsMode = config.ttsMode
            cloudTtsVoice = config.cloudTtsVoice
            preferLocalRouter = config.preferLocalRouter
            wakeWordBackgroundEnabled = config.wakeWordBackgroundEnabled
            wakeWordBeepEnabled = config.wakeWordBeepEnabled
            commandSilenceTimeoutMs = config.commandSilenceTimeoutMs
            commandMaxDurationMs = config.commandMaxDurationMs
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = ShanchiColors.SkyBlue,
        unfocusedBorderColor = ShanchiColors.BorderSoft,
        focusedLabelColor = ShanchiColors.SkyBlueDeep
    )

    val radioColors = RadioButtonDefaults.colors(
        selectedColor = ShanchiColors.SkyBlue,
        unselectedColor = ShanchiColors.TextSecondary
    )

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = ShanchiColors.SkyBlue,
        uncheckedThumbColor = ShanchiColors.SkyBlue,
        uncheckedTrackColor = ShanchiColors.SkyBlueMist,
        uncheckedBorderColor = ShanchiColors.BorderSoft
    )

    val sliderColors = SliderDefaults.colors(
        thumbColor = ShanchiColors.SkyBlue,
        activeTrackColor = ShanchiColors.SkyBlue,
        inactiveTrackColor = ShanchiColors.SkyBlueMist,
        activeTickColor = Color.White,
        inactiveTickColor = ShanchiColors.SkyBlueLight
    )

    val needsSttKeyWarning = !speechServiceInfo.hasTrustedSystemService &&
        (config.sttMode == SttMode.SYSTEM ||
            (config.geminiApiKey.isBlank() && config.openAiApiKey.isBlank()))

    val needsTtsWarning = ttsEnabled &&
        !systemTtsVietnameseReady &&
        (ttsMode == TtsMode.SYSTEM || (geminiApiKey.isBlank() && openAiApiKey.isBlank()))

    val wakeSummary = buildString {
        append(if (overlayRunning) "Bong bóng: Bật" else "Bong bóng: Tắt")
        append(" · ")
        append(if (wakeWordEnabled) "Đánh thức: Bật" else "Đánh thức: Tắt")
    }

    val voiceSummary = buildString {
        append(if (speechLanguage == "vi-VN") "Tiếng Việt" else "English")
        append(" · ")
        append(
            when (sttMode) {
                SttMode.AUTO -> "STT Tự động"
                SttMode.SYSTEM -> "STT Hệ thống"
                SttMode.CLOUD_AUDIO -> "Cloud STT"
            }
        )
        append(" · ")
        append(
            if (!ttsEnabled) {
                "TTS Tắt"
            } else {
                when (ttsMode) {
                    TtsMode.AUTO -> "TTS Tự động"
                    TtsMode.SYSTEM -> "TTS Hệ thống"
                    TtsMode.CLOUD -> "Cloud TTS"
                }
            }
        )
    }

    val aiSummary = when (providerType) {
        LlmProviderType.GEMINI -> "Gemini · $geminiModel"
        LlmProviderType.OPENAI_COMPATIBLE -> "OpenAI · $openAiModel"
        LlmProviderType.LOCAL_ONLY -> "Chỉ Local Router"
    }

    saveDialogResult?.let { (success, message) ->
        AlertDialog(
            onDismissRequest = { saveDialogResult = null },
            containerColor = ShanchiColors.Surface,
            icon = {
                Icon(
                    imageVector = if (success) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = if (success) ShanchiColors.SuccessSoft else ShanchiColors.ErrorSoft,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = if (success) "Lưu cài đặt thành công" else "Lưu cài đặt thất bại",
                    style = MaterialTheme.typography.titleMedium,
                    color = ShanchiColors.TextPrimary
                )
            },
            text = {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ShanchiColors.TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = { saveDialogResult = null },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (success) ShanchiColors.SkyBlue else ShanchiColors.ErrorSoft
                    )
                ) {
                    Text("Đóng")
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Group 1: Floating Bubble & Wake Word
        item {
            ExpandableSettingsGroup(
                title = "Tiện ích & Gọi rảnh tay",
                summary = wakeSummary,
                initiallyExpanded = true
            ) {
                SettingSwitchRow(
                    title = "Bong bóng nổi",
                    subtitle = "Quả cầu điều khiển nhanh trên mọi ứng dụng",
                    checked = overlayRunning,
                    switchColors = switchColors,
                    onCheckedChange = onToggleOverlay
                )

                HorizontalDivider(color = ShanchiColors.BorderSoft)

                WakeWordStatusSection(
                    wakeWordEnabled = wakeWordEnabled,
                    wakeWordModelMode = wakeWordModelMode,
                    wakeWordState = wakeWordState,
                    modelInstallStates = modelInstallStates,
                    switchColors = switchColors,
                    onToggleWakeWord = { enabled ->
                        wakeWordEnabled = enabled
                        onToggleWakeWord(enabled)
                    },
                    onDownloadMissingModels = onDownloadMissingModels,
                    onEnableBilingualForAssistant = onEnableBilingualForAssistant
                )

                SettingSwitchRow(
                    title = "Lắng nghe cả khi chạy nền",
                    checked = wakeWordBackgroundEnabled,
                    switchColors = switchColors,
                    onCheckedChange = {
                        wakeWordBackgroundEnabled = it
                        hasUnsavedEdits = true
                    }
                )

                SettingSwitchRow(
                    title = "Phát tiếng \"tít\" khi đánh thức",
                    checked = wakeWordBeepEnabled,
                    switchColors = switchColors,
                    onCheckedChange = {
                        wakeWordBeepEnabled = it
                        hasUnsavedEdits = true
                    }
                )

                HorizontalDivider(color = ShanchiColors.BorderSoft)

                Text(
                    text = "Câu đánh thức & Mô hình offline",
                    style = MaterialTheme.typography.labelMedium,
                    color = ShanchiColors.TextSecondary
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Trợ lý đâu", "Hey assistant").forEach { phrase ->
                        FilterChip(
                            selected = true,
                            onClick = {},
                            label = { Text(phrase, style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ShanchiColors.SkyBlueMist,
                                selectedLabelColor = ShanchiColors.SkyBlueDeep
                            )
                        )
                    }
                }

                WakeWordModelMode.entries.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RadioButton(
                            selected = wakeWordModelMode == option,
                            colors = radioColors,
                            onClick = {
                                wakeWordModelMode = option
                                hasUnsavedEdits = true
                            }
                        )
                        Text(option.label, style = MaterialTheme.typography.bodySmall)
                    }
                }

                WakeWordModelLang.entries.forEach { lang ->
                    WakeWordModelRow(
                        lang = lang,
                        state = modelInstallStates[lang] ?: ModelInstallState.NotInstalled,
                        onDownload = { onDownloadModel(lang) },
                        onCancel = { onCancelDownload(lang) },
                        onDelete = { onDeleteModel(lang) }
                    )
                }
            }
        }

        // Group 2: Voice, STT & TTS
        item {
            ExpandableSettingsGroup(
                title = "Giọng nói & Ghi âm",
                summary = voiceSummary,
                initiallyExpanded = needsSttKeyWarning || needsTtsWarning,
                hasAttention = needsSttKeyWarning || needsTtsWarning
            ) {
                if (needsSttKeyWarning) {
                    val isSystemOnly = config.sttMode == SttMode.SYSTEM
                    val msg = if (isSystemOnly) {
                        "Máy thiếu Google Speech Services nên chế độ 'Hệ thống' không hoạt động. Chuyển sang 'Tự động (Cloud STT)'?"
                    } else {
                        "Máy thiếu Google Speech Services. Hãy nhập Gemini hoặc OpenAI/Groq Key ở nhóm AI bên dưới để dùng giọng nói."
                    }
                    NoticeBanner(
                        text = msg,
                        actionLabel = if (isSystemOnly) "Chuyển" else null,
                        onAction = if (isSystemOnly) onSwitchToAutoStt else null
                    )
                }

                if (!systemTtsVietnameseReady && ttsEnabled) {
                    if (needsTtsWarning) {
                        NoticeBanner(
                            text = if (ttsMode == TtsMode.SYSTEM) {
                                "Máy chưa có gói giọng đọc tiếng Việt (Android TTS). Hãy cài Google TTS hoặc chuyển sang chế độ Tự động / Cloud TTS."
                            } else {
                                "Máy chưa có gói giọng đọc tiếng Việt hệ thống. Hãy cài Google TTS hoặc nhập Gemini/OpenAI Key để dùng Cloud TTS."
                            },
                            actionLabel = "Cài đặt",
                            onAction = onOpenTtsSettings
                        )
                    } else {
                        Text(
                            text = "Máy thiếu giọng đọc hệ thống tiếng Việt — Shanchi sẽ tự động dùng Cloud TTS ($cloudTtsVoice).",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShanchiColors.SkyBlueDeep
                        )
                    }
                }

                SettingSwitchRow(
                    title = "Tự động trả lời bằng giọng nói",
                    subtitle = if (ttsEnabled) {
                        "Trợ lý sẽ tự động đọc to phản hồi (tắt khi không cần thiết)"
                    } else {
                        "Đang tắt — trợ lý chỉ hiển thị văn bản (vẫn có thể bấm nút loa để nghe lại)"
                    },
                    checked = ttsEnabled,
                    switchColors = switchColors,
                    onCheckedChange = { enabled ->
                        ttsEnabled = enabled
                        ttsTestStatus = null
                        onToggleTtsEnabled(enabled)
                    }
                )

                if (ttsEnabled) {
                    Text(
                        text = "Chế độ giọng đọc phản hồi (TTS)",
                        style = MaterialTheme.typography.labelMedium,
                        color = ShanchiColors.TextSecondary
                    )
                    TtsMode.entries.forEach { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            RadioButton(
                                selected = ttsMode == option,
                                colors = radioColors,
                                onClick = {
                                    ttsMode = option
                                    hasUnsavedEdits = true
                                    ttsTestStatus = null
                                }
                            )
                            Text(option.label, style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    if (ttsMode != TtsMode.SYSTEM) {
                        Text(
                            text = "Giọng đọc Cloud AI",
                            style = MaterialTheme.typography.labelMedium,
                            color = ShanchiColors.TextSecondary
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AssistantConfig.CLOUD_TTS_VOICES.forEach { voice ->
                                FilterChip(
                                    selected = cloudTtsVoice == voice,
                                    onClick = {
                                        cloudTtsVoice = voice
                                        hasUnsavedEdits = true
                                        ttsTestStatus = null
                                    },
                                    label = { Text(voice, style = MaterialTheme.typography.labelSmall) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = ShanchiColors.SkyBlueMist,
                                        selectedLabelColor = ShanchiColors.SkyBlueDeep
                                    )
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            enabled = !testingTts,
                            onClick = {
                                if (testingTts) return@OutlinedButton
                                testingTts = true
                                ttsTestStatus = null
                                val draftConfig = AssistantConfig(
                                    providerType = providerType,
                                    geminiApiKey = geminiApiKey,
                                    geminiModel = AssistantConfig.normalizeGeminiModel(geminiModel),
                                    openAiBaseUrl = openAiBaseUrl.ifBlank { "https://api.openai.com/v1" },
                                    openAiApiKey = openAiApiKey,
                                    openAiModel = openAiModel.ifBlank { "gpt-4o-mini" },
                                    speechLanguage = speechLanguage,
                                    sttMode = sttMode,
                                    ttsEnabled = true,
                                    ttsMode = ttsMode,
                                    cloudTtsVoice = cloudTtsVoice,
                                    preferLocalRouter = preferLocalRouter,
                                    wakeWordEnabled = wakeWordEnabled,
                                    wakeWordBackgroundEnabled = wakeWordBackgroundEnabled,
                                    wakeWordModelMode = wakeWordModelMode,
                                    wakeWordBeepEnabled = wakeWordBeepEnabled,
                                    commandSilenceTimeoutMs = AssistantConfig.clampSilenceTimeoutMs(commandSilenceTimeoutMs),
                                    commandMaxDurationMs = AssistantConfig.clampMaxDurationMs(commandMaxDurationMs),
                                    commandNoSpeechTimeoutMs = config.commandNoSpeechTimeoutMs
                                )
                                scope.launch {
                                    val res = onTestTts(draftConfig)
                                    ttsTestStatus = res.fold(
                                        onSuccess = { true to it },
                                        onFailure = { false to (it.message ?: "Không phát được giọng nói.") }
                                    )
                                    testingTts = false
                                }
                            },
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
                        ) {
                            Text(if (testingTts) "Đang phát..." else "Nghe thử giọng nói")
                        }
                    }
                    ttsTestStatus?.let { (ok, msg) ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ok) ShanchiColors.SkyBlueDeep else ShanchiColors.ErrorSoft
                        )
                    }
                }

                Text(
                    text = "Ngôn ngữ giọng nói",
                    style = MaterialTheme.typography.labelMedium,
                    color = ShanchiColors.TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = speechLanguage == "vi-VN",
                            colors = radioColors,
                            onClick = {
                                speechLanguage = "vi-VN"
                                hasUnsavedEdits = true
                            }
                        )
                        Text("Tiếng Việt", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = speechLanguage == "en-US",
                            colors = radioColors,
                            onClick = {
                                speechLanguage = "en-US"
                                hasUnsavedEdits = true
                            }
                        )
                        Text("English", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                HorizontalDivider(color = ShanchiColors.BorderSoft)

                Text(
                    text = "Chế độ nhận diện giọng nói (STT)",
                    style = MaterialTheme.typography.labelMedium,
                    color = ShanchiColors.TextSecondary
                )
                SttMode.entries.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RadioButton(
                            selected = sttMode == option,
                            colors = radioColors,
                            onClick = {
                                sttMode = option
                                hasUnsavedEdits = true
                            }
                        )
                        Text(option.label, style = MaterialTheme.typography.bodySmall)
                    }
                }

                HorizontalDivider(color = ShanchiColors.BorderSoft)

                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Tự gửi lệnh sau khi im lặng: ${
                            String.format(Locale.US, "%.1f", commandSilenceTimeoutMs / 1000f)
                        } giây",
                        style = MaterialTheme.typography.bodySmall,
                        color = ShanchiColors.TextPrimary
                    )
                    Slider(
                        value = commandSilenceTimeoutMs.toFloat(),
                        onValueChange = { raw ->
                            commandSilenceTimeoutMs = ((raw / 500f).roundToInt() * 500L)
                                .coerceIn(1_000L, 4_000L)
                            hasUnsavedEdits = true
                        },
                        valueRange = 1000f..4000f,
                        steps = 5,
                        colors = sliderColors
                    )
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Thời lượng ghi âm tối đa: ${commandMaxDurationMs / 1000} giây",
                        style = MaterialTheme.typography.bodySmall,
                        color = ShanchiColors.TextPrimary
                    )
                    Slider(
                        value = commandMaxDurationMs.toFloat(),
                        onValueChange = { raw ->
                            commandMaxDurationMs = ((raw / 5000f).roundToInt() * 5000L)
                                .coerceIn(5_000L, 30_000L)
                            hasUnsavedEdits = true
                        },
                        valueRange = 5000f..30000f,
                        steps = 4,
                        colors = sliderColors
                    )
                }
            }
        }

        // Group 3: AI Brain & API
        item {
            ExpandableSettingsGroup(
                title = "Bộ não AI & API",
                summary = aiSummary,
                initiallyExpanded = false
            ) {
                LlmProviderType.entries.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RadioButton(
                            selected = providerType == option,
                            colors = radioColors,
                            onClick = {
                                providerType = option
                                hasUnsavedEdits = true
                            }
                        )
                        Text(option.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                SettingSwitchRow(
                    title = "Ưu tiên Local Router (nhanh, offline)",
                    checked = preferLocalRouter,
                    switchColors = switchColors,
                    onCheckedChange = {
                        preferLocalRouter = it
                        hasUnsavedEdits = true
                    }
                )

                if (providerType == LlmProviderType.GEMINI) {
                    HorizontalDivider(color = ShanchiColors.BorderSoft)
                    OutlinedTextField(
                        value = geminiApiKey,
                        onValueChange = {
                            geminiApiKey = it
                            hasUnsavedEdits = true
                            testStatus = null
                        },
                        label = { Text("Gemini API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = geminiModel,
                        onValueChange = {
                            geminiModel = it
                            hasUnsavedEdits = true
                            testStatus = null
                        },
                        label = { Text("Model") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.5-pro").forEach { preset ->
                            FilterChip(
                                selected = geminiModel == preset,
                                onClick = {
                                    geminiModel = preset
                                    hasUnsavedEdits = true
                                    testStatus = null
                                },
                                label = { Text(preset, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ShanchiColors.SkyBlueMist,
                                    selectedLabelColor = ShanchiColors.SkyBlueDeep
                                )
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            if (testingApi) return@OutlinedButton
                            testingApi = true
                            testStatus = null
                            scope.launch {
                                val res = GeminiHttpHelper.testConnection(geminiApiKey, geminiModel)
                                testStatus = res.fold(
                                    onSuccess = { true to it },
                                    onFailure = { false to (it.message ?: "Lỗi kết nối.") }
                                )
                                testingApi = false
                            }
                        },
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
                    ) {
                        Text(if (testingApi) "Đang kiểm tra..." else "Kiểm tra kết nối Gemini")
                    }
                    testStatus?.let { (ok, msg) ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ok) ShanchiColors.SkyBlueDeep else ShanchiColors.ErrorSoft
                        )
                    }
                } else if (providerType == LlmProviderType.OPENAI_COMPATIBLE) {
                    HorizontalDivider(color = ShanchiColors.BorderSoft)
                    OutlinedTextField(
                        value = openAiBaseUrl,
                        onValueChange = {
                            openAiBaseUrl = it
                            hasUnsavedEdits = true
                        },
                        label = { Text("Base URL") },
                        placeholder = { Text("https://api.openai.com/v1") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = openAiApiKey,
                        onValueChange = {
                            openAiApiKey = it
                            hasUnsavedEdits = true
                        },
                        label = { Text("API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = openAiModel,
                        onValueChange = {
                            openAiModel = it
                            hasUnsavedEdits = true
                        },
                        label = { Text("Model") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Group 4: System Permissions
        item {
            PermissionsChecklistCard(
                status = permissionStatus,
                onRequestAudio = onRequestAudio,
                onRequestNotifications = onRequestNotifications,
                onOpenOverlay = onOpenOverlay,
                onOpenAccessibility = onOpenAccessibility,
                onOpenWriteSettings = onOpenWriteSettings,
                onOpenAppDetails = onOpenAppDetails
            )
        }

        // Save button
        item {
            Button(
                enabled = !isSaving,
                onClick = {
                    if (isSaving) return@Button
                    isSaving = true
                    val nextConfig = AssistantConfig(
                        providerType = providerType,
                        geminiApiKey = geminiApiKey,
                        geminiModel = AssistantConfig.normalizeGeminiModel(geminiModel),
                        openAiBaseUrl = openAiBaseUrl.ifBlank { "https://api.openai.com/v1" },
                        openAiApiKey = openAiApiKey,
                        openAiModel = openAiModel.ifBlank { "gpt-4o-mini" },
                        speechLanguage = speechLanguage,
                        sttMode = sttMode,
                        ttsEnabled = ttsEnabled,
                        ttsMode = ttsMode,
                        cloudTtsVoice = cloudTtsVoice,
                        preferLocalRouter = preferLocalRouter,
                        wakeWordEnabled = wakeWordEnabled,
                        wakeWordBackgroundEnabled = wakeWordBackgroundEnabled,
                        wakeWordModelMode = wakeWordModelMode,
                        wakeWordBeepEnabled = wakeWordBeepEnabled,
                        commandSilenceTimeoutMs = AssistantConfig.clampSilenceTimeoutMs(commandSilenceTimeoutMs),
                        commandMaxDurationMs = AssistantConfig.clampMaxDurationMs(commandMaxDurationMs),
                        commandNoSpeechTimeoutMs = config.commandNoSpeechTimeoutMs
                    )
                    scope.launch {
                        val result = onSave(nextConfig)
                        isSaving = false
                        result.fold(
                            onSuccess = { msg ->
                                hasUnsavedEdits = false
                                saveDialogResult = true to msg
                            },
                            onFailure = { err ->
                                saveDialogResult = false to (err.message?.takeIf { it.isNotBlank() }
                                    ?: "Không thể lưu cài đặt. Vui lòng thử lại.")
                            }
                        )
                    }
                },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = ShanchiColors.SkyBlue),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(if (isSaving) "Đang lưu..." else "Lưu cài đặt")
            }
        }
    }
}

@Composable
private fun WakeWordStatusSection(
    wakeWordEnabled: Boolean,
    wakeWordModelMode: WakeWordModelMode,
    wakeWordState: WakeWordController.WakeWordState,
    modelInstallStates: Map<WakeWordModelLang, ModelInstallState>,
    switchColors: androidx.compose.material3.SwitchColors,
    onToggleWakeWord: (Boolean) -> Unit,
    onDownloadMissingModels: () -> Unit,
    onEnableBilingualForAssistant: () -> Unit
) {
    val subtitle = when (wakeWordState) {
        WakeWordController.WakeWordState.Disabled ->
            "Nói \"Trợ lý đâu\" hoặc \"Hey assistant\" để tự ghi âm"
        WakeWordController.WakeWordState.PermissionRequired ->
            "Cần cấp quyền Micro để lắng nghe câu đánh thức"
        is WakeWordController.WakeWordState.ModelMissing ->
            "Chưa tải mô hình nhận diện offline"
        WakeWordController.WakeWordState.LoadingModel ->
            "Đang nạp mô hình offline..."
        is WakeWordController.WakeWordState.Listening ->
            "Đang chờ: ${wakeWordState.phrases.joinToString(" · ")}"
        is WakeWordController.WakeWordState.WakeTriggered ->
            "Đã nhận \"${wakeWordState.phrase}\" — chuẩn bị ghi âm"
        WakeWordController.WakeWordState.PausedForAssistant ->
            "Đang tạm dừng để xử lý lệnh"
        is WakeWordController.WakeWordState.Error ->
            wakeWordState.message
    }

    val requiredLangs = remember(wakeWordModelMode, modelInstallStates) {
        when (wakeWordModelMode) {
            WakeWordModelMode.AUTO -> {
                val installed = WakeWordModelLang.entries.filter {
                    modelInstallStates[it] is ModelInstallState.Ready
                }
                installed.ifEmpty { listOf(WakeWordModelLang.VN) }
            }
            WakeWordModelMode.VIETNAMESE -> listOf(WakeWordModelLang.VN)
            WakeWordModelMode.ENGLISH -> listOf(WakeWordModelLang.EN)
            WakeWordModelMode.BILINGUAL -> listOf(WakeWordModelLang.VN, WakeWordModelLang.EN)
        }
    }
    val enState = modelInstallStates[WakeWordModelLang.EN] ?: ModelInstallState.NotInstalled
    val englishModelActive = WakeWordModelLang.EN in requiredLangs && enState is ModelInstallState.Ready
    val needsEnglishUpgrade = wakeWordEnabled && !englishModelActive &&
        enState !is ModelInstallState.Downloading && enState !is ModelInstallState.Extracting
    val requiredStates = requiredLangs.map { it to (modelInstallStates[it] ?: ModelInstallState.NotInstalled) }
    val downloadingStates = requiredStates.mapNotNull { (lang, state) ->
        (state as? ModelInstallState.Downloading)?.let { lang to it }
    }
    val extractingLangs = requiredStates.filter { (_, state) -> state is ModelInstallState.Extracting }
        .map { (lang, _) -> lang }
    val errorStates = requiredStates.mapNotNull { (lang, state) ->
        (state as? ModelInstallState.Error)?.let { lang to it }
    }
    val hasNotInstalled = requiredStates.any { (_, state) -> state is ModelInstallState.NotInstalled }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingSwitchRow(
            title = "Gọi rảnh tay (Wake Word)",
            subtitle = subtitle,
            subtitleError = wakeWordState is WakeWordController.WakeWordState.Error,
            checked = wakeWordEnabled,
            switchColors = switchColors,
            onCheckedChange = onToggleWakeWord
        )

        if (wakeWordEnabled && downloadingStates.isEmpty() && extractingLangs.isEmpty() &&
            (hasNotInstalled || errorStates.isNotEmpty() || wakeWordState is WakeWordController.WakeWordState.ModelMissing)
        ) {
            OutlinedButton(
                onClick = onDownloadMissingModels,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, ShanchiColors.BorderSoft),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text("Tải model còn thiếu", color = ShanchiColors.SkyBlueDeep)
            }
        }

        if (needsEnglishUpgrade) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (enState is ModelInstallState.Ready) {
                        "Bật model English để nhận \"Hey assistant\""
                    } else {
                        "Tải thêm model English (~40 MB) để nhận \"Hey assistant\""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ShanchiColors.WarningText,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onEnableBilingualForAssistant) {
                    Text(
                        text = if (enState is ModelInstallState.Ready) "Bật ngay" else "Tải & Bật",
                        color = ShanchiColors.SkyBlueDeep
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandableSettingsGroup(
    title: String,
    summary: String,
    initiallyExpanded: Boolean,
    hasAttention: Boolean = false,
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }

    LaunchedEffect(hasAttention) {
        if (hasAttention) {
            expanded = true
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ShanchiColors.Surface,
        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = ShanchiColors.TextPrimary
                    )
                    if (!expanded) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasAttention) ShanchiColors.WarningText else ShanchiColors.TextSecondary
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = ShanchiColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    subtitleError: Boolean = false,
    checked: Boolean,
    switchColors: androidx.compose.material3.SwitchColors,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = ShanchiColors.TextPrimary
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (subtitleError) ShanchiColors.ErrorSoft else ShanchiColors.TextSecondary
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = switchColors
        )
    }
}

@Composable
private fun NoticeBanner(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = ShanchiColors.WarningBg,
        border = BorderStroke(1.dp, Color(0xFFFDE68A))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = ShanchiColors.WarningText,
                modifier = Modifier.weight(1f)
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) {
                    Text(actionLabel, color = ShanchiColors.SkyBlueDeep)
                }
            }
        }
    }
}

@Composable
private fun WakeWordModelRow(
    lang: WakeWordModelLang,
    state: ModelInstallState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = ShanchiColors.SurfaceSubtle,
        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = lang.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ShanchiColors.TextPrimary
                    )
                    Text(
                        text = lang.sizeLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = ShanchiColors.TextSecondary
                    )
                }

                when (state) {
                    ModelInstallState.NotInstalled -> {
                        OutlinedButton(
                            onClick = onDownload,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, ShanchiColors.BorderSoft),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text("Tải về", color = ShanchiColors.SkyBlueDeep)
                        }
                    }
                    is ModelInstallState.Downloading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${state.progressPercent}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = ShanchiColors.SkyBlueDeep
                            )
                            TextButton(onClick = onCancel) {
                                Text("Hủy", color = ShanchiColors.TextSecondary)
                            }
                        }
                    }
                    ModelInstallState.Extracting -> {
                        Text(
                            text = "Đang giải nén...",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShanchiColors.SkyBlueDeep
                        )
                    }
                    is ModelInstallState.Ready -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Đã sẵn sàng",
                                style = MaterialTheme.typography.bodySmall,
                                color = ShanchiColors.SuccessSoft
                            )
                            TextButton(onClick = onDelete) {
                                Text("Xóa", color = ShanchiColors.ErrorSoft)
                            }
                        }
                    }
                    is ModelInstallState.Error -> {
                        OutlinedButton(
                            onClick = onDownload,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, ShanchiColors.BorderSoft),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text("Thử lại", color = ShanchiColors.SkyBlueDeep)
                        }
                    }
                }
            }

            if (state is ModelInstallState.Downloading) {
                LinearProgressIndicator(
                    progress = { state.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = ShanchiColors.SkyBlue,
                    trackColor = ShanchiColors.SkyBlueMist
                )
            } else if (state is ModelInstallState.Extracting) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = ShanchiColors.SkyBlue,
                    trackColor = ShanchiColors.SkyBlueMist
                )
            } else if (state is ModelInstallState.Error) {
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = ShanchiColors.ErrorSoft
                )
            }
        }
    }
}

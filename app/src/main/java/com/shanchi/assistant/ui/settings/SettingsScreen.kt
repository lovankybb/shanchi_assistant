package com.shanchi.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import com.shanchi.assistant.core.model.WakeWordModelMode
import com.shanchi.assistant.ui.theme.ShanchiColors
import com.shanchi.assistant.voice.wakeword.ModelInstallState
import com.shanchi.assistant.voice.wakeword.WakeWordModelLang
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    config: AssistantConfig,
    modelInstallStates: Map<WakeWordModelLang, ModelInstallState>,
    onDownloadModel: (WakeWordModelLang) -> Unit,
    onCancelDownload: (WakeWordModelLang) -> Unit,
    onDeleteModel: (WakeWordModelLang) -> Unit,
    onSave: (AssistantConfig) -> Unit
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
    var preferLocalRouter by remember { mutableStateOf(config.preferLocalRouter) }
    var wakeWordEnabled by remember { mutableStateOf(config.wakeWordEnabled) }
    var wakeWordBackgroundEnabled by remember { mutableStateOf(config.wakeWordBackgroundEnabled) }
    var wakeWordModelMode by remember { mutableStateOf(config.wakeWordModelMode) }
    var wakeWordBeepEnabled by remember { mutableStateOf(config.wakeWordBeepEnabled) }
    var commandSilenceTimeoutMs by remember { mutableLongStateOf(config.commandSilenceTimeoutMs) }
    var commandMaxDurationMs by remember { mutableLongStateOf(config.commandMaxDurationMs) }
    var savedBanner by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingApi by remember { mutableStateOf(false) }

    LaunchedEffect(config) {
        providerType = config.providerType
        geminiApiKey = config.geminiApiKey
        geminiModel = config.geminiModel
        openAiBaseUrl = config.openAiBaseUrl
        openAiApiKey = config.openAiApiKey
        openAiModel = config.openAiModel
        speechLanguage = config.speechLanguage
        sttMode = config.sttMode
        ttsEnabled = config.ttsEnabled
        preferLocalRouter = config.preferLocalRouter
        wakeWordEnabled = config.wakeWordEnabled
        wakeWordBackgroundEnabled = config.wakeWordBackgroundEnabled
        wakeWordModelMode = config.wakeWordModelMode
        wakeWordBeepEnabled = config.wakeWordBeepEnabled
        commandSilenceTimeoutMs = config.commandSilenceTimeoutMs
        commandMaxDurationMs = config.commandMaxDurationMs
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SettingsCard(title = "Bộ não AI") {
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
                                savedBanner = false
                            }
                        )
                        Text(option.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Ưu tiên Local Router (nhanh, offline)",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = preferLocalRouter,
                        onCheckedChange = { preferLocalRouter = it; savedBanner = false },
                        colors = switchColors
                    )
                }
            }
        }

        if (providerType == LlmProviderType.GEMINI) {
            item {
                SettingsCard(title = "Gemini API") {
                    OutlinedTextField(
                        value = geminiApiKey,
                        onValueChange = { geminiApiKey = it; savedBanner = false; testStatus = null },
                        label = { Text("Gemini API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = geminiModel,
                        onValueChange = { geminiModel = it; savedBanner = false; testStatus = null },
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
                                    savedBanner = false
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
                }
            }
        }

        if (providerType == LlmProviderType.OPENAI_COMPATIBLE) {
            item {
                SettingsCard(title = "OpenAI-compatible") {
                    OutlinedTextField(
                        value = openAiBaseUrl,
                        onValueChange = { openAiBaseUrl = it; savedBanner = false },
                        label = { Text("Base URL") },
                        placeholder = { Text("https://api.openai.com/v1") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = openAiApiKey,
                        onValueChange = { openAiApiKey = it; savedBanner = false },
                        label = { Text("API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = openAiModel,
                        onValueChange = { openAiModel = it; savedBanner = false },
                        label = { Text("Model") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item {
            SettingsCard(title = "Giọng nói & Ngôn ngữ") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Đọc phản hồi bằng giọng nói (TTS)", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = ttsEnabled,
                        onCheckedChange = { ttsEnabled = it; savedBanner = false },
                        colors = switchColors
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = speechLanguage == "vi-VN",
                            colors = radioColors,
                            onClick = { speechLanguage = "vi-VN"; savedBanner = false }
                        )
                        Text("Tiếng Việt", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = speechLanguage == "en-US",
                            colors = radioColors,
                            onClick = { speechLanguage = "en-US"; savedBanner = false }
                        )
                        Text("English", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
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
                                savedBanner = false
                            }
                        )
                        Text(option.label, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        item {
            SettingsCard(title = "Câu đánh thức & Tự động thực thi") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Bật gọi câu đánh thức (Wake Word)",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = wakeWordEnabled,
                        onCheckedChange = { wakeWordEnabled = it; savedBanner = false },
                        colors = switchColors
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Lắng nghe cả khi chạy nền",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = wakeWordBackgroundEnabled,
                        onCheckedChange = { wakeWordBackgroundEnabled = it; savedBanner = false },
                        colors = switchColors
                    )
                }

                Text(
                    text = "Câu đánh thức tối ưu cố định",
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

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Mô hình nhận diện offline",
                    style = MaterialTheme.typography.labelMedium,
                    color = ShanchiColors.TextSecondary
                )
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
                                savedBanner = false
                            }
                        )
                        Text(option.label, style = MaterialTheme.typography.bodySmall)
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Quản lý model offline",
                    style = MaterialTheme.typography.labelMedium,
                    color = ShanchiColors.TextSecondary
                )
                WakeWordModelLang.entries.forEach { lang ->
                    WakeWordModelRow(
                        lang = lang,
                        state = modelInstallStates[lang] ?: ModelInstallState.NotInstalled,
                        onDownload = { onDownloadModel(lang) },
                        onCancel = { onCancelDownload(lang) },
                        onDelete = { onDeleteModel(lang) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Phát tiếng \"tít\" khi nhận diện câu đánh thức",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = wakeWordBeepEnabled,
                        onCheckedChange = { wakeWordBeepEnabled = it; savedBanner = false },
                        colors = switchColors
                    )
                }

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
                            savedBanner = false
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
                            savedBanner = false
                        },
                        valueRange = 5000f..30000f,
                        steps = 4,
                        colors = sliderColors
                    )
                }
            }
        }

        item {
            Button(
                onClick = {
                    onSave(
                        AssistantConfig(
                            providerType = providerType,
                            geminiApiKey = geminiApiKey,
                            geminiModel = AssistantConfig.normalizeGeminiModel(geminiModel),
                            openAiBaseUrl = openAiBaseUrl.ifBlank { "https://api.openai.com/v1" },
                            openAiApiKey = openAiApiKey,
                            openAiModel = openAiModel.ifBlank { "gpt-4o-mini" },
                            speechLanguage = speechLanguage,
                            sttMode = sttMode,
                            ttsEnabled = ttsEnabled,
                            preferLocalRouter = preferLocalRouter,
                            wakeWordEnabled = wakeWordEnabled,
                            wakeWordBackgroundEnabled = wakeWordBackgroundEnabled,
                            wakeWordModelMode = wakeWordModelMode,
                            wakeWordBeepEnabled = wakeWordBeepEnabled,
                            commandSilenceTimeoutMs = AssistantConfig.clampSilenceTimeoutMs(commandSilenceTimeoutMs),
                            commandMaxDurationMs = AssistantConfig.clampMaxDurationMs(commandMaxDurationMs),
                            commandNoSpeechTimeoutMs = config.commandNoSpeechTimeoutMs
                        )
                    )
                    savedBanner = true
                },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = ShanchiColors.SkyBlue),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text("Lưu cài đặt")
            }
            if (savedBanner) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Đã lưu cài đặt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ShanchiColors.SkyBlueDeep
                )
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

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ShanchiColors.Surface,
        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = ShanchiColors.TextPrimary
            )
            content()
        }
    }
}

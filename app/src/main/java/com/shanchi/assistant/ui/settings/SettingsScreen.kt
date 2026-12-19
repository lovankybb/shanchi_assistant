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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.shanchi.assistant.ui.theme.ShanchiColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    config: AssistantConfig,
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
                            preferLocalRouter = preferLocalRouter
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

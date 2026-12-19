package com.shanchi.assistant.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.core.model.ConversationEntry
import com.shanchi.assistant.core.model.SttMode
import com.shanchi.assistant.core.permissions.PermissionStatus
import com.shanchi.assistant.ui.permissions.PermissionsChecklistCard
import com.shanchi.assistant.ui.theme.ShanchiColors
import com.shanchi.assistant.voice.SpeechServiceInfo

@Composable
fun HomeScreen(
    assistantState: AssistantState,
    config: AssistantConfig,
    history: List<ConversationEntry>,
    permissionStatus: PermissionStatus,
    overlayRunning: Boolean,
    ttsVietnameseReady: Boolean,
    speechServiceInfo: SpeechServiceInfo,
    audioLevel: Float,
    onVoiceClick: () -> Unit,
    onCancelClick: () -> Unit,
    onConfirmPending: () -> Unit,
    onRejectPending: () -> Unit,
    onSubmitText: (String) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onClearHistory: () -> Unit,
    onRequestAudio: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenTtsSettings: () -> Unit,
    onSwitchToAutoStt: () -> Unit
) {
    var typedCommand by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            HeroVoiceSection(
                state = assistantState,
                audioLevel = audioLevel,
                onVoiceClick = onVoiceClick,
                onCancelClick = onCancelClick,
                onConfirmPending = onConfirmPending,
                onRejectPending = onRejectPending
            )
        }

        item {
            MinimalCommandBar(
                value = typedCommand,
                onValueChange = { typedCommand = it },
                onSend = {
                    if (typedCommand.isNotBlank()) {
                        onSubmitText(typedCommand)
                        typedCommand = ""
                    }
                }
            )
        }

        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = ShanchiColors.Surface,
                border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bong bóng nổi",
                            style = MaterialTheme.typography.titleMedium,
                            color = ShanchiColors.TextPrimary
                        )
                        Text(
                            text = "Điều khiển nhanh trên mọi ứng dụng",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShanchiColors.TextSecondary
                        )
                    }
                    Switch(
                        checked = overlayRunning,
                        onCheckedChange = onToggleOverlay,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = ShanchiColors.SkyBlue,
                            uncheckedThumbColor = ShanchiColors.SkyBlue,
                            uncheckedTrackColor = ShanchiColors.SkyBlueMist,
                            uncheckedBorderColor = ShanchiColors.BorderSoft
                        )
                    )
                }
            }
        }

        val needsSttKeyWarning = !speechServiceInfo.hasTrustedSystemService &&
            (config.sttMode == SttMode.SYSTEM ||
                (config.geminiApiKey.isBlank() && config.openAiApiKey.isBlank()))

        if (needsSttKeyWarning) {
            item {
                val isSystemOnly = config.sttMode == SttMode.SYSTEM
                val msg = if (isSystemOnly) {
                    "Máy thiếu Google Speech Services nên chế độ 'Hệ thống' không hoạt động. Chuyển sang 'Tự động (Cloud STT)'?"
                } else {
                    "Máy thiếu Google Speech Services. Hãy nhập Gemini hoặc OpenAI/Groq Key trong Cài đặt để dùng giọng nói."
                }
                NoticeBanner(
                    text = msg,
                    actionLabel = if (isSystemOnly) "Chuyển" else null,
                    onAction = if (isSystemOnly) onSwitchToAutoStt else null
                )
            }
        }

        if (!ttsVietnameseReady) {
            item {
                NoticeBanner(
                    text = "Chưa có gói giọng đọc tiếng Việt (TTS).",
                    actionLabel = "Cài đặt",
                    onAction = onOpenTtsSettings
                )
            }
        }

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

        if (history.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Gần đây",
                        style = MaterialTheme.typography.titleMedium,
                        color = ShanchiColors.TextSecondary
                    )
                    TextButton(onClick = onClearHistory) {
                        Text("Xóa", color = ShanchiColors.SkyBlueDeep)
                    }
                }
            }

            items(history.take(6), key = { it.id }) { entry ->
                MinimalHistoryBubble(entry)
            }
        } else {
            item {
                Text(
                    text = "Thử nói: \"Bật đèn pin\" · \"Tăng âm lượng\" · \"Mở YouTube\" · \"Hẹn giờ 5 phút\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = ShanchiColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun HeroVoiceSection(
    state: AssistantState,
    audioLevel: Float,
    onVoiceClick: () -> Unit,
    onCancelClick: () -> Unit,
    onConfirmPending: () -> Unit,
    onRejectPending: () -> Unit
) {
    val isListening = state is AssistantState.Listening
    val isBusy = state is AssistantState.Thinking ||
        state is AssistantState.Executing ||
        state is AssistantState.Speaking

    val primaryText = when (state) {
        AssistantState.Idle -> "Chạm để nói"
        is AssistantState.Listening -> state.partialText.ifBlank { "Đang lắng nghe..." }
        is AssistantState.Thinking -> "Đang xử lý \"${state.transcript}\""
        is AssistantState.AwaitingConfirmation -> state.confirmation.prompt
        is AssistantState.Executing -> "Đang thực hiện..."
        is AssistantState.Speaking -> state.text
        is AssistantState.Error -> state.message
    }

    val subHint = when (state) {
        AssistantState.Idle -> "Ra lệnh điều khiển điện thoại bằng giọng nói"
        is AssistantState.Listening -> "Chạm lại vào vòng tròn khi nói xong"
        is AssistantState.Executing -> state.toolName
        else -> null
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = ShanchiColors.Surface,
        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ListeningOrb(
                state = state,
                audioLevel = audioLevel,
                onClick = onVoiceClick
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = primaryText,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (state is AssistantState.Error) ShanchiColors.ErrorSoft else ShanchiColors.TextPrimary,
                textAlign = TextAlign.Center
            )

            if (subHint != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = ShanchiColors.TextSecondary,
                    textAlign = TextAlign.Center
                )
            }

            if (state is AssistantState.AwaitingConfirmation) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onRejectPending,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
                    ) {
                        Text("Hủy", color = ShanchiColors.TextSecondary)
                    }
                    Button(
                        onClick = onConfirmPending,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = ShanchiColors.SkyBlue)
                    ) {
                        Text("Xác nhận")
                    }
                }
            } else if (isBusy || isListening) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(onClick = onCancelClick) {
                    Text("Dừng", color = ShanchiColors.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun MinimalCommandBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = ShanchiColors.Surface,
        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        text = "Nhập lệnh nhanh...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ShanchiColors.TextSecondary
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = ShanchiColors.TextPrimary),
                    cursorBrush = SolidColor(ShanchiColors.SkyBlue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                onClick = onSend,
                shape = CircleShape,
                color = if (value.isNotBlank()) ShanchiColors.SkyBlue else ShanchiColors.SkyBlueMist,
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Gửi lệnh",
                        tint = if (value.isNotBlank()) Color.White else ShanchiColors.SkyBlue,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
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
        shape = RoundedCornerShape(16.dp),
        color = ShanchiColors.WarningBg,
        border = BorderStroke(1.dp, Color(0xFFFDE68A))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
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
private fun MinimalHistoryBubble(entry: ConversationEntry) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(
                shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                color = ShanchiColors.SkyBlueMist,
                modifier = Modifier.widthIn(max = 280.dp)
            ) {
                Text(
                    text = entry.userText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ShanchiColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            Surface(
                shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
                color = ShanchiColors.Surface,
                border = BorderStroke(1.dp, ShanchiColors.BorderSoft),
                modifier = Modifier.widthIn(max = 300.dp)
            ) {
                Text(
                    text = entry.assistantReply,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.success) ShanchiColors.TextSecondary else ShanchiColors.ErrorSoft,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}

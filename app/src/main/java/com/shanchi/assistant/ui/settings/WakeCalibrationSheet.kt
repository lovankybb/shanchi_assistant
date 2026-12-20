package com.shanchi.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.ui.theme.ShanchiColors
import com.shanchi.assistant.voice.wakeword.ModelInstallState
import com.shanchi.assistant.voice.wakeword.WakeCalibrationAnalyzer
import com.shanchi.assistant.voice.wakeword.WakeCalibrationSample
import com.shanchi.assistant.voice.wakeword.WakeCalibrationSummary
import com.shanchi.assistant.voice.wakeword.WakeNoiseBaseline
import com.shanchi.assistant.voice.wakeword.WakeWordCalibrationManager
import com.shanchi.assistant.voice.wakeword.WakeWordModelLang
import kotlinx.coroutines.launch
import java.util.Locale

private enum class CalibrationStep {
    BASELINE,
    RECORD_VN,
    RECORD_EN,
    SUMMARY
}

@Composable
fun WakeCalibrationDialog(
    calibrationManager: WakeWordCalibrationManager,
    config: AssistantConfig,
    modelInstallStates: Map<WakeWordModelLang, ModelInstallState>,
    onApplyOptimization: suspend (WakeCalibrationSummary) -> Unit,
    onResetCalibration: suspend () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    val isRecording by calibrationManager.isRecording.collectAsState()
    val audioLevel by calibrationManager.audioLevel.collectAsState()
    val livePeak by calibrationManager.livePeak.collectAsState()
    val liveFreeformText by calibrationManager.liveFreeformText.collectAsState()
    val lastError by calibrationManager.lastError.collectAsState()

    val vnReady = modelInstallStates[WakeWordModelLang.VN] is ModelInstallState.Ready
    val enReady = modelInstallStates[WakeWordModelLang.EN] is ModelInstallState.Ready

    var step by remember { mutableStateOf(CalibrationStep.BASELINE) }
    var baseline by remember { mutableStateOf<WakeNoiseBaseline?>(null) }
    var attemptIndex by remember { mutableIntStateOf(1) }
    val vnSamples = remember { mutableStateListOf<WakeCalibrationSample>() }
    val enSamples = remember { mutableStateListOf<WakeCalibrationSample>() }
    var currentResult by remember { mutableStateOf<WakeCalibrationSample?>(null) }
    var copiedNote by remember { mutableStateOf(false) }
    var appliedNote by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        calibrationManager.enterCalibrationSession()
    }
    DisposableEffect(Unit) {
        onDispose {
            calibrationManager.exitCalibrationSession()
        }
    }

    val totalPerPhrase = WakeWordCalibrationManager.TARGET_ATTEMPTS_PER_PHRASE
    val summary = remember(step, baseline, vnSamples.size, enSamples.size, config.wakeMinAudioPeak) {
        if (step == CalibrationStep.SUMMARY) {
            WakeCalibrationAnalyzer.summarize(
                baseline = baseline,
                vnSamples = vnSamples.toList(),
                enSamples = enSamples.toList(),
                currentMinPeak = config.wakeMinAudioPeak
            )
        } else {
            null
        }
    }

    fun recordOrReplaceSample(sample: WakeCalibrationSample) {
        val targetList = if (sample.lang == WakeWordModelLang.VN) vnSamples else enSamples
        val existingIdx = targetList.indexOfFirst { it.attemptIndex == sample.attemptIndex }
        if (existingIdx >= 0) {
            targetList[existingIdx] = sample
        } else {
            targetList.add(sample)
        }
        currentResult = sample
    }

    fun advanceStepOrAttempt() {
        currentResult = null
        when (step) {
            CalibrationStep.RECORD_VN -> {
                if (attemptIndex < totalPerPhrase) {
                    attemptIndex++
                } else {
                    attemptIndex = 1
                    step = if (enReady) CalibrationStep.RECORD_EN else CalibrationStep.SUMMARY
                }
            }
            CalibrationStep.RECORD_EN -> {
                if (attemptIndex < totalPerPhrase) {
                    attemptIndex++
                } else {
                    step = CalibrationStep.SUMMARY
                }
            }
            else -> Unit
        }
    }

    Dialog(
        onDismissRequest = {
            if (!isRecording) onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            shape = RoundedCornerShape(24.dp),
            color = ShanchiColors.Surface,
            border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Hiệu chỉnh Wake Word",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ShanchiColors.TextPrimary
                        )
                        Text(
                            text = when (step) {
                                CalibrationStep.BASELINE -> "Bước 1/3 • Đo độ ồn nền"
                                CalibrationStep.RECORD_VN -> "Bước 2/3 • \"Trợ lý đâu\" ($attemptIndex/$totalPerPhrase)"
                                CalibrationStep.RECORD_EN -> "Bước 3/3 • \"Hey assistant\" ($attemptIndex/$totalPerPhrase)"
                                CalibrationStep.SUMMARY -> "Tổng kết & Tối ưu"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ShanchiColors.TextSecondary
                        )
                    }
                    IconButton(
                        onClick = {
                            if (isRecording) calibrationManager.requestStopCurrentCapture()
                            onDismiss()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Đóng",
                            tint = ShanchiColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = ShanchiColors.BorderSoft)

                lastError?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ShanchiColors.ErrorSoft.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, ShanchiColors.ErrorSoft.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = ShanchiColors.ErrorSoft,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = ShanchiColors.ErrorSoft
                            )
                        }
                    }
                }

                when (step) {
                    CalibrationStep.BASELINE -> {
                        Text(
                            text = "Thu thập 10 lượt nói \"Trợ lý đâu\" và 10 lượt \"Hey assistant\" để xem mô hình offline Vosk thực sự nghe giọng bạn thành chữ gì và tinh chỉnh ngưỡng kích hoạt chính xác hơn.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShanchiColors.TextSecondary
                        )
                        Text(
                            text = "Mọi âm thanh chỉ xử lý offline trong RAM, không lưu file ghi âm và không gửi lên server.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ShanchiColors.SkyBlueDeep
                        )

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = ShanchiColors.SkyBlueMist.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Trạng thái mô hình:",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ShanchiColors.TextPrimary
                                )
                                Text(
                                    text = "• Tiếng Việt (VN): ${if (vnReady) "Sẵn sàng" else "Chưa tải"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (vnReady) ShanchiColors.SuccessSoft else ShanchiColors.ErrorSoft
                                )
                                Text(
                                    text = "• Tiếng Anh (EN): ${if (enReady) "Sẵn sàng" else "Chưa tải"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (enReady) ShanchiColors.SuccessSoft else ShanchiColors.ErrorSoft
                                )
                                baseline?.let {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Nền im lặng: maxPeak=${it.maxPeak}, avgRms=${it.avgRms.toInt()}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ShanchiColors.SkyBlueDeep
                                    )
                                }
                            }
                        }

                        if (isRecording) {
                            LiveAudioMeter(audioLevel = audioLevel, livePeak = livePeak, hint = "Đang đo độ ồn nền (giữ im lặng 2 giây)...")
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        baseline = calibrationManager.measureNoiseBaseline()
                                    }
                                },
                                enabled = !isRecording,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(50)
                            ) {
                                Text(if (baseline == null) "Đo nền (2s)" else "Đo lại")
                            }
                            Button(
                                onClick = {
                                    attemptIndex = 1
                                    currentResult = null
                                    step = when {
                                        vnReady -> CalibrationStep.RECORD_VN
                                        enReady -> CalibrationStep.RECORD_EN
                                        else -> CalibrationStep.BASELINE
                                    }
                                },
                                enabled = !isRecording && (vnReady || enReady),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(containerColor = ShanchiColors.SkyBlue)
                            ) {
                                Text("Bắt đầu")
                            }
                        }

                        if (config.customVnWakeVariants.isNotEmpty() ||
                            config.customEnWakeVariants.isNotEmpty() ||
                            config.wakeMinAudioPeak != AssistantConfig.DEFAULT_WAKE_MIN_AUDIO_PEAK
                        ) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        onResetCalibration()
                                        appliedNote = "Đã khôi phục cấu hình Wake Word mặc định."
                                    }
                                },
                                enabled = !isRecording,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            ) {
                                Text("Khôi phục mặc định", color = ShanchiColors.TextSecondary)
                            }
                        }
                    }

                    CalibrationStep.RECORD_VN, CalibrationStep.RECORD_EN -> {
                        val isEn = step == CalibrationStep.RECORD_EN
                        val lang = if (isEn) WakeWordModelLang.EN else WakeWordModelLang.VN
                        val displayPhrase = if (isEn) "Hey assistant" else "Trợ lý đâu"

                        LinearProgressIndicator(
                            progress = { attemptIndex.toFloat() / totalPerPhrase.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                            color = ShanchiColors.SkyBlue,
                            trackColor = ShanchiColors.SkyBlueMist
                        )

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = ShanchiColors.SkyBlueMist.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Bấm Ghi âm và nói rõ ràng:",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ShanchiColors.TextSecondary
                                )
                                Text(
                                    text = "\"$displayPhrase\"",
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = ShanchiColors.SkyBlueDeep
                                )
                                Text(
                                    text = "Lượt $attemptIndex / $totalPerPhrase",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ShanchiColors.TextSecondary
                                )
                            }
                        }

                        if (isRecording) {
                            LiveAudioMeter(
                                audioLevel = audioLevel,
                                livePeak = livePeak,
                                hint = if (liveFreeformText.isNotBlank()) {
                                    "Đang nghe: \"$liveFreeformText\""
                                } else {
                                    "Đang nghe... (tự dừng sau khi dứt câu)"
                                }
                            )
                        }

                        currentResult?.let { sample ->
                            AttemptResultCard(sample = sample)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (isRecording) {
                                Button(
                                    onClick = { calibrationManager.requestStopCurrentCapture() },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(containerColor = ShanchiColors.ErrorSoft)
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Dừng")
                                }
                            } else {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val sample = calibrationManager.captureAttempt(
                                                lang = lang,
                                                attemptIndex = attemptIndex,
                                                baseline = baseline
                                            )
                                            if (sample != null) {
                                                recordOrReplaceSample(sample)
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(containerColor = ShanchiColors.SkyBlue)
                                ) {
                                    Icon(
                                        imageVector = if (currentResult == null) Icons.Default.Mic else Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (currentResult == null) "Ghi âm" else "Nói lại")
                                }

                                OutlinedButton(
                                    onClick = { advanceStepOrAttempt() },
                                    enabled = currentResult != null,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(50)
                                ) {
                                    val nextLabel = when {
                                        attemptIndex < totalPerPhrase -> "Lượt tiếp →"
                                        !isEn && enReady -> "Sang EN →"
                                        else -> "Xem tổng kết"
                                    }
                                    Text(nextLabel)
                                }
                            }
                        }

                        if (!isRecording) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                TextButton(onClick = { advanceStepOrAttempt() }) {
                                    Text("Bỏ qua lượt này", color = ShanchiColors.TextSecondary)
                                }
                                if (vnSamples.isNotEmpty() || enSamples.isNotEmpty()) {
                                    TextButton(onClick = {
                                        currentResult = null
                                        step = CalibrationStep.SUMMARY
                                    }) {
                                        Text("Xem tổng kết sớm", color = ShanchiColors.SkyBlueDeep)
                                    }
                                }
                            }
                        }
                    }

                    CalibrationStep.SUMMARY -> {
                        val s = summary ?: return@Column
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SummaryStatCard(
                                    label = "\"Trợ lý đâu\"",
                                    value = "${s.vnHitCount}/${s.vnSamples.size}",
                                    modifier = Modifier.weight(1f)
                                )
                                SummaryStatCard(
                                    label = "\"Hey assistant\"",
                                    value = "${s.enHitCount}/${s.enSamples.size}",
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = ShanchiColors.SkyBlueMist.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "Ngưỡng minAudioPeak đề xuất: ${s.recommendedMinPeak}" +
                                            (s.baseline?.let { " (nền im lặng maxPeak=${it.maxPeak})" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ShanchiColors.TextPrimary
                                    )
                                    if (s.suggestedVnVariants.isNotEmpty()) {
                                        Text(
                                            text = "Biến thể VN mới: ${s.suggestedVnVariants.joinToString(", ")}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ShanchiColors.SkyBlueDeep
                                        )
                                    }
                                    if (s.suggestedEnVariants.isNotEmpty()) {
                                        Text(
                                            text = "Biến thể EN mới: ${s.suggestedEnVariants.joinToString(", ")}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ShanchiColors.SkyBlueDeep
                                        )
                                    }
                                    if (s.topVnRejectReasons.isNotEmpty()) {
                                        Text(
                                            text = "Lý do trượt VN: ${s.topVnRejectReasons.joinToString { "${it.first}(${it.second})" }}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ShanchiColors.TextSecondary
                                        )
                                    }
                                    if (s.topEnRejectReasons.isNotEmpty()) {
                                        Text(
                                            text = "Lý do trượt EN: ${s.topEnRejectReasons.joinToString { "${it.first}(${it.second})" }}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ShanchiColors.TextSecondary
                                        )
                                    }
                                }
                            }

                            (s.vnSamples + s.enSamples).forEach { sample ->
                                AttemptResultCard(sample = sample)
                            }
                        }

                        appliedNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.labelMedium,
                                color = ShanchiColors.SuccessSoft
                            )
                        }
                        if (copiedNote) {
                            Text(
                                text = "Đã sao chép báo cáo chi tiết vào clipboard.",
                                style = MaterialTheme.typography.labelMedium,
                                color = ShanchiColors.SkyBlueDeep
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(s.formatReportText()))
                                    copiedNote = true
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(50)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Sao chép")
                            }
                            Button(
                                onClick = {
                                    if (!isSaving) {
                                        isSaving = true
                                        scope.launch {
                                            onApplyOptimization(s)
                                            isSaving = false
                                            appliedNote = "Đã áp dụng tối ưu Wake Word thành công!"
                                        }
                                    }
                                },
                                enabled = !isSaving && (s.vnSamples.isNotEmpty() || s.enSamples.isNotEmpty() || s.baseline != null),
                                modifier = Modifier.weight(1.2f),
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(containerColor = ShanchiColors.SkyBlue)
                            ) {
                                Text(if (isSaving) "Đang lưu..." else "Áp dụng tối ưu")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(onClick = {
                                vnSamples.clear()
                                enSamples.clear()
                                currentResult = null
                                copiedNote = false
                                appliedNote = null
                                attemptIndex = 1
                                step = CalibrationStep.BASELINE
                            }) {
                                Text("Đo lại từ đầu", color = ShanchiColors.TextSecondary)
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    onResetCalibration()
                                    appliedNote = "Đã khôi phục cấu hình mặc định."
                                }
                            }) {
                                Text("Khôi phục mặc định", color = ShanchiColors.ErrorSoft)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveAudioMeter(
    audioLevel: Float,
    livePeak: Int,
    hint: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(
            progress = { audioLevel.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = ShanchiColors.SkyBlue,
            trackColor = ShanchiColors.SkyBlueMist
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = hint, style = MaterialTheme.typography.labelSmall, color = ShanchiColors.SkyBlueDeep)
            Text(text = "peak=$livePeak", style = MaterialTheme.typography.labelSmall, color = ShanchiColors.TextSecondary)
        }
    }
}

@Composable
private fun AttemptResultCard(sample: WakeCalibrationSample) {
    val badgeColor = if (sample.grammarMatched) ShanchiColors.SuccessSoft else ShanchiColors.ErrorSoft
    val statusText = if (sample.grammarMatched) {
        if (sample.matchedViaPartial) "ĐẠT (partial)" else "ĐẠT (final)"
    } else {
        "TRƯỢT (${sample.grammarRejectReason})"
    }
    val confText = sample.avgFreeformConf?.let { String.format(Locale.US, "%.2f", it) } ?: "-"

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (sample.grammarMatched) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "${if (sample.lang == WakeWordModelLang.VN) "VN" else "EN"} #${sample.attemptIndex} • $statusText",
                    style = MaterialTheme.typography.labelMedium,
                    color = badgeColor
                )
            }
            Text(
                text = "Free-form: \"${sample.freeformText.ifBlank { "(trống)" }}\"",
                style = MaterialTheme.typography.bodySmall,
                color = ShanchiColors.TextPrimary
            )
            Text(
                text = "Grammar: \"${sample.grammarText.ifBlank { "(trống)" }}\" • peak=${sample.audioPeak} • rms=${sample.audioRms.toInt()} • conf=$confText",
                style = MaterialTheme.typography.labelSmall,
                color = ShanchiColors.TextSecondary
            )
        }
    }
}

@Composable
private fun SummaryStatCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ShanchiColors.SkyBlueMist.copy(alpha = 0.65f),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = ShanchiColors.TextSecondary)
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = ShanchiColors.SkyBlueDeep
            )
        }
    }
}

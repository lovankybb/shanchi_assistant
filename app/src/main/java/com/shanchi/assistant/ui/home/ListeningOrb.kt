package com.shanchi.assistant.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.ui.theme.ShanchiColors
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun ListeningOrb(
    state: AssistantState,
    audioLevel: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isListening = state is AssistantState.Listening
    val isThinking = state is AssistantState.Thinking || state is AssistantState.Executing
    val isSpeaking = state is AssistantState.Speaking
    val isError = state is AssistantState.Error

    val smoothLevel by animateFloatAsState(
        targetValue = if (isListening) audioLevel.coerceIn(0f, 1f) else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "smoothAudioLevel"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "orbInfinite")

    val ripple1 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ripple1"
    )

    val ripple2 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, delayMillis = 950, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ripple2"
    )

    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wavePhase"
    )

    val spinnerAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spinnerAngle"
    )

    val idleBreath by infiniteTransition.animateFloat(
        initialValue = 0.98f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "idleBreath"
    )

    val orbScale = when {
        isListening -> 1f + smoothLevel * 0.14f
        isSpeaking -> 1f + 0.04f * (0.5f + 0.5f * sin(wavePhase))
        else -> idleBreath
    }

    val coreBrush = when {
        isError -> Brush.linearGradient(listOf(Color(0xFFF87171), Color(0xFFEF4444)))
        isListening -> Brush.linearGradient(listOf(ShanchiColors.SkyBlueLight, ShanchiColors.SkyBlueDeep))
        isSpeaking -> Brush.linearGradient(listOf(Color(0xFF67C5FF), ShanchiColors.SkyBlue))
        else -> Brush.linearGradient(listOf(Color(0xFF7EC0FF), ShanchiColors.SkyBlue))
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(176.dp)
        ) {
            Canvas(modifier = Modifier.size(176.dp)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val baseRadius = 46.dp.toPx()
                val maxExpand = 38.dp.toPx()

                if (isListening || isSpeaking) {
                    val levelBoost = if (isListening) smoothLevel * 12.dp.toPx() else 4.dp.toPx()
                    listOf(ripple1, ripple2).forEach { progress ->
                        val radius = baseRadius + progress * (maxExpand + levelBoost)
                        val alpha = ((1f - progress) * (0.28f + smoothLevel * 0.22f)).coerceIn(0f, 0.5f)
                        drawCircle(
                            color = ShanchiColors.SkyBlue.copy(alpha = alpha),
                            radius = radius,
                            center = center
                        )
                    }

                    // Audio-reactive halo right around the orb
                    drawCircle(
                        color = ShanchiColors.SkyBlueLight.copy(alpha = 0.22f + smoothLevel * 0.25f),
                        radius = baseRadius + 6.dp.toPx() + smoothLevel * 14.dp.toPx(),
                        center = center
                    )
                } else if (isThinking) {
                    val ringRadius = baseRadius + 10.dp.toPx()
                    drawArc(
                        color = ShanchiColors.SkyBlue.copy(alpha = 0.75f),
                        startAngle = spinnerAngle,
                        sweepAngle = 95f,
                        useCenter = false,
                        topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
                        size = Size(ringRadius * 2f, ringRadius * 2f),
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                    )
                } else {
                    drawCircle(
                        color = ShanchiColors.SkyBlueMist.copy(alpha = 0.9f),
                        radius = baseRadius + 10.dp.toPx(),
                        center = center
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(88.dp)
                    .scale(orbScale)
                    .shadow(
                        elevation = if (isListening) 16.dp else 8.dp,
                        shape = CircleShape,
                        ambientColor = ShanchiColors.SkyBlue.copy(alpha = 0.35f),
                        spotColor = ShanchiColors.SkyBlue.copy(alpha = 0.35f)
                    )
                    .clip(CircleShape)
                    .background(coreBrush)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick
                    )
            ) {
                Icon(
                    imageVector = if (isListening || isThinking || isSpeaking) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = "Kích hoạt giọng nói",
                    tint = Color.White,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = isListening || isSpeaking,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                VoiceWaveBars(
                    phase = wavePhase,
                    audioLevel = if (isListening) smoothLevel else 0.45f
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun VoiceWaveBars(
    phase: Float,
    audioLevel: Float,
    modifier: Modifier = Modifier
) {
    val barWeights = remember { listOf(0.42f, 0.72f, 0.95f, 1.0f, 0.95f, 0.72f, 0.42f) }

    Row(
        modifier = modifier.height(28.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        barWeights.forEachIndexed { index, weight ->
            val wave = 0.5f + 0.5f * sin(phase + index * 0.75f)
            val energy = (0.18f + audioLevel * 0.82f)
            val barHeightDp = (6f + 20f * weight * (0.35f + 0.65f * wave) * energy).coerceIn(5f, 26f)
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(barHeightDp.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ShanchiColors.SkyBlue.copy(alpha = 0.65f + 0.35f * weight))
            )
        }
    }
}

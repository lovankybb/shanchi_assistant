package com.shanchi.assistant.ui.home

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.service.AssistantBubbleController
import com.shanchi.assistant.service.BubbleMode
import com.shanchi.assistant.service.GeminiSiriBubbleView
import com.shanchi.assistant.service.MascotBubbleView
import com.shanchi.assistant.ui.theme.ShanchiColors
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun ListeningOrb(
    state: AssistantState,
    audioLevel: Float,
    bubbleStyle: BubbleStyle = BubbleStyle.CORGI,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isListening = state is AssistantState.Listening
    val isSpeaking = state is AssistantState.Speaking

    val bubbleMode = when (state) {
        AssistantState.Idle -> BubbleMode.IDLE
        is AssistantState.Listening -> BubbleMode.LISTENING
        is AssistantState.Thinking, is AssistantState.Executing -> BubbleMode.THINKING
        is AssistantState.AwaitingConfirmation -> BubbleMode.AWAITING_CONFIRMATION
        is AssistantState.Speaking -> BubbleMode.SPEAKING
        is AssistantState.Error -> BubbleMode.ERROR
    }

    val smoothLevel by animateFloatAsState(
        targetValue = if (isListening) audioLevel.coerceIn(0f, 1f) else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "smoothAudioLevel"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "orbInfinite")

    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wavePhase"
    )

    var activeBubble by remember { mutableStateOf<AssistantBubbleController?>(null) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(176.dp)
                .semantics { contentDescription = "Kích hoạt giọng nói" }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        activeBubble?.triggerHappyReaction()
                        onClick()
                    }
                )
        ) {
            if (bubbleStyle != BubbleStyle.SIRI_ORB) {
                AndroidView(
                    factory = { ctx ->
                        MascotBubbleView(ctx, bubbleStyle).apply {
                            setBubbleMode(bubbleMode)
                            setAudioLevel(smoothLevel)
                            activeBubble = this
                        }
                    },
                    update = { view ->
                        activeBubble = view
                        view.setMascotStyle(bubbleStyle)
                        view.setBubbleMode(bubbleMode)
                        view.setAudioLevel(smoothLevel)
                    },
                    onRelease = { view ->
                        view.stopAnimation()
                        if (activeBubble === view) activeBubble = null
                    },
                    modifier = Modifier.size(164.dp)
                )
            } else {
                AndroidView(
                    factory = { ctx ->
                        GeminiSiriBubbleView(ctx).apply {
                            setBubbleMode(bubbleMode)
                            setAudioLevel(smoothLevel)
                            activeBubble = this
                        }
                    },
                    update = { view ->
                        activeBubble = view
                        view.setBubbleMode(bubbleMode)
                        view.setAudioLevel(smoothLevel)
                    },
                    onRelease = { view ->
                        view.stopAnimation()
                        if (activeBubble === view) activeBubble = null
                    },
                    modifier = Modifier.size(152.dp)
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

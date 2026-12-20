package com.shanchi.assistant.service

import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.BubbleDisplayMode
import com.shanchi.assistant.core.model.BubbleStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pure geometry and sizing calculations for [FloatingOverlayService].
 */
object BubbleOverlayMath {

    const val BASE_MASCOT_BUBBLE_DP = 117
    const val BASE_ORB_BUBBLE_DP = 96
    const val BASE_LIVELY_MASCOT_DP = 88
    const val BASE_LIVELY_ORB_DP = 76

    data class SafeBounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        val width: Int get() = max(0, right - left)
        val height: Int get() = max(0, bottom - top)
    }

    data class SnapResult(
        val snapToRight: Boolean,
        val targetBubbleX: Int,
        val targetY: Int
    )

    data class LivelyPatrolState(
        val xPx: Float,
        val direction: Int = 1,
        val isWalking: Boolean = true,
        val phaseRemainingSec: Float = 4.0f,
        val behavior: LivelyBehavior = LivelyBehavior.STROLL,
        val phaseDurationSec: Float = 4.0f,
        val yOffsetPx: Float = 0f,
        val lookYawDeg: Float = 0f,
        val calmStreakCount: Int = 0
    )

    /**
     * Returns the bubble diameter in dp for the given display mode, style, and scale.
     * [BubbleDisplayMode.DEFAULT] keeps the full fixed size (117dp / 96dp), while
     * [BubbleDisplayMode.BUBBLE] and [BubbleDisplayMode.LIVELY] scale within
     * [AssistantConfig.MIN_BUBBLE_SIZE_SCALE]..1.0.
     */
    fun bubbleSizeDp(
        displayMode: BubbleDisplayMode,
        style: BubbleStyle,
        sizeScale: Float
    ): Int {
        val baseDp = when (displayMode) {
            BubbleDisplayMode.LIVELY ->
                if (style != BubbleStyle.SIRI_ORB) BASE_LIVELY_MASCOT_DP else BASE_LIVELY_ORB_DP
            BubbleDisplayMode.DEFAULT, BubbleDisplayMode.BUBBLE ->
                if (style != BubbleStyle.SIRI_ORB) BASE_MASCOT_BUBBLE_DP else BASE_ORB_BUBBLE_DP
        }
        return when (displayMode) {
            BubbleDisplayMode.DEFAULT -> baseDp
            BubbleDisplayMode.BUBBLE, BubbleDisplayMode.LIVELY -> {
                val clamped = AssistantConfig.clampBubbleSizeScale(sizeScale)
                (baseDp * clamped).roundToInt().coerceAtLeast(1)
            }
        }
    }

    fun livelyTopY(bounds: SafeBounds, topMarginPx: Int): Int {
        val maxY = max(bounds.top, bounds.bottom - 1)
        return (bounds.top + topMarginPx).coerceIn(bounds.top, maxY)
    }

    fun livelyMinX(bounds: SafeBounds, edgeMarginPx: Int): Int =
        (bounds.left + edgeMarginPx).coerceAtMost(bounds.right)

    fun livelyMaxX(bounds: SafeBounds, mascotWidthPx: Int, edgeMarginPx: Int): Int {
        val minX = livelyMinX(bounds, edgeMarginPx)
        return max(minX, bounds.right - mascotWidthPx - edgeMarginPx)
    }

    fun clampLivelyX(
        candidateX: Int,
        mascotWidthPx: Int,
        edgeMarginPx: Int,
        bounds: SafeBounds
    ): Int {
        val minX = livelyMinX(bounds, edgeMarginPx)
        val maxX = livelyMaxX(bounds, mascotWidthPx, edgeMarginPx)
        return candidateX.coerceIn(minX, maxX)
    }

    /**
     * Centers the overlay container around the mascot's current screen X while keeping
     * wider confirmation cards within horizontal [bounds].
     */
    fun clampCardContainerX(
        mascotScreenX: Int,
        mascotWidthPx: Int,
        containerWidthPx: Int,
        bounds: SafeBounds
    ): Int {
        val centeredLeft = mascotScreenX + (mascotWidthPx - containerWidthPx) / 2
        val maxX = max(bounds.left, bounds.right - containerWidthPx)
        return centeredLeft.coerceIn(bounds.left, maxX)
    }

    fun reconcileLivelyXForResize(
        oldX: Int,
        oldMinX: Int,
        oldMaxX: Int,
        newMinX: Int,
        newMaxX: Int
    ): Int {
        if (newMaxX <= newMinX) return newMinX
        val oldSpan = oldMaxX - oldMinX
        if (oldSpan <= 0) return ((newMinX + newMaxX) / 2f).roundToInt()
        val ratio = ((oldX - oldMinX).toFloat() / oldSpan.toFloat()).coerceIn(0f, 1f)
        return (newMinX + ratio * (newMaxX - newMinX)).roundToInt().coerceIn(newMinX, newMaxX)
    }

    /**
     * Advances autonomous top-edge patrol for [BubbleDisplayMode.LIVELY].
     * Reverses smoothly at horizontal track limits and alternates between walking
     * segments and short curious resting pauses.
     */
    fun stepLivelyPatrol(
        state: LivelyPatrolState,
        dtSec: Float,
        minX: Float,
        maxX: Float,
        speedPxPerSec: Float,
        walkDurationSec: Float = 4.2f,
        pauseDurationSec: Float = 1.8f,
        flipDirectionOnResume: Boolean = false
    ): LivelyPatrolState {
        if (maxX <= minX) {
            return state.copy(xPx = minX, isWalking = false, phaseRemainingSec = pauseDurationSec)
        }
        val dt = dtSec.coerceIn(0f, 0.25f)
        var dir = if (state.direction >= 0) 1 else -1
        var x = state.xPx.coerceIn(minX, maxX)
        var walking = state.isWalking
        var remaining = state.phaseRemainingSec - dt

        if (walking) {
            x += dir * speedPxPerSec * dt
            if (x <= minX) {
                x = minX
                dir = 1
            } else if (x >= maxX) {
                x = maxX
                dir = -1
            }
        }

        if (remaining <= 0f) {
            walking = !walking
            if (walking && flipDirectionOnResume) {
                dir = -dir
            }
            remaining = if (walking) walkDurationSec else pauseDurationSec
        }

        return LivelyPatrolState(
            xPx = x,
            direction = dir,
            isWalking = walking,
            phaseRemainingSec = remaining
        )
    }

    /**
     * Advances the rich top-zone autonomous behavior state machine for [BubbleDisplayMode.LIVELY].
     * Alternates organically among strolling, trotting, playful hopping, looking around,
     * waving, sitting, and napping while keeping coordinates bounded inside the top track.
     */
    fun stepLivelyBehavior(
        state: LivelyPatrolState,
        dtSec: Float,
        minX: Float,
        maxX: Float,
        baseSpeedPxPerSec: Float,
        maxTopRoamPx: Float = 0f,
        randomUnit: () -> Float = { Random.nextFloat() }
    ): LivelyPatrolState {
        if (maxX <= minX) {
            return state.copy(
                xPx = minX,
                isWalking = false,
                behavior = LivelyBehavior.SIT_REST,
                yOffsetPx = 0f,
                lookYawDeg = 0f,
                phaseDurationSec = 2.4f,
                phaseRemainingSec = 2.4f
            )
        }

        val dt = dtSec.coerceIn(0f, 0.25f)
        var dir = if (state.direction >= 0) 1 else -1
        var x = state.xPx.coerceIn(minX, maxX)
        var behavior = state.behavior
        var duration = max(0.2f, state.phaseDurationSec)
        var remaining = state.phaseRemainingSec - dt
        var calmStreak = state.calmStreakCount

        val speedMultiplier = when (behavior) {
            LivelyBehavior.STROLL -> 1.0f
            LivelyBehavior.TROT -> 1.75f
            LivelyBehavior.HOP_STEP -> 1.35f
            LivelyBehavior.LOOK_AROUND,
            LivelyBehavior.SIT_REST,
            LivelyBehavior.NAP,
            LivelyBehavior.WAVE_GREET -> 0f
        }

        val moving = speedMultiplier > 0f
        if (moving) {
            x += dir * baseSpeedPxPerSec * speedMultiplier * dt
            if (x <= minX) {
                x = minX
                dir = 1
            } else if (x >= maxX) {
                x = maxX
                dir = -1
            }
        }

        if (remaining <= 0f) {
            val rBehavior = randomUnit().coerceIn(0f, 0.9999f)
            val rDuration = randomUnit().coerceIn(0f, 0.9999f)
            val rDir = randomUnit().coerceIn(0f, 0.9999f)

            val nextBehavior = pickNextLivelyBehavior(
                current = behavior,
                calmStreakCount = calmStreak,
                r = rBehavior
            )
            calmStreak = when (nextBehavior) {
                LivelyBehavior.SIT_REST, LivelyBehavior.LOOK_AROUND -> calmStreak + 1
                LivelyBehavior.NAP -> 0
                else -> 0
            }
            if (nextBehavior == LivelyBehavior.STROLL || nextBehavior == LivelyBehavior.TROT) {
                if (x <= minX + 4f) {
                    dir = 1
                } else if (x >= maxX - 4f) {
                    dir = -1
                } else if (behavior == LivelyBehavior.LOOK_AROUND && rDir < 0.48f) {
                    dir = -dir
                }
            }
            behavior = nextBehavior
            duration = durationForLivelyBehavior(nextBehavior, rDuration)
            remaining = duration
        }

        val progress = (1f - (remaining / duration)).coerceIn(0f, 1f)
        val yOffset = if (behavior == LivelyBehavior.HOP_STEP && maxTopRoamPx > 0f) {
            abs(sin(progress * 2f * PI.toFloat())) * maxTopRoamPx
        } else {
            0f
        }
        val lookYaw = when (behavior) {
            LivelyBehavior.LOOK_AROUND -> sin(progress * 2f * PI.toFloat()) * 32f
            LivelyBehavior.STROLL -> sin(progress * PI.toFloat()) * 8f
            else -> 0f
        }
        val walkingNow = behavior == LivelyBehavior.STROLL ||
            behavior == LivelyBehavior.TROT ||
            behavior == LivelyBehavior.HOP_STEP

        return LivelyPatrolState(
            xPx = x,
            direction = dir,
            isWalking = walkingNow,
            phaseRemainingSec = remaining,
            behavior = behavior,
            phaseDurationSec = duration,
            yOffsetPx = yOffset,
            lookYawDeg = lookYaw,
            calmStreakCount = calmStreak
        )
    }

    /**
     * Immediately wakes a resting or napping mascot into an attentive look-around state
     * when touched or when a conversation starts.
     */
    fun wakeLivelyState(state: LivelyPatrolState): LivelyPatrolState =
        state.copy(
            isWalking = false,
            behavior = LivelyBehavior.LOOK_AROUND,
            phaseDurationSec = 1.6f,
            phaseRemainingSec = 1.6f,
            yOffsetPx = 0f,
            lookYawDeg = 0f,
            calmStreakCount = 0
        )

    private fun pickNextLivelyBehavior(
        current: LivelyBehavior,
        calmStreakCount: Int,
        r: Float
    ): LivelyBehavior = when (current) {
        LivelyBehavior.STROLL -> when {
            r < 0.36f -> LivelyBehavior.LOOK_AROUND
            r < 0.58f -> LivelyBehavior.TROT
            r < 0.76f -> LivelyBehavior.HOP_STEP
            r < 0.90f -> LivelyBehavior.SIT_REST
            else -> LivelyBehavior.WAVE_GREET
        }
        LivelyBehavior.TROT -> when {
            r < 0.38f -> LivelyBehavior.HOP_STEP
            r < 0.78f -> LivelyBehavior.LOOK_AROUND
            else -> LivelyBehavior.STROLL
        }
        LivelyBehavior.HOP_STEP -> when {
            r < 0.55f -> LivelyBehavior.STROLL
            r < 0.80f -> LivelyBehavior.LOOK_AROUND
            else -> LivelyBehavior.WAVE_GREET
        }
        LivelyBehavior.LOOK_AROUND -> when {
            r < 0.44f -> LivelyBehavior.STROLL
            r < 0.64f -> LivelyBehavior.TROT
            r < 0.84f -> LivelyBehavior.SIT_REST
            else -> LivelyBehavior.WAVE_GREET
        }
        LivelyBehavior.WAVE_GREET -> when {
            r < 0.68f -> LivelyBehavior.STROLL
            else -> LivelyBehavior.HOP_STEP
        }
        LivelyBehavior.SIT_REST -> when {
            calmStreakCount >= 1 && r < 0.55f -> LivelyBehavior.NAP
            r < 0.58f -> LivelyBehavior.STROLL
            r < 0.80f -> LivelyBehavior.LOOK_AROUND
            else -> LivelyBehavior.HOP_STEP
        }
        LivelyBehavior.NAP -> when {
            r < 0.65f -> LivelyBehavior.LOOK_AROUND
            else -> LivelyBehavior.STROLL
        }
    }

    private fun durationForLivelyBehavior(behavior: LivelyBehavior, r: Float): Float = when (behavior) {
        LivelyBehavior.STROLL -> 2.8f + r * 2.4f
        LivelyBehavior.TROT -> 1.8f + r * 1.4f
        LivelyBehavior.HOP_STEP -> 1.2f + r * 0.6f
        LivelyBehavior.LOOK_AROUND -> 1.9f + r * 1.1f
        LivelyBehavior.SIT_REST -> 2.2f + r * 1.6f
        LivelyBehavior.NAP -> 4.2f + r * 2.6f
        LivelyBehavior.WAVE_GREET -> 1.7f + r * 0.7f
    }

    fun clampDragX(
        candidateBubbleX: Int,
        bubbleWidthPx: Int,
        bounds: SafeBounds
    ): Int {
        val maxX = max(bounds.left, bounds.right - bubbleWidthPx)
        return candidateBubbleX.coerceIn(bounds.left, maxX)
    }

    fun clampDragY(
        candidateY: Int,
        containerHeightPx: Int,
        bounds: SafeBounds
    ): Int {
        val maxY = max(bounds.top, bounds.bottom - containerHeightPx)
        return candidateY.coerceIn(bounds.top, maxY)
    }

    /**
     * Resolves the nearest horizontal screen edge (left or right) for the bubble's center
     * and clamps the vertical offset within [bounds].
     */
    fun computeSnapTarget(
        currentBubbleX: Int,
        currentY: Int,
        bubbleWidthPx: Int,
        containerHeightPx: Int,
        edgeMarginPx: Int,
        bounds: SafeBounds
    ): SnapResult {
        val bubbleCenterX = currentBubbleX + bubbleWidthPx / 2f
        val screenMidX = (bounds.left + bounds.right) / 2f
        val snapToRight = bubbleCenterX >= screenMidX

        val leftTarget = clampDragX(bounds.left + edgeMarginPx, bubbleWidthPx, bounds)
        val rightTarget = clampDragX(bounds.right - bubbleWidthPx - edgeMarginPx, bubbleWidthPx, bounds)

        return SnapResult(
            snapToRight = snapToRight,
            targetBubbleX = if (snapToRight) rightTarget else leftTarget,
            targetY = clampDragY(currentY, containerHeightPx, bounds)
        )
    }
}

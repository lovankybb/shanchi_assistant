package com.shanchi.assistant.service

import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.BubbleDisplayMode
import com.shanchi.assistant.core.model.BubbleStyle
import kotlin.math.max
import kotlin.math.roundToInt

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
        val phaseRemainingSec: Float = 4.0f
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

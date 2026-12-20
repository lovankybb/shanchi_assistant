package com.shanchi.assistant.service

import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.BubbleDisplayMode
import com.shanchi.assistant.core.model.BubbleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleOverlayMathTest {

    @Test
    fun bubbleSizeDp_defaultModeIgnoresScaleAndKeepsCurrentSizes() {
        assertEquals(
            117,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.DEFAULT, BubbleStyle.CORGI, 0.30f)
        )
        assertEquals(
            96,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.DEFAULT, BubbleStyle.SIRI_ORB, 0.45f)
        )
    }

    @Test
    fun bubbleSizeDp_bubbleModeScalesFrom30To100PercentOfCurrentSize() {
        assertEquals(
            35,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.BUBBLE, BubbleStyle.CORGI, 0.30f)
        )
        assertEquals(
            78,
            BubbleOverlayMath.bubbleSizeDp(
                BubbleDisplayMode.BUBBLE,
                BubbleStyle.CORGI,
                AssistantConfig.DEFAULT_BUBBLE_SIZE_SCALE
            )
        )
        assertEquals(
            117,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.BUBBLE, BubbleStyle.CORGI, 1.00f)
        )

        assertEquals(
            29,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.BUBBLE, BubbleStyle.SIRI_ORB, 0.30f)
        )
        assertEquals(
            64,
            BubbleOverlayMath.bubbleSizeDp(
                BubbleDisplayMode.BUBBLE,
                BubbleStyle.SIRI_ORB,
                AssistantConfig.DEFAULT_BUBBLE_SIZE_SCALE
            )
        )
        assertEquals(
            96,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.BUBBLE, BubbleStyle.SIRI_ORB, 1.00f)
        )
    }

    @Test
    fun bubbleSizeDp_clampsOutOfRangeScale() {
        assertEquals(
            35,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.BUBBLE, BubbleStyle.CORGI, 0.10f)
        )
        assertEquals(
            117,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.BUBBLE, BubbleStyle.CORGI, 1.80f)
        )
    }

    @Test
    fun computeSnapTarget_snapsToLeftEdgeWhenDraggedLeftOfCenter() {
        val bounds = BubbleOverlayMath.SafeBounds(left = 0, top = 80, right = 1080, bottom = 2200)
        // Bubble width 200 -> center at 330 + 100 = 430 < 540 (midpoint)
        val snap = BubbleOverlayMath.computeSnapTarget(
            currentBubbleX = 330,
            currentY = 500,
            bubbleWidthPx = 200,
            containerHeightPx = 200,
            edgeMarginPx = 36,
            bounds = bounds
        )
        assertFalse(snap.snapToRight)
        assertEquals(36, snap.targetBubbleX)
        assertEquals(500, snap.targetY)
    }

    @Test
    fun computeSnapTarget_snapsToRightEdgeWhenDraggedToOrRightOfCenter() {
        val bounds = BubbleOverlayMath.SafeBounds(left = 0, top = 80, right = 1080, bottom = 2200)
        // Bubble width 200 -> center at 440 + 100 = 540 == midpoint -> snaps right
        val snap = BubbleOverlayMath.computeSnapTarget(
            currentBubbleX = 440,
            currentY = 500,
            bubbleWidthPx = 200,
            containerHeightPx = 200,
            edgeMarginPx = 36,
            bounds = bounds
        )
        assertTrue(snap.snapToRight)
        assertEquals(1080 - 200 - 36, snap.targetBubbleX)
        assertEquals(500, snap.targetY)
    }

    @Test
    fun computeSnapTarget_respectsInsetsAndClampsVerticalBounds() {
        val bounds = BubbleOverlayMath.SafeBounds(left = 48, top = 100, right = 1032, bottom = 2100)
        val snapTop = BubbleOverlayMath.computeSnapTarget(
            currentBubbleX = 120,
            currentY = 10,
            bubbleWidthPx = 180,
            containerHeightPx = 180,
            edgeMarginPx = 24,
            bounds = bounds
        )
        assertFalse(snapTop.snapToRight)
        assertEquals(48 + 24, snapTop.targetBubbleX)
        assertEquals(100, snapTop.targetY)

        val snapBottom = BubbleOverlayMath.computeSnapTarget(
            currentBubbleX = 700,
            currentY = 2500,
            bubbleWidthPx = 180,
            containerHeightPx = 180,
            edgeMarginPx = 24,
            bounds = bounds
        )
        assertTrue(snapBottom.snapToRight)
        assertEquals(1032 - 180 - 24, snapBottom.targetBubbleX)
        assertEquals(2100 - 180, snapBottom.targetY)
    }

    @Test
    fun clampDrag_handlesVeryNarrowBoundsGracefully() {
        val narrow = BubbleOverlayMath.SafeBounds(left = 20, top = 50, right = 120, bottom = 150)
        assertEquals(20, BubbleOverlayMath.clampDragX(60, bubbleWidthPx = 200, bounds = narrow))
        assertEquals(50, BubbleOverlayMath.clampDragY(90, containerHeightPx = 200, bounds = narrow))
    }

    @Test
    fun bubbleSizeDp_livelyModeScalesCompactTopSizes() {
        assertEquals(
            26,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.LIVELY, BubbleStyle.CORGI, 0.30f)
        )
        assertEquals(
            59,
            BubbleOverlayMath.bubbleSizeDp(
                BubbleDisplayMode.LIVELY,
                BubbleStyle.CORGI,
                AssistantConfig.DEFAULT_BUBBLE_SIZE_SCALE
            )
        )
        assertEquals(
            88,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.LIVELY, BubbleStyle.CORGI, 1.00f)
        )

        assertEquals(
            23,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.LIVELY, BubbleStyle.SIRI_ORB, 0.30f)
        )
        assertEquals(
            51,
            BubbleOverlayMath.bubbleSizeDp(
                BubbleDisplayMode.LIVELY,
                BubbleStyle.SIRI_ORB,
                AssistantConfig.DEFAULT_BUBBLE_SIZE_SCALE
            )
        )
        assertEquals(
            76,
            BubbleOverlayMath.bubbleSizeDp(BubbleDisplayMode.LIVELY, BubbleStyle.SIRI_ORB, 1.00f)
        )
    }

    @Test
    fun livelyTopY_respectsSafeTopInPortraitAndLandscape() {
        val portrait = BubbleOverlayMath.SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        assertEquals(102, BubbleOverlayMath.livelyTopY(portrait, topMarginPx = 6))

        val landscape = BubbleOverlayMath.SafeBounds(left = 110, top = 64, right = 2340, bottom = 1030)
        assertEquals(70, BubbleOverlayMath.livelyTopY(landscape, topMarginPx = 6))
    }

    @Test
    fun clampLivelyX_andCardContainerX_stayWithinHorizontalBounds() {
        val bounds = BubbleOverlayMath.SafeBounds(left = 60, top = 80, right = 1020, bottom = 2200)
        val mascotW = 160
        val edgeMargin = 20

        assertEquals(80, BubbleOverlayMath.clampLivelyX(10, mascotW, edgeMargin, bounds))
        assertEquals(840, BubbleOverlayMath.clampLivelyX(1000, mascotW, edgeMargin, bounds))
        assertEquals(500, BubbleOverlayMath.clampLivelyX(500, mascotW, edgeMargin, bounds))

        // Wider confirmation card (600px) when mascot is near left or right edge
        assertEquals(
            60,
            BubbleOverlayMath.clampCardContainerX(
                mascotScreenX = 80,
                mascotWidthPx = mascotW,
                containerWidthPx = 600,
                bounds = bounds
            )
        )
        assertEquals(
            420,
            BubbleOverlayMath.clampCardContainerX(
                mascotScreenX = 840,
                mascotWidthPx = mascotW,
                containerWidthPx = 600,
                bounds = bounds
            )
        )
        // Centered when mascot is near middle (500 + (160 - 600) / 2 = 280)
        assertEquals(
            280,
            BubbleOverlayMath.clampCardContainerX(
                mascotScreenX = 500,
                mascotWidthPx = mascotW,
                containerWidthPx = 600,
                bounds = bounds
            )
        )
    }

    @Test
    fun reconcileLivelyXForResize_preservesRelativePositionAcrossRotation() {
        // Portrait min=20, max=880, current=450 (50% across track)
        // Landscape min=120, max=2000 -> 50% is 1060
        val landscapeX = BubbleOverlayMath.reconcileLivelyXForResize(
            oldX = 450,
            oldMinX = 20,
            oldMaxX = 880,
            newMinX = 120,
            newMaxX = 2000
        )
        assertEquals(1060, landscapeX)
    }

    @Test
    fun stepLivelyPatrol_movesReversesAtBoundsAndFreezesWhenPaused() {
        val initial = BubbleOverlayMath.LivelyPatrolState(
            xPx = 95f,
            direction = 1,
            isWalking = true,
            phaseRemainingSec = 2.0f
        )
        // Walks right by 100 * 0.2 = 20 -> hits maxX=100 and reverses direction to -1
        val hitRight = BubbleOverlayMath.stepLivelyPatrol(
            state = initial,
            dtSec = 0.2f,
            minX = 20f,
            maxX = 100f,
            speedPxPerSec = 100f,
            walkDurationSec = 4.0f,
            pauseDurationSec = 1.5f
        )
        assertEquals(100f, hitRight.xPx, 0.001f)
        assertEquals(-1, hitRight.direction)
        assertTrue(hitRight.isWalking)

        // Transitions to pause when phaseRemaining expires
        val paused = BubbleOverlayMath.stepLivelyPatrol(
            state = hitRight.copy(phaseRemainingSec = 0.1f),
            dtSec = 0.2f,
            minX = 20f,
            maxX = 100f,
            speedPxPerSec = 100f,
            walkDurationSec = 4.0f,
            pauseDurationSec = 1.5f
        )
        assertFalse(paused.isWalking)
        assertEquals(1.5f, paused.phaseRemainingSec, 0.001f)

        // While paused, xPx remains frozen
        val stillPaused = BubbleOverlayMath.stepLivelyPatrol(
            state = paused,
            dtSec = 0.2f,
            minX = 20f,
            maxX = 100f,
            speedPxPerSec = 100f,
            walkDurationSec = 4.0f,
            pauseDurationSec = 1.5f
        )
        assertEquals(paused.xPx, stillPaused.xPx, 0.001f)
        assertFalse(stillPaused.isWalking)
    }

    @Test
    fun stepLivelyBehavior_transitionsAcrossBehaviorsAndBoundsVerticalHop() {
        val start = BubbleOverlayMath.LivelyPatrolState(
            xPx = 200f,
            direction = 1,
            isWalking = true,
            phaseRemainingSec = 0.05f,
            behavior = LivelyBehavior.STROLL,
            phaseDurationSec = 3.0f
        )
        // rBehavior = 0.62 -> HOP_STEP from STROLL
        val seq = ArrayDeque(listOf(0.62f, 0.50f, 0.50f))
        val hopStart = BubbleOverlayMath.stepLivelyBehavior(
            state = start,
            dtSec = 0.1f,
            minX = 20f,
            maxX = 800f,
            baseSpeedPxPerSec = 100f,
            maxTopRoamPx = 30f,
            randomUnit = { seq.removeFirstOrNull() ?: 0.5f }
        )
        assertEquals(LivelyBehavior.HOP_STEP, hopStart.behavior)
        assertTrue(hopStart.isWalking)
        assertTrue(hopStart.xPx > 200f)

        // Advance quarter-phase into HOP_STEP -> yOffsetPx should lift within (0, maxTopRoamPx]
        val midHop = BubbleOverlayMath.stepLivelyBehavior(
            state = hopStart,
            dtSec = hopStart.phaseDurationSec * 0.25f,
            minX = 20f,
            maxX = 800f,
            baseSpeedPxPerSec = 100f,
            maxTopRoamPx = 30f
        )
        assertTrue("Expected positive hop yOffset, got ${midHop.yOffsetPx}", midHop.yOffsetPx > 0.5f)
        assertTrue("Expected hop yOffset <= maxTopRoamPx", midHop.yOffsetPx <= 30.001f)
    }

    @Test
    fun stepLivelyBehavior_lookAroundSweepsHeadAndSitTransitionsToNap() {
        val lookStart = BubbleOverlayMath.LivelyPatrolState(
            xPx = 300f,
            direction = 1,
            isWalking = false,
            phaseRemainingSec = 1.5f,
            behavior = LivelyBehavior.LOOK_AROUND,
            phaseDurationSec = 2.0f
        )
        val lookStep = BubbleOverlayMath.stepLivelyBehavior(
            state = lookStart,
            dtSec = 0.05f,
            minX = 20f,
            maxX = 800f,
            baseSpeedPxPerSec = 100f,
            maxTopRoamPx = 20f
        )
        assertEquals(300f, lookStep.xPx, 0.001f)
        assertFalse(lookStep.isWalking)
        assertTrue("Expected non-zero lookYawDeg during LOOK_AROUND", kotlin.math.abs(lookStep.lookYawDeg) > 5f)

        // SIT_REST with calmStreakCount >= 1 and r < 0.55 transitions into NAP
        val sitExpiring = BubbleOverlayMath.LivelyPatrolState(
            xPx = 300f,
            direction = 1,
            isWalking = false,
            phaseRemainingSec = 0.02f,
            behavior = LivelyBehavior.SIT_REST,
            phaseDurationSec = 2.5f,
            calmStreakCount = 1
        )
        val napSeq = ArrayDeque(listOf(0.20f, 0.50f, 0.50f))
        val napState = BubbleOverlayMath.stepLivelyBehavior(
            state = sitExpiring,
            dtSec = 0.05f,
            minX = 20f,
            maxX = 800f,
            baseSpeedPxPerSec = 100f,
            randomUnit = { napSeq.removeFirstOrNull() ?: 0.5f }
        )
        assertEquals(LivelyBehavior.NAP, napState.behavior)
        assertFalse(napState.isWalking)

        val woken = BubbleOverlayMath.wakeLivelyState(napState)
        assertEquals(LivelyBehavior.LOOK_AROUND, woken.behavior)
        assertEquals(0f, woken.yOffsetPx, 0.001f)
        assertEquals(0, woken.calmStreakCount)
    }
}

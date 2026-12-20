package com.shanchi.assistant.service.threed

import com.shanchi.assistant.service.BubbleMode
import com.shanchi.assistant.service.LivelyBehavior
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * External control snapshot fed from UI/overlay thread into [Mascot3DSimulation].
 */
internal data class Mascot3DControlInput(
    val mode: BubbleMode = BubbleMode.IDLE,
    val behavior: LivelyBehavior = LivelyBehavior.STROLL,
    val audioLevel: Float = 0f,
    val pressed: Boolean = false,
    val dragging: Boolean = false,
    val dragVelX: Float = 0f,
    val dragVelY: Float = 0f,
    val touchNormX: Float = 0f,
    val touchNormY: Float = 0f,
    val touchActive: Boolean = false,
    val walkSpeedNorm: Float = 0f,
    val targetYawDeg: Float = 0f,
    val headLookYawDeg: Float = 0f
)

/**
 * Second-order underdamped harmonic oscillator (`omega` rad/s, `dampingRatio` < 1)
 * for snappy plush overshoot and elastic settling.
 */
internal class Spring1D(
    private val omega: Float,
    private val dampingRatio: Float,
    initial: Float = 0f
) {
    var value: Float = initial
        private set
    var velocity: Float = 0f
        private set

    fun impulse(deltaVelocity: Float) {
        velocity += deltaVelocity
    }

    fun step(target: Float, dtSec: Float): Float {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val subSteps = if (dt > 0.018f) 2 else 1
        val h = dt / subSteps
        repeat(subSteps) {
            val accel = omega * omega * (target - value) - 2f * dampingRatio * omega * velocity
            velocity += accel * h
            value += velocity * h
        }
        return value
    }

    fun isActive(posEps: Float = 0.004f, velEps: Float = 0.02f): Boolean =
        abs(value) > posEps || abs(velocity) > velEps
}

/**
 * Pure Kotlin animation & expression simulation shared between the Filament `.glb`
 * renderer and the OpenGL ES 2.0 fallback renderer.
 */
internal class Mascot3DSimulation(
    private val randomFloat: () -> Float = { Random.nextFloat() }
) {
    private var timeSec = 0f
    private var walkPhase = 0f
    private var smoothWalkSpeed = 0f
    private var currentYawDeg = 0f
    private var headYawDeg = 0f
    private var headPitchDeg = 0f
    private var headRollDeg = 0f
    private var smoothAudio = 0f
    private var speakCadence = 0f
    private var pressWeight = 0f
    private var happyTime = 0f
    private var alertTime = 0f
    private var speakEntryTime = 0f
    private var landingSquashTime = 0f
    private var happyLandingArmed = false

    private var wasPressed = false
    private var wasTouchActive = false

    private val bounceYSpring = Spring1D(omega = 16.5f, dampingRatio = 0.42f)
    private val squashSpring = Spring1D(omega = 18.0f, dampingRatio = 0.38f)
    private val dragTiltSpring = Spring1D(omega = 14.0f, dampingRatio = 0.44f)
    private val dragPitchSpring = Spring1D(omega = 14.0f, dampingRatio = 0.44f)
    private val touchRollSpring = Spring1D(omega = 15.0f, dampingRatio = 0.46f)
    private val touchPitchSpring = Spring1D(omega = 15.0f, dampingRatio = 0.46f)
    private val touchYawSpring = Spring1D(omega = 14.0f, dampingRatio = 0.50f)

    private var sitWeight = 0f
    private var napWeight = 0f
    private var waveWeight = 0f
    private var listenWeight = 0f
    private var thinkWeight = 0f
    private var speakWeight = 0f
    private var confirmWeight = 0f
    private var errorWeight = 0f
    private var errorAnimSec = 0f
    private var lastMode = BubbleMode.IDLE

    private var gazeX = 0f
    private var gazeY = 0f
    private var eyeScale = 1f
    private var happyEyeWeight = 0f
    private var sleepyEyeWeight = 0f
    private var errorEyeWeight = 0f
    private var earLagDeg = 0f
    private var prevBounceSignal = 0f

    private var nextBlinkSec = 2.0f
    private var blinkTimer = -1f
    private var doubleBlinkPending = false
    private var blinkAmount = 0f

    fun triggerHappy() {
        happyTime = Mascot3DScene.HAPPY_DURATION_SEC
        happyLandingArmed = true
        bounceYSpring.impulse(0.95f)
        squashSpring.impulse(1.85f)
    }

    fun triggerAlert() {
        alertTime = Mascot3DScene.ALERT_DURATION_SEC
        bounceYSpring.impulse(0.70f)
        squashSpring.impulse(1.55f)
    }

    fun triggerSpeakEntry() {
        speakEntryTime = Mascot3DScene.SPEAK_ENTRY_DURATION_SEC
        bounceYSpring.impulse(0.55f)
        squashSpring.impulse(1.25f)
    }

    fun triggerLandingSettle() {
        landingSquashTime = LANDING_SQUASH_SEC
        bounceYSpring.impulse(-0.85f)
        squashSpring.impulse(-2.80f)
    }

    fun isCalmIdle(input: Mascot3DControlInput): Boolean =
        input.mode == BubbleMode.IDLE &&
            (input.behavior == LivelyBehavior.NAP || input.behavior == LivelyBehavior.SIT_REST) &&
            happyTime <= 0f && alertTime <= 0f && landingSquashTime <= 0f &&
            !input.pressed && !input.dragging && !input.touchActive &&
            !bounceYSpring.isActive(posEps = 0.015f, velEps = 0.05f) &&
            !squashSpring.isActive(posEps = 0.042f, velEps = 0.08f) &&
            !touchRollSpring.isActive(posEps = 0.25f, velEps = 0.5f) &&
            (sitWeight + napWeight) > 0.80f

    fun step(dtSec: Float, input: Mascot3DControlInput): Mascot3DAnimState {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        timeSec += dt
        val mode = input.mode
        val behavior = input.behavior
        if (mode != lastMode) {
            if (mode == BubbleMode.ERROR) {
                errorAnimSec = 0f
                squashSpring.impulse(-1.4f)
            }
            lastMode = mode
        }

        if (happyTime > 0f) {
            happyTime = max(0f, happyTime - dt)
            if (happyLandingArmed && happyTime <= 0.06f) {
                happyLandingArmed = false
                squashSpring.impulse(-1.45f)
                bounceYSpring.impulse(-0.35f)
            }
        }
        if (alertTime > 0f) alertTime = max(0f, alertTime - dt)
        if (speakEntryTime > 0f) speakEntryTime = max(0f, speakEntryTime - dt)
        if (landingSquashTime > 0f) landingSquashTime = max(0f, landingSquashTime - dt)

        // Press / release & poke impulses
        if (input.pressed && !wasPressed) {
            squashSpring.impulse(-2.0f)
            bounceYSpring.impulse(-0.35f)
        } else if (!input.pressed && wasPressed) {
            squashSpring.impulse(2.2f)
            bounceYSpring.impulse(0.85f)
        }
        wasPressed = input.pressed

        if (input.touchActive && !wasTouchActive) {
            squashSpring.impulse(-1.05f)
        }
        wasTouchActive = input.touchActive

        val audioRate = if (input.audioLevel > smoothAudio) 20f else 9f
        smoothAudio = damp(smoothAudio, input.audioLevel.coerceIn(0f, 1f), audioRate, dt)

        val settleSquash = if (landingSquashTime > 0f) {
            sin((landingSquashTime / LANDING_SQUASH_SEC) * PI.toFloat()) * 0.72f
        } else 0f
        val targetPress = if (input.pressed) 1f else settleSquash
        pressWeight = damp(pressWeight, targetPress, 18f, dt)

        val targetDragTilt = if (input.dragging) {
            (-input.dragVelX * 0.55f).coerceIn(-18f, 18f)
        } else 0f
        val targetDragPitch = if (input.dragging) {
            (-input.dragVelY * 0.50f).coerceIn(-16f, 16f)
        } else 0f
        val dragTiltDeg = dragTiltSpring.step(targetDragTilt, dt)
        val dragPitchDeg = dragPitchSpring.step(targetDragPitch, dt)

        val targetTouchRoll = if (input.touchActive) {
            (-input.touchNormX.coerceIn(-1f, 1f) * 13f)
        } else 0f
        val targetTouchPitch = if (input.touchActive) {
            (input.touchNormY.coerceIn(-1f, 1f) * 12f)
        } else 0f
        val targetTouchYaw = if (input.touchActive) {
            (input.touchNormX.coerceIn(-1f, 1f) * 18f)
        } else 0f
        val touchTiltRollDeg = touchRollSpring.step(targetTouchRoll, dt)
        val touchTiltPitchDeg = touchPitchSpring.step(targetTouchPitch, dt)
        val touchLookYawDeg = touchYawSpring.step(targetTouchYaw, dt)

        listenWeight = damp(listenWeight, if (mode == BubbleMode.LISTENING) 1f else 0f, 10f, dt)
        thinkWeight = damp(thinkWeight, if (mode == BubbleMode.THINKING) 1f else 0f, 8f, dt)
        speakWeight = damp(speakWeight, if (mode == BubbleMode.SPEAKING) 1f else 0f, 10f, dt)
        confirmWeight = damp(confirmWeight, if (mode == BubbleMode.AWAITING_CONFIRMATION) 1f else 0f, 9f, dt)
        errorWeight = damp(errorWeight, if (mode == BubbleMode.ERROR) 1f else 0f, 12f, dt)
        if (mode == BubbleMode.ERROR) errorAnimSec += dt

        val isIdleMode = mode == BubbleMode.IDLE
        val targetSit = if (isIdleMode && (behavior == LivelyBehavior.SIT_REST || behavior == LivelyBehavior.NAP)) 1f else 0f
        val targetNap = if (isIdleMode && behavior == LivelyBehavior.NAP) 1f else 0f
        val targetWave = if (isIdleMode && behavior == LivelyBehavior.WAVE_GREET) 1f else 0f
        sitWeight = damp(sitWeight, targetSit, 6f, dt)
        napWeight = damp(napWeight, targetNap, 4.5f, dt)
        waveWeight = damp(waveWeight, targetWave, 9f, dt)

        val env1 = 0.5f + 0.5f * sin(timeSec * 14.5f)
        val env2 = 0.5f + 0.5f * sin(timeSec * 8.3f + 1.1f)
        val pauseGate = (0.65f + 0.35f * sin(timeSec * 2.9f)).coerceIn(0f, 1f)
        val targetCadence = if (mode == BubbleMode.SPEAKING) {
            max((env1 * 0.62f + env2 * 0.38f) * pauseGate, smoothAudio)
        } else 0f
        speakCadence = damp(speakCadence, targetCadence, 16f, dt)

        val targetWalk = if (isIdleMode && !input.dragging) input.walkSpeedNorm else 0f
        smoothWalkSpeed = damp(smoothWalkSpeed, targetWalk, 10f, dt)
        walkPhase += dt * (2.6f + smoothWalkSpeed * 7.8f) * smoothWalkSpeed.coerceAtMost(1.5f)

        // Spring bounce & squash targets
        val waveBounceTarget = waveWeight * abs(sin(timeSec * 6.4f)) * 0.042f
        val springBounceY = bounceYSpring.step(waveBounceTarget, dt)

        val pressSquashTarget = if (input.pressed) -0.15f else 0f
        val dragStretchTarget = if (input.dragging) (-input.dragVelY * 0.0028f).coerceIn(-0.07f, 0.08f) else 0f
        val walkStrideSquash = -abs(sin(walkPhase)) * 0.042f * smoothWalkSpeed.coerceAtMost(1.4f)
        val listenPerkTarget = listenWeight * (0.04f + smoothAudio * 0.06f)
        val speakSquashTarget = speakWeight * (speakCadence - 0.35f) * 0.055f
        val napBreathTarget = napWeight * sin(timeSec * 1.5f) * 0.032f
        val totalSquashTarget = pressSquashTarget +
            dragStretchTarget +
            walkStrideSquash +
            listenPerkTarget +
            speakSquashTarget +
            napBreathTarget
        val springSquash = squashSpring.step(totalSquashTarget, dt)

        val targetBodyYaw = when {
            mode == BubbleMode.THINKING -> -14f
            mode != BubbleMode.IDLE -> 0f
            input.dragging -> (input.targetYawDeg * 0.5f).coerceIn(-30f, 30f)
            else -> input.targetYawDeg
        }
        currentYawDeg = damp(currentYawDeg, targetBodyYaw, 9f, dt)

        val targetHeadYaw = when {
            mode == BubbleMode.THINKING -> -6f
            mode != BubbleMode.IDLE -> 0f
            else -> input.headLookYawDeg
        }
        val targetHeadRoll = when {
            mode == BubbleMode.LISTENING -> 8f
            mode == BubbleMode.THINKING -> 14f + sin(timeSec * 2.1f) * 2.5f
            mode == BubbleMode.AWAITING_CONFIRMATION -> -15f + sin(timeSec * 2.6f) * 2.0f
            mode == BubbleMode.ERROR -> sin(errorAnimSec * 22f) * 7f * exp(-errorAnimSec * 3f)
            waveWeight > 0.2f -> sin(timeSec * 6.4f) * 11f * waveWeight
            napWeight > 0.2f -> -10f * napWeight
            else -> 0f
        }
        val targetHeadPitch = when {
            mode == BubbleMode.LISTENING -> -5f
            mode == BubbleMode.THINKING -> -11f
            napWeight > 0.2f -> 12f * napWeight
            behavior == LivelyBehavior.TROT && isIdleMode -> 4f
            else -> 0f
        }
        headYawDeg = damp(headYawDeg, targetHeadYaw, 8f, dt)
        headRollDeg = damp(headRollDeg, targetHeadRoll, 8f, dt)
        headPitchDeg = damp(headPitchDeg, targetHeadPitch, 8f, dt)

        val bounceSignal = smoothWalkSpeed * abs(sin(walkPhase)) +
            (if (happyTime > 0f) 0.8f else 0f) +
            (if (alertTime > 0f) 0.7f else 0f)
        val dBounce = (bounceSignal - prevBounceSignal) / dt
        prevBounceSignal = bounceSignal
        earLagDeg = damp(earLagDeg, (-dBounce * 1.4f).coerceIn(-18f, 18f), 11f, dt)

        if (blinkTimer >= 0f) {
            blinkTimer += dt
            if (blinkTimer >= BLINK_DURATION_SEC) {
                blinkAmount = 0f
                if (doubleBlinkPending) {
                    doubleBlinkPending = false
                    blinkTimer = 0f
                } else {
                    blinkTimer = -1f
                    nextBlinkSec = timeSec + 2.6f + randomFloat() * 2.4f
                }
            } else {
                blinkAmount = sin((blinkTimer / BLINK_DURATION_SEC) * PI.toFloat()).coerceIn(0f, 1f)
            }
        } else if (timeSec >= nextBlinkSec) {
            blinkTimer = 0f
            doubleBlinkPending = randomFloat() < 0.25f
        }

        val targetGazeX = when {
            input.touchActive -> input.touchNormX.coerceIn(-0.6f, 0.6f)
            mode == BubbleMode.THINKING -> 0.28f + sin(timeSec * 1.6f) * 0.12f
            mode != BubbleMode.IDLE -> 0f
            else -> ((headYawDeg / 32f) * 0.65f + (currentYawDeg / 70f) * 0.25f).coerceIn(-0.6f, 0.6f)
        }
        val targetGazeY = when {
            input.touchActive -> -input.touchNormY.coerceIn(-0.5f, 0.5f)
            mode == BubbleMode.THINKING -> 0.36f
            napWeight > 0.3f -> -0.25f
            else -> 0f
        }
        gazeX = damp(gazeX, targetGazeX, 10f, dt)
        gazeY = damp(gazeY, targetGazeY, 10f, dt)
        eyeScale = damp(eyeScale, 1f + listenWeight * 0.08f - thinkWeight * 0.05f, 10f, dt)

        val wantHappyEyes = (happyTime > 0.18f) ||
            (waveWeight > 0.55f) ||
            (speakWeight > 0.55f && sin(timeSec * 2.3f) > 0.64f)
        happyEyeWeight = damp(happyEyeWeight, if (wantHappyEyes) 1f else 0f, 14f, dt)
        sleepyEyeWeight = damp(
            sleepyEyeWeight,
            max(napWeight, if (sitWeight > 0.6f) 0.25f else 0f),
            5.5f,
            dt
        )
        errorEyeWeight = damp(errorEyeWeight, if (mode == BubbleMode.ERROR) 1f else 0f, 14f, dt)

        var ar = 0.38f; var ag = 0.65f; var ab = 0.98f
        if (listenWeight > 0.01f) {
            ar = lerp(ar, 0.13f, listenWeight); ag = lerp(ag, 0.83f, listenWeight); ab = lerp(ab, 0.93f, listenWeight)
        }
        if (thinkWeight > 0.01f) {
            ar = lerp(ar, 0.51f, thinkWeight); ag = lerp(ag, 0.55f, thinkWeight); ab = lerp(ab, 0.97f, thinkWeight)
        }
        if (speakWeight > 0.01f) {
            ar = lerp(ar, 0.18f, speakWeight); ag = lerp(ag, 0.83f, speakWeight); ab = lerp(ab, 0.75f, speakWeight)
        }
        if (confirmWeight > 0.01f) {
            ar = lerp(ar, 0.96f, confirmWeight); ag = lerp(ag, 0.62f, confirmWeight); ab = lerp(ab, 0.04f, confirmWeight)
        }
        if (errorWeight > 0.01f) {
            ar = lerp(ar, 0.96f, errorWeight); ag = lerp(ag, 0.25f, errorWeight); ab = lerp(ab, 0.37f, errorWeight)
        }

        return Mascot3DAnimState(
            timeSec = timeSec,
            walkPhase = walkPhase,
            walkSpeedNorm = smoothWalkSpeed,
            currentYawDeg = currentYawDeg,
            headYawDeg = headYawDeg,
            headPitchDeg = headPitchDeg,
            headRollDeg = headRollDeg,
            dragTiltDeg = dragTiltDeg,
            isDragged = input.dragging,
            blinkAmount = blinkAmount,
            happyTime = happyTime,
            alertTime = alertTime,
            speakEntryTime = speakEntryTime,
            pressWeight = pressWeight,
            audioLevel = smoothAudio,
            speakCadence = speakCadence,
            sitWeight = sitWeight,
            napWeight = napWeight,
            waveWeight = waveWeight,
            listenWeight = listenWeight,
            thinkWeight = thinkWeight,
            speakWeight = speakWeight,
            confirmWeight = confirmWeight,
            errorWeight = errorWeight,
            errorAnimSec = errorAnimSec,
            gazeX = gazeX,
            gazeY = gazeY,
            eyeScale = eyeScale,
            happyEyeWeight = happyEyeWeight,
            sleepyEyeWeight = sleepyEyeWeight,
            errorEyeWeight = errorEyeWeight,
            earLagDeg = earLagDeg,
            springBounceY = springBounceY,
            springSquash = springSquash,
            touchTiltRollDeg = touchTiltRollDeg,
            touchTiltPitchDeg = touchTiltPitchDeg,
            touchLookYawDeg = touchLookYawDeg,
            dragPitchDeg = dragPitchDeg,
            accentR = ar,
            accentG = ag,
            accentB = ab
        )
    }

    private fun damp(current: Float, target: Float, rate: Float, dt: Float): Float {
        val factor = 1f - exp(-rate * dt)
        return current + (target - current) * factor
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    companion object {
        const val BLINK_DURATION_SEC = 0.21f
        const val LANDING_SQUASH_SEC = 0.22f
    }
}

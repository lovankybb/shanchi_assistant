package com.shanchi.assistant.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.shanchi.assistant.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lively animated Corgi assistant bubble built from [R.drawable.corgi_mascot].
 * Combines a translucent iridescent bubble aura, plush squash-and-stretch physics,
 * natural eye blinking, expressive gaze/cheek/tongue animations, and state-reactive particles.
 */
class CorgiBubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs), AssistantBubbleController {

    private val corgiBitmap: Bitmap? = runCatching {
        BitmapFactory.decodeResource(resources, R.drawable.corgi_mascot)
    }.getOrNull()

    private var mode: BubbleMode = BubbleMode.IDLE
    private var targetAudioLevel: Float = 0f
    private var smoothAudioLevel: Float = 0f

    // Continuous time & frame delta tracking
    private var animator: ValueAnimator? = null
    private var lastTickMs: Long = 0L
    private var timeSec: Float = 0f

    // Smooth mode blend weights (0..1)
    private var listeningWeight: Float = 0f
    private var thinkingWeight: Float = 0f
    private var speakingWeight: Float = 0f
    private var confirmWeight: Float = 0f
    private var errorWeight: Float = 0f
    private var errorAnimSec: Float = 0f

    // Tactile & playful reaction state
    private var isPressedState: Boolean = false
    private var pressWeight: Float = 0f
    private var happyReactionTime: Float = 0f // > 0 counts down to 0
    private var dragLeanDeg: Float = 0f
    private var earPerkTime: Float = 0f
    private var nextEarPerkSec: Float = 2.8f

    // Natural blink & wink state
    private var nextBlinkSec: Float = 2.2f
    private var blinkTimer: Float = -1f
    private var doubleBlinkPending: Boolean = false
    private var blinkAmount: Float = 0f // 0 = open, 1 = closed

    // Pre-allocated drawing objects
    private val bitmapRect = RectF()
    private val tempRect = RectF()
    private val eyeClipPath = Path()
    private val starPath = Path()
    private val lashPath = Path()
    private val highlightPath = Path()
    private val shaderMatrix = Matrix()

    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bubbleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glassSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corgiPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eyelidPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#3B2314")
    }
    private val catchlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val tonguePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private var rimSweepShader: SweepGradient? = null
    private var lastCenterX: Float = -1f
    private var lastCenterY: Float = -1f

    override fun setBubbleMode(nextMode: BubbleMode) {
        if (mode == nextMode) return
        mode = nextMode
        when (nextMode) {
            BubbleMode.LISTENING -> {
                earPerkTime = EAR_PERK_DURATION_SEC
                happyReactionTime = max(happyReactionTime, 0.35f)
            }
            BubbleMode.ERROR -> {
                errorAnimSec = 0f
            }
            BubbleMode.SPEAKING -> {
                earPerkTime = EAR_PERK_DURATION_SEC * 0.8f
            }
            else -> Unit
        }
        invalidate()
    }

    override fun setAudioLevel(level: Float) {
        targetAudioLevel = level.coerceIn(0f, 1f)
    }

    override fun onPressChanged(pressed: Boolean) {
        if (isPressedState == pressed) return
        isPressedState = pressed
        if (!pressed) {
            // Releasing gives a tiny springy rebound
            earPerkTime = max(earPerkTime, EAR_PERK_DURATION_SEC * 0.6f)
        }
        invalidate()
    }

    override fun onDragDelta(dx: Float, dy: Float) {
        val targetLean = (-dx * 0.45f).coerceIn(-12f, 12f)
        dragLeanDeg = lerp(dragLeanDeg, targetLean, 0.35f)
    }

    override fun triggerHappyReaction() {
        happyReactionTime = HAPPY_REACTION_DURATION_SEC
        earPerkTime = EAR_PERK_DURATION_SEC
        if (blinkTimer < 0f) {
            blinkTimer = 0f
            doubleBlinkPending = false
        }
        invalidate()
    }

    override fun startAnimation() {
        if (animator?.isRunning == true) return
        lastTickMs = SystemClock.uptimeMillis()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = SystemClock.uptimeMillis()
                val rawDt = (now - lastTickMs) / 1000f
                lastTickMs = now
                val dt = rawDt.coerceIn(0.001f, 0.05f)
                stepSimulation(dt)
                invalidate()
            }
            start()
        }
    }

    override fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        lastCenterX = w / 2f
        lastCenterY = h / 2f
        if (w > 0 && h > 0) {
            rimSweepShader = SweepGradient(lastCenterX, lastCenterY, RIM_PALETTE, null)
        }
    }

    private fun stepSimulation(dt: Float) {
        timeSec += dt

        // Smooth audio level (fast attack, smooth release)
        val audioRate = if (targetAudioLevel > smoothAudioLevel) 18f else 7f
        smoothAudioLevel = damp(smoothAudioLevel, targetAudioLevel, audioRate, dt)

        // Smooth mode weights
        listeningWeight = damp(listeningWeight, if (mode == BubbleMode.LISTENING) 1f else 0f, 8f, dt)
        thinkingWeight = damp(thinkingWeight, if (mode == BubbleMode.THINKING) 1f else 0f, 7f, dt)
        speakingWeight = damp(speakingWeight, if (mode == BubbleMode.SPEAKING) 1f else 0f, 8f, dt)
        confirmWeight = damp(confirmWeight, if (mode == BubbleMode.AWAITING_CONFIRMATION) 1f else 0f, 8f, dt)
        errorWeight = damp(errorWeight, if (mode == BubbleMode.ERROR) 1f else 0f, 10f, dt)
        if (mode == BubbleMode.ERROR) {
            errorAnimSec += dt
        }

        // Tactile physics
        pressWeight = damp(pressWeight, if (isPressedState) 1f else 0f, 18f, dt)
        dragLeanDeg = damp(dragLeanDeg, 0f, 9f, dt)
        if (happyReactionTime > 0f) {
            happyReactionTime = max(0f, happyReactionTime - dt)
        }
        if (earPerkTime > 0f) {
            earPerkTime = max(0f, earPerkTime - dt)
        } else if (timeSec >= nextEarPerkSec) {
            earPerkTime = EAR_PERK_DURATION_SEC * 0.75f
            nextEarPerkSec = timeSec + 4.2f + Random.nextFloat() * 3.5f
        }

        // Natural blinking schedule
        if (blinkTimer >= 0f) {
            blinkTimer += dt
            val totalDur = BLINK_DURATION_SEC
            if (blinkTimer >= totalDur) {
                blinkAmount = 0f
                if (doubleBlinkPending) {
                    doubleBlinkPending = false
                    blinkTimer = 0f
                } else {
                    blinkTimer = -1f
                    nextBlinkSec = timeSec + 2.8f + Random.nextFloat() * 2.4f
                }
            } else {
                val p = blinkTimer / totalDur
                // Fast close, soft open
                blinkAmount = sin(p * PI).toFloat().coerceIn(0f, 1f)
            }
        } else if (timeSec >= nextBlinkSec) {
            blinkTimer = 0f
            doubleBlinkPending = Random.nextFloat() < 0.28f
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val minDim = min(w, h)
        val cx = w / 2f
        val bubbleCy = h * 0.54f
        val bubbleRadius = minDim * 0.37f

        val activeAccent = resolveActiveAccentColor()

        // 1. Soft state-colored outer aura
        drawOuterAura(canvas, cx, bubbleCy, bubbleRadius, activeAccent)

        // 2. Audio-reactive & speaking ripple rings
        if (listeningWeight > 0.03f || speakingWeight > 0.03f) {
            drawSoundRipples(canvas, cx, bubbleCy, bubbleRadius, minDim, activeAccent)
        }

        // 3. Translucent frosted bubble shell behind the Corgi
        drawBubbleBackdrop(canvas, cx, bubbleCy, bubbleRadius, minDim, activeAccent)

        // 4. Animated Corgi Mascot + layered facial expressions
        drawAnimatedCorgi(canvas, w, h, minDim, cx, bubbleCy, bubbleRadius)

        // 5. Mode particles, thought dots, sparkles & confirmation badge
        drawForegroundAccents(canvas, cx, bubbleCy, bubbleRadius, minDim)
    }

    private fun drawOuterAura(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        bubbleRadius: Float,
        accentColor: Int
    ) {
        val idlePulse = 0.5f + 0.5f * sin(timeSec * 1.9f)
        val energy = max(listeningWeight * (0.4f + smoothAudioLevel * 0.6f), speakingWeight * 0.55f)
        val auraScale = 1.28f + 0.06f * idlePulse + energy * 0.16f + (happyReactionTime / HAPPY_REACTION_DURATION_SEC) * 0.12f
        val auraRadius = bubbleRadius * auraScale
        val centerAlpha = (56 + (energy * 64) + (confirmWeight * 40) + (errorWeight * 45)).toInt().coerceIn(0, 150)

        auraPaint.shader = RadialGradient(
            cx,
            cy,
            auraRadius,
            intArrayOf(
                withAlpha(accentColor, centerAlpha),
                withAlpha(accentColor, (centerAlpha * 0.35f).toInt()),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.42f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, auraRadius, auraPaint)
    }

    private fun drawSoundRipples(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        bubbleRadius: Float,
        minDim: Float,
        accentColor: Int
    ) {
        val strength = max(listeningWeight, speakingWeight * 0.85f)
        val speed = 0.75f + smoothAudioLevel * 0.55f
        val maxExpand = bubbleRadius * (0.30f + smoothAudioLevel * 0.22f)
        ripplePaint.strokeWidth = minDim * 0.022f

        for (i in 0 until 2) {
            val progress = ((timeSec * speed + i * 0.5f) % 1f)
            val radius = bubbleRadius * 0.96f + progress * maxExpand
            val alpha = ((1f - progress) * strength * (115f + smoothAudioLevel * 85f)).toInt().coerceIn(0, 200)
            ripplePaint.color = withAlpha(accentColor, alpha)
            canvas.drawCircle(cx, cy, radius, ripplePaint)
        }
    }

    private fun drawBubbleBackdrop(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        bubbleRadius: Float,
        minDim: Float,
        accentColor: Int
    ) {
        val breath = 1f + 0.022f * sin(timeSec * 2.1f) + smoothAudioLevel * listeningWeight * 0.055f
        val r = bubbleRadius * breath

        // Soft frosted pastel fill so the Corgi pops cleanly over dark or light wallpapers
        val rimTint = blendColors(Color.parseColor("#D8F1FF"), accentColor, 0.28f)
        bubbleFillPaint.shader = RadialGradient(
            cx - r * 0.22f,
            cy - r * 0.28f,
            r * 1.15f,
            intArrayOf(
                Color.argb(232, 255, 255, 255),
                withAlpha(rimTint, 210),
                withAlpha(accentColor, 130)
            ),
            floatArrayOf(0f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, bubbleFillPaint)

        // Subtle glass sheen arc near top-left
        glassSheenPaint.shader = LinearGradient(
            cx - r * 0.7f,
            cy - r * 0.85f,
            cx + r * 0.2f,
            cy + r * 0.2f,
            intArrayOf(Color.argb(115, 255, 255, 255), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 0.92f, glassSheenPaint)

        // Rotating iridescent rim
        val activeSweep = rimSweepShader ?: SweepGradient(cx, cy, RIM_PALETTE, null).also {
            rimSweepShader = it
        }
        val spinDeg = timeSec * (28f + thinkingWeight * 95f + listeningWeight * 36f)
        shaderMatrix.reset()
        shaderMatrix.setRotate(spinDeg, cx, cy)
        activeSweep.setLocalMatrix(shaderMatrix)

        val strokeWidth = minDim * 0.028f
        bubbleRimPaint.strokeWidth = strokeWidth
        bubbleRimPaint.shader = activeSweep
        bubbleRimPaint.alpha = (165 + (listeningWeight + speakingWeight) * 65).toInt().coerceIn(0, 240)
        canvas.drawCircle(cx, cy, r - strokeWidth * 0.5f, bubbleRimPaint)
    }

    private fun drawAnimatedCorgi(
        canvas: Canvas,
        w: Float,
        h: Float,
        minDim: Float,
        cx: Float,
        bubbleCy: Float,
        bubbleRadius: Float
    ) {
        val bmp = corgiBitmap ?: return

        // Size corgi proportionally so ears peek slightly over the top rim for lively 3D sticker look
        val targetHeight = bubbleRadius * 1.66f
        val aspect = bmp.width.toFloat() / bmp.height.toFloat()
        val targetWidth = targetHeight * aspect

        val corgiLeft = cx - targetWidth / 2f
        val corgiBottom = bubbleCy + bubbleRadius * 0.82f
        val corgiTop = corgiBottom - targetHeight
        bitmapRect.set(corgiLeft, corgiTop, corgiLeft + targetWidth, corgiBottom)

        // Compute organic motion & physics
        val breathWave = sin(timeSec * 2.4f)
        val perkWave = if (earPerkTime > 0f) {
            val p = 1f - (earPerkTime / EAR_PERK_DURATION_SEC)
            sin(p * PI).toFloat()
        } else 0f

        val happyProgress = if (happyReactionTime > 0f) {
            1f - (happyReactionTime / HAPPY_REACTION_DURATION_SEC)
        } else 0f
        val happyHop = if (happyReactionTime > 0f) sin(happyProgress * PI).toFloat() else 0f

        val speakHopWave = abs(sin(timeSec * 7.6f))
        val speakHop = speakingWeight * speakHopWave
        val listenBounce = listeningWeight * (0.35f * sin(timeSec * 5.2f) + smoothAudioLevel * 0.9f)

        // Squash & stretch anchored at paws
        val squashFromPress = pressWeight * 0.11f
        val stretchFromHop = (happyHop * 0.11f) + (perkWave * 0.055f) + (speakHop * 0.065f)
        val breathScaleY = 1f + 0.024f * breathWave + stretchFromHop - squashFromPress + listeningWeight * smoothAudioLevel * 0.05f
        val breathScaleX = 1f - 0.016f * breathWave - (stretchFromHop * 0.45f) + (squashFromPress * 0.85f)

        // Vertical bobbing
        val floatBobY = (-0.018f * sin(timeSec * 2.4f - 0.6f) -
            happyHop * 0.14f -
            speakHop * 0.07f -
            perkWave * 0.035f -
            max(0f, listenBounce) * 0.03f) * minDim

        // Head / body tilt
        val idleTilt = sin(timeSec * 0.95f) * 2.4f
        val thinkTilt = thinkingWeight * sin(timeSec * 2.5f) * 7.5f
        val listenTilt = listeningWeight * (-3.5f + 2.0f * sin(timeSec * 3.8f))
        val speakTilt = speakingWeight * sin(timeSec * 3.8f) * 3.8f
        val confirmTilt = confirmWeight * (5.5f + 2.2f * sin(timeSec * 2.8f))
        val totalTilt = idleTilt + thinkTilt + listenTilt + speakTilt + confirmTilt + dragLeanDeg

        // Error horizontal shake
        val shakeX = if (errorWeight > 0.02f) {
            errorWeight * sin(errorAnimSec * 30f) * exp(-errorAnimSec * 3.8f) * minDim * 0.065f
        } else 0f

        canvas.save()
        // Pivot around grounded paws at bottom center
        canvas.translate(shakeX, floatBobY)
        canvas.rotate(totalTilt, cx, corgiBottom)
        canvas.scale(breathScaleX, breathScaleY, cx, corgiBottom)

        // Base plush Corgi sprite
        canvas.drawBitmap(bmp, null, bitmapRect, corgiPaint)

        // Layered facial animations mapped onto exact Corgi coordinates
        drawCheekBlush(canvas, bitmapRect)
        drawTongueMotion(canvas, bitmapRect, happyHop)
        drawEyeSparklesAndBlinks(canvas, bitmapRect, happyHop)

        canvas.restore()
    }

    private fun drawCheekBlush(canvas: Canvas, bounds: RectF) {
        val excitement = max(
            max(listeningWeight * (0.4f + smoothAudioLevel * 0.6f), speakingWeight * 0.85f),
            if (happyReactionTime > 0f) 0.95f else 0.18f
        )
        val alpha = (28 + excitement * 65).toInt().coerceIn(0, 110)
        val cheekRadius = bounds.width() * 0.095f

        drawSingleBlush(
            canvas,
            bounds.left + bounds.width() * 0.125f,
            bounds.top + bounds.height() * 0.545f,
            cheekRadius,
            alpha
        )
        drawSingleBlush(
            canvas,
            bounds.left + bounds.width() * 0.645f,
            bounds.top + bounds.height() * 0.552f,
            cheekRadius,
            alpha
        )
    }

    private fun drawSingleBlush(
        canvas: Canvas,
        x: Float,
        y: Float,
        radius: Float,
        alpha: Int
    ) {
        blushPaint.shader = RadialGradient(
            x,
            y,
            radius,
            intArrayOf(Color.argb(alpha, 255, 118, 148), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius, blushPaint)
    }

    private fun drawTongueMotion(canvas: Canvas, bounds: RectF, happyHop: Float) {
        val talkAmount = max(speakingWeight, happyHop * 0.8f)
        if (talkAmount < 0.05f) return

        val pulse = 0.5f + 0.5f * sin(timeSec * 14f)
        val cx = bounds.left + bounds.width() * 0.3376f
        val cy = bounds.top + bounds.height() * 0.5677f
        val rx = bounds.width() * 0.048f * (0.92f + 0.14f * pulse)
        val ry = bounds.height() * 0.033f * (0.85f + 0.32f * pulse)

        // Warm soft highlight pulse on the tongue to simulate lively talking/panting
        tonguePaint.color = Color.argb((talkAmount * (55 + pulse * 65)).toInt().coerceIn(0, 130), 255, 115, 135)
        tempRect.set(cx - rx, cy - ry + pulse * ry * 0.18f, cx + rx, cy + ry + pulse * ry * 0.25f)
        canvas.drawOval(tempRect, tonguePaint)
    }

    private fun drawEyeSparklesAndBlinks(canvas: Canvas, bounds: RectF, happyHop: Float) {
        // Subtle gaze shift during idle curiosity and thinking
        val gazeX = when {
            thinkingWeight > 0.2f -> sin(timeSec * 2.2f) * 0.22f
            listeningWeight > 0.2f -> 0f
            else -> sin(timeSec * 0.8f) * 0.10f
        }
        val gazeY = if (thinkingWeight > 0.2f) -0.18f else 0f

        val isHappyEyes = (happyHop > 0.22f) || (speakingWeight > 0.5f && sin(timeSec * 2.2f) > 0.72f)
        val effectiveBlink = max(blinkAmount, if (isHappyEyes) 0.96f else 0f)

        drawSingleEye(
            canvas = canvas,
            bounds = bounds,
            normCx = 0.2062f,
            normCy = 0.4297f,
            normRx = 0.044f,
            normRy = 0.050f,
            gazeX = gazeX,
            gazeY = gazeY,
            blink = effectiveBlink,
            happyArch = isHappyEyes
        )

        drawSingleEye(
            canvas = canvas,
            bounds = bounds,
            normCx = 0.5254f,
            normCy = 0.4375f,
            normRx = 0.056f,
            normRy = 0.053f,
            gazeX = gazeX,
            gazeY = gazeY,
            blink = effectiveBlink,
            happyArch = isHappyEyes
        )
    }

    private fun drawSingleEye(
        canvas: Canvas,
        bounds: RectF,
        normCx: Float,
        normCy: Float,
        normRx: Float,
        normRy: Float,
        gazeX: Float,
        gazeY: Float,
        blink: Float,
        happyArch: Boolean
    ) {
        val ex = bounds.left + bounds.width() * normCx
        val ey = bounds.top + bounds.height() * normCy
        val rx = bounds.width() * normRx
        val ry = bounds.height() * normRy

        // Twinkle / gaze catchlight when eye is mostly open
        if (blink < 0.65f) {
            val openVisibility = (1f - blink / 0.65f).coerceIn(0f, 1f)
            val twinkleBoost = 1f + listeningWeight * (0.25f + 0.25f * sin(timeSec * 6f))
            val dotR = rx * 0.22f * twinkleBoost
            val dotX = ex + rx * (0.34f + gazeX)
            val dotY = ey - ry * (0.34f - gazeY)
            catchlightPaint.alpha = (openVisibility * (145 + listeningWeight * 90)).toInt().coerceIn(0, 240)
            canvas.drawCircle(dotX, dotY, dotR, catchlightPaint)

            // Tiny secondary bottom-left sparkle when listening or speaking
            if (listeningWeight > 0.25f || speakingWeight > 0.25f) {
                catchlightPaint.alpha = (openVisibility * max(listeningWeight, speakingWeight) * 165).toInt().coerceIn(0, 200)
                canvas.drawCircle(ex - rx * 0.30f, ey + ry * 0.32f, dotR * 0.55f, catchlightPaint)
            }
        }

        if (blink <= 0.02f) return

        // Clip eyelid to the exact eye oval and slide warm fur-gradient eyelid down
        tempRect.set(ex - rx * 1.06f, ey - ry * 1.06f, ex + rx * 1.06f, ey + ry * 1.06f)
        canvas.save()
        eyeClipPath.reset()
        eyeClipPath.addOval(tempRect, Path.Direction.CW)
        canvas.clipPath(eyeClipPath)

        val lidBottom = tempRect.top + tempRect.height() * blink
        eyelidPaint.shader = LinearGradient(
            ex,
            tempRect.top,
            ex,
            tempRect.bottom,
            intArrayOf(
                Color.rgb(248, 170, 78),
                Color.rgb(249, 186, 112),
                Color.rgb(251, 232, 214)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(tempRect.left, tempRect.top, tempRect.right, lidBottom, eyelidPaint)
        canvas.restore()

        // Draw expressive closed-eye curve when almost/fully closed
        if (blink > 0.62f) {
            val lineAlpha = (((blink - 0.62f) / 0.38f) * 235f).toInt().coerceIn(0, 240)
            lashPaint.alpha = lineAlpha
            lashPaint.strokeWidth = max(1.6f, rx * 0.26f)
            lashPath.reset()
            if (happyArch) {
                // Happy smiling eye arch: ◠
                lashPath.moveTo(ex - rx * 0.78f, ey + ry * 0.12f)
                lashPath.quadTo(ex, ey - ry * 0.65f, ex + rx * 0.78f, ey + ry * 0.12f)
            } else {
                // Gentle relaxed blink lash: ︶
                lashPath.moveTo(ex - rx * 0.75f, ey - ry * 0.05f)
                lashPath.quadTo(ex, ey + ry * 0.48f, ex + rx * 0.75f, ey - ry * 0.05f)
            }
            canvas.drawPath(lashPath, lashPaint)
        }
    }

    private fun drawForegroundAccents(
        canvas: Canvas,
        cx: Float,
        bubbleCy: Float,
        bubbleRadius: Float,
        minDim: Float
    ) {
        // 1. Twinkling 4-point sparkles (subtle in idle, burst on tap/speaking/listening)
        val happyBurst = if (happyReactionTime > 0f) sin((1f - happyReactionTime / HAPPY_REACTION_DURATION_SEC) * PI).toFloat() else 0f
        val sparkleStrength = max(happyBurst, max(speakingWeight * 0.75f, 0.25f * max(0f, sin(timeSec * 1.4f))))
        if (sparkleStrength > 0.08f) {
            val orbitR = bubbleRadius * 1.12f
            val angle1 = -2.35f + sin(timeSec * 1.6f) * 0.18f
            val sx1 = cx + cos(angle1) * orbitR
            val sy1 = bubbleCy + sin(angle1) * orbitR - happyBurst * minDim * 0.04f
            particlePaint.color = Color.argb((sparkleStrength * 220).toInt().coerceIn(0, 235), 255, 224, 102)
            drawStar4(canvas, sx1, sy1, minDim * (0.042f + happyBurst * 0.024f), particlePaint)

            if (happyBurst > 0.1f || speakingWeight > 0.2f) {
                val angle2 = -0.65f + cos(timeSec * 2.1f) * 0.22f
                val sx2 = cx + cos(angle2) * (orbitR * 1.05f)
                val sy2 = bubbleCy + sin(angle2) * (orbitR * 1.05f) - happyBurst * minDim * 0.05f
                particlePaint.color = Color.argb((sparkleStrength * 200).toInt().coerceIn(0, 220), 125, 211, 252)
                drawStar4(canvas, sx2, sy2, minDim * 0.036f, particlePaint)
            }
        }

        // 2. Thinking orbiting dots at upper-right
        if (thinkingWeight > 0.05f) {
            val dotColors = intArrayOf(
                Color.parseColor("#60A5FA"),
                Color.parseColor("#818CF8"),
                Color.parseColor("#C084FC")
            )
            val baseAngle = -0.95f
            for (i in 0 until 3) {
                val wave = sin(timeSec * 5.5f - i * 0.9f)
                val r = bubbleRadius * 1.08f + max(0f, wave) * minDim * 0.035f
                val a = baseAngle + (i - 1) * 0.28f
                val dx = cx + cos(a) * r
                val dy = bubbleCy + sin(a) * r
                particlePaint.color = withAlpha(dotColors[i], (thinkingWeight * (155 + wave * 80)).toInt().coerceIn(0, 245))
                canvas.drawCircle(dx, dy, minDim * (0.026f + i * 0.004f), particlePaint)
            }
        }

        // 3. Awaiting confirmation floating '?' badge
        if (confirmWeight > 0.05f) {
            val badgeR = minDim * 0.115f
            val bob = sin(timeSec * 3.8f) * minDim * 0.018f
            val bx = cx + bubbleRadius * 0.78f
            val by = bubbleCy - bubbleRadius * 0.76f + bob
            badgeBgPaint.color = Color.argb((confirmWeight * 245).toInt().coerceIn(0, 255), 245, 158, 11)
            canvas.drawCircle(bx, by, badgeR, badgeBgPaint)
            badgeTextPaint.alpha = (confirmWeight * 255).toInt().coerceIn(0, 255)
            badgeTextPaint.textSize = badgeR * 1.45f
            val textOffset = (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
            canvas.drawText("?", bx, by - textOffset, badgeTextPaint)
        }
    }

    private fun drawStar4(canvas: Canvas, cx: Float, cy: Float, radius: Float, paint: Paint) {
        val inner = radius * 0.32f
        starPath.reset()
        starPath.moveTo(cx, cy - radius)
        starPath.lineTo(cx + inner, cy - inner)
        starPath.lineTo(cx + radius, cy)
        starPath.lineTo(cx + inner, cy + inner)
        starPath.lineTo(cx, cy + radius)
        starPath.lineTo(cx - inner, cy + inner)
        starPath.lineTo(cx - radius, cy)
        starPath.lineTo(cx - inner, cy - inner)
        starPath.close()
        canvas.drawPath(starPath, paint)
    }

    private fun resolveActiveAccentColor(): Int {
        val idleColor = Color.parseColor("#60A5FA")
        var color = idleColor
        if (listeningWeight > 0.01f) {
            color = blendColors(color, Color.parseColor("#22D3EE"), listeningWeight)
        }
        if (thinkingWeight > 0.01f) {
            color = blendColors(color, Color.parseColor("#818CF8"), thinkingWeight)
        }
        if (speakingWeight > 0.01f) {
            color = blendColors(color, Color.parseColor("#2DD4BF"), speakingWeight)
        }
        if (confirmWeight > 0.01f) {
            color = blendColors(color, Color.parseColor("#F59E0B"), confirmWeight)
        }
        if (errorWeight > 0.01f) {
            color = blendColors(color, Color.parseColor("#F43F5E"), errorWeight)
        }
        return color
    }

    private fun damp(current: Float, target: Float, rate: Float, dt: Float): Float {
        val factor = 1f - exp(-rate * dt)
        return current + (target - current) * factor
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    private fun blendColors(from: Int, to: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t).toInt()
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    companion object {
        private const val BLINK_DURATION_SEC = 0.21f
        private const val HAPPY_REACTION_DURATION_SEC = 0.85f
        private const val EAR_PERK_DURATION_SEC = 0.45f

        private val RIM_PALETTE = intArrayOf(
            Color.parseColor("#93C5FD"),
            Color.parseColor("#67E8F9"),
            Color.parseColor("#C4B5FD"),
            Color.parseColor("#F9A8D4"),
            Color.parseColor("#FDE68A"),
            Color.parseColor("#93C5FD")
        )
    }
}

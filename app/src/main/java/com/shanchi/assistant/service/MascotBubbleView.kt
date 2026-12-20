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
import androidx.annotation.DrawableRes
import com.shanchi.assistant.R
import com.shanchi.assistant.core.model.BubbleStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

private data class EyeSpec(
    val normCx: Float,
    val normCy: Float,
    val normRx: Float,
    val normRy: Float,
    val lidTopColor: Int,
    val lidMidColor: Int,
    val lidBotColor: Int
)

private data class MascotSpec(
    @DrawableRes val drawableRes: Int,
    val leftEye: EyeSpec,
    val rightEye: EyeSpec,
    val cheekLeftX: Float,
    val cheekLeftY: Float,
    val cheekRightX: Float,
    val cheekRightY: Float,
    val blushColor: Int,
    val mouthCx: Float,
    val mouthCy: Float,
    val mouthRx: Float,
    val mouthRy: Float,
    val mouthPulseColor: Int,
    val idleAccentColor: Int,
    val rimPalette: IntArray,
    val targetHeightRatio: Float = 1.62f,
    val hopMultiplier: Float = 1f,
    val tiltMultiplier: Float = 1f
)

/**
 * Unified lively animated mascot bubble parameterized by [BubbleStyle].
 * Combines a frosted iridescent bubble backdrop, state-reactive aura and ripples,
 * plush squash-and-stretch physics, natural blinking, cheek blush, mouth motion, and sparkles.
 */
open class MascotBubbleView @JvmOverloads constructor(
    context: Context,
    initialStyle: BubbleStyle = BubbleStyle.CORGI,
    attrs: AttributeSet? = null
) : View(context, attrs), AssistantBubbleController {

    private var spec: MascotSpec = specFor(initialStyle)
    private var mascotBitmap: Bitmap? = loadBitmap(spec.drawableRes)
    private var currentStyle: BubbleStyle = initialStyle

    private var mode: BubbleMode = BubbleMode.IDLE
    private var targetAudioLevel: Float = 0f
    private var smoothAudioLevel: Float = 0f

    private var animator: ValueAnimator? = null
    private var lastTickMs: Long = 0L
    private var timeSec: Float = 0f

    private var listeningWeight: Float = 0f
    private var thinkingWeight: Float = 0f
    private var speakingWeight: Float = 0f
    private var confirmWeight: Float = 0f
    private var errorWeight: Float = 0f
    private var errorAnimSec: Float = 0f

    private var isPressedState: Boolean = false
    private var pressWeight: Float = 0f
    private var happyReactionTime: Float = 0f
    private var dragLeanDeg: Float = 0f
    private var perkTime: Float = 0f
    private var nextPerkSec: Float = 2.8f

    private var nextBlinkSec: Float = 2.2f
    private var blinkTimer: Float = -1f
    private var doubleBlinkPending: Boolean = false
    private var blinkAmount: Float = 0f

    private val bitmapRect = RectF()
    private val tempRect = RectF()
    private val eyeClipPath = Path()
    private val starPath = Path()
    private val lashPath = Path()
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
    private val mascotPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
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
    private val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG)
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

    fun setMascotStyle(style: BubbleStyle) {
        if (currentStyle == style || style == BubbleStyle.SIRI_ORB) return
        currentStyle = style
        spec = specFor(style)
        mascotBitmap = loadBitmap(spec.drawableRes)
        if (lastCenterX > 0f && lastCenterY > 0f) {
            rimSweepShader = SweepGradient(lastCenterX, lastCenterY, spec.rimPalette, null)
        }
        triggerHappyReaction()
    }

    private fun loadBitmap(@DrawableRes resId: Int): Bitmap? =
        runCatching { BitmapFactory.decodeResource(resources, resId) }.getOrNull()

    override fun setBubbleMode(nextMode: BubbleMode) {
        if (mode == nextMode) return
        mode = nextMode
        when (nextMode) {
            BubbleMode.LISTENING -> {
                perkTime = PERK_DURATION_SEC
                happyReactionTime = max(happyReactionTime, 0.35f)
            }
            BubbleMode.ERROR -> {
                errorAnimSec = 0f
            }
            BubbleMode.SPEAKING -> {
                perkTime = PERK_DURATION_SEC * 0.8f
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
            perkTime = max(perkTime, PERK_DURATION_SEC * 0.6f)
        }
        invalidate()
    }

    override fun onDragDelta(dx: Float, dy: Float) {
        val targetLean = (-dx * 0.45f).coerceIn(-12f, 12f)
        dragLeanDeg = lerp(dragLeanDeg, targetLean, 0.35f)
    }

    override fun triggerHappyReaction() {
        happyReactionTime = HAPPY_REACTION_DURATION_SEC
        perkTime = PERK_DURATION_SEC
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
            rimSweepShader = SweepGradient(lastCenterX, lastCenterY, spec.rimPalette, null)
        }
    }

    private fun stepSimulation(dt: Float) {
        timeSec += dt

        val audioRate = if (targetAudioLevel > smoothAudioLevel) 18f else 7f
        smoothAudioLevel = damp(smoothAudioLevel, targetAudioLevel, audioRate, dt)

        listeningWeight = damp(listeningWeight, if (mode == BubbleMode.LISTENING) 1f else 0f, 8f, dt)
        thinkingWeight = damp(thinkingWeight, if (mode == BubbleMode.THINKING) 1f else 0f, 7f, dt)
        speakingWeight = damp(speakingWeight, if (mode == BubbleMode.SPEAKING) 1f else 0f, 8f, dt)
        confirmWeight = damp(confirmWeight, if (mode == BubbleMode.AWAITING_CONFIRMATION) 1f else 0f, 8f, dt)
        errorWeight = damp(errorWeight, if (mode == BubbleMode.ERROR) 1f else 0f, 10f, dt)
        if (mode == BubbleMode.ERROR) {
            errorAnimSec += dt
        }

        pressWeight = damp(pressWeight, if (isPressedState) 1f else 0f, 18f, dt)
        dragLeanDeg = damp(dragLeanDeg, 0f, 9f, dt)
        if (happyReactionTime > 0f) {
            happyReactionTime = max(0f, happyReactionTime - dt)
        }
        if (perkTime > 0f) {
            perkTime = max(0f, perkTime - dt)
        } else if (timeSec >= nextPerkSec) {
            perkTime = PERK_DURATION_SEC * 0.75f
            nextPerkSec = timeSec + 4.0f + Random.nextFloat() * 3.5f
        }

        if (blinkTimer >= 0f) {
            blinkTimer += dt
            if (blinkTimer >= BLINK_DURATION_SEC) {
                blinkAmount = 0f
                if (doubleBlinkPending) {
                    doubleBlinkPending = false
                    blinkTimer = 0f
                } else {
                    blinkTimer = -1f
                    nextBlinkSec = timeSec + 2.8f + Random.nextFloat() * 2.4f
                }
            } else {
                val p = blinkTimer / BLINK_DURATION_SEC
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

        drawOuterAura(canvas, cx, bubbleCy, bubbleRadius, activeAccent)
        if (listeningWeight > 0.03f || speakingWeight > 0.03f) {
            drawSoundRipples(canvas, cx, bubbleCy, bubbleRadius, minDim, activeAccent)
        }
        drawBubbleBackdrop(canvas, cx, bubbleCy, bubbleRadius, minDim, activeAccent)
        drawAnimatedMascot(canvas, minDim, cx, bubbleCy, bubbleRadius)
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

        val activeSweep = rimSweepShader ?: SweepGradient(cx, cy, spec.rimPalette, null).also {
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

    private fun drawAnimatedMascot(
        canvas: Canvas,
        minDim: Float,
        cx: Float,
        bubbleCy: Float,
        bubbleRadius: Float
    ) {
        val bmp = mascotBitmap ?: return

        val maxHeight = bubbleRadius * spec.targetHeightRatio
        val maxWidth = bubbleRadius * 1.72f
        val aspect = bmp.width.toFloat() / bmp.height.toFloat()
        var targetHeight = maxHeight
        var targetWidth = targetHeight * aspect
        if (targetWidth > maxWidth) {
            targetWidth = maxWidth
            targetHeight = targetWidth / aspect
        }

        val mascotLeft = cx - targetWidth / 2f
        val mascotBottom = bubbleCy + bubbleRadius * 0.82f
        val mascotTop = mascotBottom - targetHeight
        bitmapRect.set(mascotLeft, mascotTop, mascotLeft + targetWidth, mascotBottom)

        val breathWave = sin(timeSec * 2.4f)
        val perkWave = if (perkTime > 0f) {
            val p = 1f - (perkTime / PERK_DURATION_SEC)
            sin(p * PI).toFloat()
        } else 0f

        val happyProgress = if (happyReactionTime > 0f) {
            1f - (happyReactionTime / HAPPY_REACTION_DURATION_SEC)
        } else 0f
        val happyHop = if (happyReactionTime > 0f) sin(happyProgress * PI).toFloat() else 0f

        val speakHopWave = abs(sin(timeSec * 7.6f))
        val speakHop = speakingWeight * speakHopWave * spec.hopMultiplier
        val listenBounce = listeningWeight * (0.35f * sin(timeSec * 5.2f) + smoothAudioLevel * 0.9f)

        val squashFromPress = pressWeight * 0.11f
        val stretchFromHop = (happyHop * 0.11f * spec.hopMultiplier) + (perkWave * 0.055f) + (speakHop * 0.065f)
        val breathScaleY = 1f + 0.024f * breathWave + stretchFromHop - squashFromPress + listeningWeight * smoothAudioLevel * 0.05f
        val breathScaleX = 1f - 0.016f * breathWave - (stretchFromHop * 0.45f) + (squashFromPress * 0.85f)

        val floatBobY = (-0.018f * sin(timeSec * 2.4f - 0.6f) -
            happyHop * 0.13f * spec.hopMultiplier -
            speakHop * 0.07f -
            perkWave * 0.035f -
            max(0f, listenBounce) * 0.03f) * minDim

        val idleTilt = sin(timeSec * 0.95f) * 2.4f * spec.tiltMultiplier
        val thinkTilt = thinkingWeight * sin(timeSec * 2.5f) * 7.5f
        val listenTilt = listeningWeight * (-3.5f + 2.0f * sin(timeSec * 3.8f))
        val speakTilt = speakingWeight * sin(timeSec * 3.8f) * 4.2f * spec.tiltMultiplier
        val confirmTilt = confirmWeight * (5.5f + 2.2f * sin(timeSec * 2.8f))
        val totalTilt = idleTilt + thinkTilt + listenTilt + speakTilt + confirmTilt + dragLeanDeg

        val shakeX = if (errorWeight > 0.02f) {
            errorWeight * sin(errorAnimSec * 30f) * exp(-errorAnimSec * 3.8f) * minDim * 0.065f
        } else 0f

        canvas.save()
        canvas.translate(shakeX, floatBobY)
        canvas.rotate(totalTilt, cx, mascotBottom)
        canvas.scale(breathScaleX, breathScaleY, cx, mascotBottom)

        canvas.drawBitmap(bmp, null, bitmapRect, mascotPaint)
        drawCheekBlush(canvas, bitmapRect)
        drawMouthMotion(canvas, bitmapRect, happyHop)
        drawEyeSparklesAndBlinks(canvas, bitmapRect, happyHop)

        canvas.restore()
    }

    private fun drawCheekBlush(canvas: Canvas, bounds: RectF) {
        val excitement = max(
            max(listeningWeight * (0.4f + smoothAudioLevel * 0.6f), speakingWeight * 0.85f),
            if (happyReactionTime > 0f) 0.95f else 0.18f
        )
        val alpha = (28 + excitement * 65).toInt().coerceIn(0, 110)
        val cheekRadius = bounds.width() * 0.092f

        drawSingleBlush(
            canvas,
            bounds.left + bounds.width() * spec.cheekLeftX,
            bounds.top + bounds.height() * spec.cheekLeftY,
            cheekRadius,
            alpha
        )
        drawSingleBlush(
            canvas,
            bounds.left + bounds.width() * spec.cheekRightX,
            bounds.top + bounds.height() * spec.cheekRightY,
            cheekRadius,
            alpha
        )
    }

    private fun drawSingleBlush(canvas: Canvas, x: Float, y: Float, radius: Float, alpha: Int) {
        blushPaint.shader = RadialGradient(
            x,
            y,
            radius,
            intArrayOf(withAlpha(spec.blushColor, alpha), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius, blushPaint)
    }

    private fun drawMouthMotion(canvas: Canvas, bounds: RectF, happyHop: Float) {
        val talkAmount = max(speakingWeight, happyHop * 0.8f)
        if (talkAmount < 0.05f) return

        val pulse = 0.5f + 0.5f * sin(timeSec * 14f)
        val cx = bounds.left + bounds.width() * spec.mouthCx
        val cy = bounds.top + bounds.height() * spec.mouthCy
        val rx = bounds.width() * spec.mouthRx * (0.92f + 0.14f * pulse)
        val ry = bounds.height() * spec.mouthRy * (0.85f + 0.32f * pulse)

        mouthPaint.color = withAlpha(
            spec.mouthPulseColor,
            (talkAmount * (55 + pulse * 65)).toInt().coerceIn(0, 130)
        )
        tempRect.set(cx - rx, cy - ry + pulse * ry * 0.18f, cx + rx, cy + ry + pulse * ry * 0.25f)
        canvas.drawOval(tempRect, mouthPaint)
    }

    private fun drawEyeSparklesAndBlinks(canvas: Canvas, bounds: RectF, happyHop: Float) {
        val gazeX = when {
            thinkingWeight > 0.2f -> sin(timeSec * 2.2f) * 0.22f
            listeningWeight > 0.2f -> 0f
            else -> sin(timeSec * 0.8f) * 0.10f
        }
        val gazeY = if (thinkingWeight > 0.2f) -0.18f else 0f

        val isHappyEyes = (happyHop > 0.22f) || (speakingWeight > 0.5f && sin(timeSec * 2.2f) > 0.72f)
        val effectiveBlink = max(blinkAmount, if (isHappyEyes) 0.96f else 0f)

        drawSingleEye(canvas, bounds, spec.leftEye, gazeX, gazeY, effectiveBlink, isHappyEyes)
        drawSingleEye(canvas, bounds, spec.rightEye, gazeX, gazeY, effectiveBlink, isHappyEyes)
    }

    private fun drawSingleEye(
        canvas: Canvas,
        bounds: RectF,
        eye: EyeSpec,
        gazeX: Float,
        gazeY: Float,
        blink: Float,
        happyArch: Boolean
    ) {
        val ex = bounds.left + bounds.width() * eye.normCx
        val ey = bounds.top + bounds.height() * eye.normCy
        val rx = bounds.width() * eye.normRx
        val ry = bounds.height() * eye.normRy

        if (currentStyle != BubbleStyle.IGUANA && blink < 0.65f) {
            val openVisibility = (1f - blink / 0.65f).coerceIn(0f, 1f)
            val twinkleBoost = 1f + listeningWeight * (0.25f + 0.25f * sin(timeSec * 6f))
            val dotR = rx * 0.21f * twinkleBoost
            val dotX = ex + rx * (0.34f + gazeX)
            val dotY = ey - ry * (0.34f - gazeY)
            catchlightPaint.alpha = (openVisibility * (145 + listeningWeight * 90)).toInt().coerceIn(0, 240)
            canvas.drawCircle(dotX, dotY, dotR, catchlightPaint)

            if (listeningWeight > 0.25f || speakingWeight > 0.25f) {
                catchlightPaint.alpha = (openVisibility * max(listeningWeight, speakingWeight) * 165).toInt().coerceIn(0, 200)
                canvas.drawCircle(ex - rx * 0.30f, ey + ry * 0.32f, dotR * 0.55f, catchlightPaint)
            }
        }

        if (blink <= 0.02f) return

        tempRect.set(ex - rx * 1.08f, ey - ry * 1.08f, ex + rx * 1.08f, ey + ry * 1.08f)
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
            intArrayOf(eye.lidTopColor, eye.lidMidColor, eye.lidBotColor),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(tempRect.left, tempRect.top, tempRect.right, lidBottom, eyelidPaint)
        canvas.restore()

        if (blink > 0.62f) {
            val lineAlpha = (((blink - 0.62f) / 0.38f) * 235f).toInt().coerceIn(0, 240)
            lashPaint.alpha = lineAlpha
            lashPaint.strokeWidth = max(1.6f, rx * 0.26f)
            lashPath.reset()
            if (happyArch) {
                lashPath.moveTo(ex - rx * 0.78f, ey + ry * 0.12f)
                lashPath.quadTo(ex, ey - ry * 0.65f, ex + rx * 0.78f, ey + ry * 0.12f)
            } else {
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
        val happyBurst = if (happyReactionTime > 0f) {
            sin((1f - happyReactionTime / HAPPY_REACTION_DURATION_SEC) * PI).toFloat()
        } else 0f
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
        var color = spec.idleAccentColor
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
        private const val PERK_DURATION_SEC = 0.45f

        private val CORGI_SPEC = MascotSpec(
            drawableRes = R.drawable.corgi_mascot,
            leftEye = EyeSpec(
                normCx = 0.2062f,
                normCy = 0.4297f,
                normRx = 0.044f,
                normRy = 0.050f,
                lidTopColor = Color.rgb(248, 170, 78),
                lidMidColor = Color.rgb(249, 186, 112),
                lidBotColor = Color.rgb(251, 232, 214)
            ),
            rightEye = EyeSpec(
                normCx = 0.5254f,
                normCy = 0.4375f,
                normRx = 0.056f,
                normRy = 0.053f,
                lidTopColor = Color.rgb(248, 170, 78),
                lidMidColor = Color.rgb(249, 186, 112),
                lidBotColor = Color.rgb(251, 232, 214)
            ),
            cheekLeftX = 0.125f,
            cheekLeftY = 0.545f,
            cheekRightX = 0.645f,
            cheekRightY = 0.552f,
            blushColor = Color.rgb(255, 118, 148),
            mouthCx = 0.3376f,
            mouthCy = 0.5677f,
            mouthRx = 0.048f,
            mouthRy = 0.033f,
            mouthPulseColor = Color.rgb(255, 115, 135),
            idleAccentColor = Color.parseColor("#60A5FA"),
            rimPalette = intArrayOf(
                Color.parseColor("#93C5FD"),
                Color.parseColor("#67E8F9"),
                Color.parseColor("#C4B5FD"),
                Color.parseColor("#F9A8D4"),
                Color.parseColor("#FDE68A"),
                Color.parseColor("#93C5FD")
            ),
            targetHeightRatio = 1.66f
        )

        private val PENGUIN_SPEC = MascotSpec(
            drawableRes = R.drawable.penguin_mascot,
            leftEye = EyeSpec(
                normCx = 0.3074f,
                normCy = 0.2721f,
                normRx = 0.058f,
                normRy = 0.057f,
                lidTopColor = Color.rgb(220, 229, 244),
                lidMidColor = Color.rgb(212, 222, 238),
                lidBotColor = Color.rgb(228, 232, 242)
            ),
            rightEye = EyeSpec(
                normCx = 0.6882f,
                normCy = 0.2721f,
                normRx = 0.059f,
                normRy = 0.055f,
                lidTopColor = Color.rgb(255, 253, 248),
                lidMidColor = Color.rgb(255, 250, 240),
                lidBotColor = Color.rgb(254, 246, 232)
            ),
            cheekLeftX = 0.245f,
            cheekLeftY = 0.375f,
            cheekRightX = 0.755f,
            cheekRightY = 0.375f,
            blushColor = Color.rgb(255, 143, 168),
            mouthCx = 0.5000f,
            mouthCy = 0.3411f,
            mouthRx = 0.088f,
            mouthRy = 0.055f,
            mouthPulseColor = Color.rgb(255, 185, 45),
            idleAccentColor = Color.parseColor("#38BDF8"),
            rimPalette = intArrayOf(
                Color.parseColor("#7DD3FC"),
                Color.parseColor("#A5F3FC"),
                Color.parseColor("#C7D2FE"),
                Color.parseColor("#FDBA74"),
                Color.parseColor("#BAE6FD"),
                Color.parseColor("#7DD3FC")
            ),
            targetHeightRatio = 1.62f,
            hopMultiplier = 0.95f,
            tiltMultiplier = 1.35f
        )

        private val RABBIT_SPEC = MascotSpec(
            drawableRes = R.drawable.rabbit_mascot,
            leftEye = EyeSpec(
                normCx = 0.3131f,
                normCy = 0.2500f,
                normRx = 0.043f,
                normRy = 0.050f,
                lidTopColor = Color.rgb(228, 217, 206),
                lidMidColor = Color.rgb(238, 227, 215),
                lidBotColor = Color.rgb(245, 234, 222)
            ),
            rightEye = EyeSpec(
                normCx = 0.6644f,
                normCy = 0.2513f,
                normRx = 0.044f,
                normRy = 0.049f,
                lidTopColor = Color.rgb(245, 235, 225),
                lidMidColor = Color.rgb(250, 241, 232),
                lidBotColor = Color.rgb(252, 244, 236)
            ),
            cheekLeftX = 0.245f,
            cheekLeftY = 0.340f,
            cheekRightX = 0.735f,
            cheekRightY = 0.340f,
            blushColor = Color.rgb(255, 164, 184),
            mouthCx = 0.4913f,
            mouthCy = 0.360f,
            mouthRx = 0.055f,
            mouthRy = 0.036f,
            mouthPulseColor = Color.rgb(255, 155, 180),
            idleAccentColor = Color.parseColor("#F472B6"),
            rimPalette = intArrayOf(
                Color.parseColor("#F9A8D4"),
                Color.parseColor("#FBCFE8"),
                Color.parseColor("#BAE6FD"),
                Color.parseColor("#DDD6FE"),
                Color.parseColor("#FDE68A"),
                Color.parseColor("#F9A8D4")
            ),
            targetHeightRatio = 1.66f,
            hopMultiplier = 1.25f,
            tiltMultiplier = 1.05f
        )

        private val IGUANA_SPEC = MascotSpec(
            drawableRes = R.drawable.iguana_mascot,
            leftEye = EyeSpec(
                normCx = 0.2695f,
                normCy = 0.3763f,
                normRx = 0.046f,
                normRy = 0.067f,
                lidTopColor = Color.rgb(248, 208, 210),
                lidMidColor = Color.rgb(250, 216, 218),
                lidBotColor = Color.rgb(252, 222, 224)
            ),
            rightEye = EyeSpec(
                normCx = 0.7292f,
                normCy = 0.3790f,
                normRx = 0.047f,
                normRy = 0.067f,
                lidTopColor = Color.rgb(248, 208, 210),
                lidMidColor = Color.rgb(250, 216, 218),
                lidBotColor = Color.rgb(252, 222, 224)
            ),
            cheekLeftX = 0.255f,
            cheekLeftY = 0.468f,
            cheekRightX = 0.745f,
            cheekRightY = 0.468f,
            blushColor = Color.rgb(244, 114, 182),
            mouthCx = 0.5000f,
            mouthCy = 0.392f,
            mouthRx = 0.085f,
            mouthRy = 0.028f,
            mouthPulseColor = Color.rgb(255, 112, 166),
            idleAccentColor = Color.parseColor("#EC4899"),
            rimPalette = intArrayOf(
                Color.parseColor("#F472B6"),
                Color.parseColor("#FB7185"),
                Color.parseColor("#67E8F9"),
                Color.parseColor("#E879F9"),
                Color.parseColor("#FBCFE8"),
                Color.parseColor("#F472B6")
            ),
            targetHeightRatio = 1.58f,
            hopMultiplier = 1.1f,
            tiltMultiplier = 1.2f
        )

        private fun specFor(style: BubbleStyle): MascotSpec = when (style) {
            BubbleStyle.CORGI -> CORGI_SPEC
            BubbleStyle.PENGUIN -> PENGUIN_SPEC
            BubbleStyle.RABBIT -> RABBIT_SPEC
            BubbleStyle.IGUANA -> IGUANA_SPEC
            BubbleStyle.SIRI_ORB -> CORGI_SPEC
        }
    }
}

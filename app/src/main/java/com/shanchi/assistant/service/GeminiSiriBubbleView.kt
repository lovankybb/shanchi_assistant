package com.shanchi.assistant.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Siri-inspired iridescent floating orb with slow, continuously shifting
 * multi-color gradients, soft glowing aura, and state-reactive motion.
 */
class GeminiSiriBubbleView(context: Context) : View(context) {

    enum class BubbleMode {
        IDLE,
        LISTENING,
        THINKING,
        AWAITING_CONFIRMATION,
        SPEAKING,
        ERROR
    }

    private var mode: BubbleMode = BubbleMode.IDLE
    private var audioLevel: Float = 0f
    private var phase: Float = 0f

    private var currentPalette: IntArray = PALETTE_IDLE_SOFT
    private var sweepShader: SweepGradient? = null
    private var rimShader: SweepGradient? = null
    private var lastShaderCx: Float = -1f
    private var lastShaderCy: Float = -1f

    private val matrix = Matrix()
    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val baseOrbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private var animator: ValueAnimator? = null
    private var currentCycleMs: Long = CYCLE_IDLE_MS

    fun setBubbleMode(nextMode: BubbleMode) {
        if (mode == nextMode) return
        mode = nextMode
        currentPalette = when (nextMode) {
            BubbleMode.IDLE -> PALETTE_IDLE_SOFT
            BubbleMode.LISTENING -> PALETTE_LISTENING_SOFT
            BubbleMode.THINKING -> PALETTE_THINKING_SOFT
            BubbleMode.AWAITING_CONFIRMATION -> PALETTE_CONFIRM_SOFT
            BubbleMode.SPEAKING -> PALETTE_SPEAKING_SOFT
            BubbleMode.ERROR -> PALETTE_ERROR_SOFT
        }
        rebuildSweepShaders(lastShaderCx, lastShaderCy)
        updateAnimatorSpeed(
            when (nextMode) {
                BubbleMode.IDLE -> CYCLE_IDLE_MS
                BubbleMode.LISTENING -> CYCLE_ACTIVE_MS
                BubbleMode.THINKING -> CYCLE_FAST_MS
                BubbleMode.AWAITING_CONFIRMATION -> CYCLE_ACTIVE_MS
                BubbleMode.SPEAKING -> CYCLE_ACTIVE_MS
                BubbleMode.ERROR -> CYCLE_IDLE_MS
            }
        )
        invalidate()
    }

    fun setAudioLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        if (kotlin.math.abs(clamped - audioLevel) < 0.02f) return
        audioLevel = clamped
        if (mode == BubbleMode.LISTENING) {
            invalidate()
        }
    }

    fun startAnimation() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = currentCycleMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimation() {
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
        rebuildSweepShaders(w / 2f, h / 2f)
    }

    private fun updateAnimatorSpeed(targetDurationMs: Long) {
        if (currentCycleMs == targetDurationMs) return
        currentCycleMs = targetDurationMs
        animator?.duration = targetDurationMs
    }

    private fun rebuildSweepShaders(cx: Float, cy: Float) {
        if (cx <= 0f || cy <= 0f) return
        lastShaderCx = cx
        lastShaderCy = cy
        sweepShader = SweepGradient(cx, cy, currentPalette, null)
        rimShader = SweepGradient(cx, cy, currentPalette, null)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val minDim = minOf(w, h)
        val angleRad = phase * (2f * PI.toFloat())
        val angleDeg = phase * 360f

        val breath = when (mode) {
            BubbleMode.LISTENING -> 1f + 0.045f * sin(angleRad * 2f) + audioLevel * 0.08f
            BubbleMode.SPEAKING -> 1f + 0.04f * sin(angleRad * 2f)
            BubbleMode.THINKING -> 1f + 0.03f * sin(angleRad * 2f)
            else -> 1f + 0.02f * sin(angleRad)
        }
        val baseRadius = (minDim * 0.39f) * breath

        // 1. Soft outer iridescent halo (slowly shifting hue)
        val haloIndex = ((phase * (currentPalette.size - 1)).toInt()).coerceIn(0, currentPalette.size - 2)
        val haloFrac = (phase * (currentPalette.size - 1)) - haloIndex
        val haloColor = blendColors(currentPalette[haloIndex], currentPalette[haloIndex + 1], haloFrac)
        val haloRadius = baseRadius * (1.26f + if (mode == BubbleMode.LISTENING) audioLevel * 0.12f else 0f)
        auraPaint.shader = RadialGradient(
            cx,
            cy,
            haloRadius,
            intArrayOf(
                withAlpha(haloColor, if (mode == BubbleMode.IDLE) 55 else 85),
                withAlpha(haloColor, 18),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.45f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloRadius, auraPaint)

        // 2. Slowly rotating base iridescent sphere (softened opacity)
        val activeSweep = sweepShader ?: SweepGradient(cx, cy, currentPalette, null).also {
            sweepShader = it
        }
        matrix.reset()
        matrix.setRotate(angleDeg, cx, cy)
        activeSweep.setLocalMatrix(matrix)
        baseOrbPaint.shader = activeSweep
        baseOrbPaint.alpha = 190
        canvas.drawCircle(cx, cy, baseRadius, baseOrbPaint)

        // 3. Gently drifting Siri-like internal color waves
        val blob1Color = currentPalette[(haloIndex + 1) % (currentPalette.size - 1)]
        val blob2Color = currentPalette[(haloIndex + 2) % (currentPalette.size - 1)]
        val blob3Color = currentPalette[(haloIndex + 3) % (currentPalette.size - 1)]

        val drift1X = cx + cos(angleRad) * (baseRadius * 0.32f)
        val drift1Y = cy + sin(angleRad) * (baseRadius * 0.32f)
        blobPaint.shader = RadialGradient(
            drift1X,
            drift1Y,
            baseRadius * 0.95f,
            intArrayOf(withAlpha(blob1Color, 100), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseRadius, blobPaint)

        val drift2X = cx + cos(-angleRad + 2.1f) * (baseRadius * 0.30f)
        val drift2Y = cy + sin(-angleRad + 2.1f) * (baseRadius * 0.30f)
        blobPaint.shader = RadialGradient(
            drift2X,
            drift2Y,
            baseRadius * 0.88f,
            intArrayOf(withAlpha(blob2Color, 90), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseRadius, blobPaint)

        val drift3X = cx + cos(angleRad * 0.5f + 4.0f) * (baseRadius * 0.24f)
        val drift3Y = cy + sin(angleRad * 0.5f + 4.0f) * (baseRadius * 0.24f)
        blobPaint.shader = RadialGradient(
            drift3X,
            drift3Y,
            baseRadius * 0.72f,
            intArrayOf(withAlpha(blob3Color, 70), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseRadius, blobPaint)

        // 4. Subtle glass sheen & spherical depth
        glossPaint.shader = RadialGradient(
            cx - baseRadius * 0.28f,
            cy - baseRadius * 0.32f,
            baseRadius * 1.15f,
            intArrayOf(
                Color.argb(95, 255, 255, 255),
                Color.argb(15, 255, 255, 255),
                Color.argb(24, 15, 23, 42)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseRadius, glossPaint)

        // 5. Counter-rotating luminous rim
        val strokeWidth = minDim * 0.036f
        val activeRim = rimShader ?: SweepGradient(cx, cy, currentPalette, null).also {
            rimShader = it
        }
        matrix.reset()
        matrix.setRotate(-angleDeg, cx, cy)
        activeRim.setLocalMatrix(matrix)
        rimPaint.strokeWidth = strokeWidth
        rimPaint.shader = activeRim
        rimPaint.alpha = 140
        canvas.drawCircle(cx, cy, baseRadius - strokeWidth * 0.5f, rimPaint)
    }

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
        private const val CYCLE_IDLE_MS = 9_500L
        private const val CYCLE_ACTIVE_MS = 4_800L
        private const val CYCLE_FAST_MS = 2_800L

        private fun softenPalette(colors: IntArray): IntArray = IntArray(colors.size) { index ->
            val c = colors[index]
            val r = (Color.red(c) + (255 - Color.red(c)) * 0.48f).toInt()
            val g = (Color.green(c) + (255 - Color.green(c)) * 0.48f).toInt()
            val b = (Color.blue(c) + (255 - Color.blue(c)) * 0.48f).toInt()
            Color.argb(Color.alpha(c), r, g, b)
        }

        private val PALETTE_IDLE_SOFT = softenPalette(
            intArrayOf(
                Color.parseColor("#4285F4"),
                Color.parseColor("#7C3AED"),
                Color.parseColor("#EC4899"),
                Color.parseColor("#22D3EE"),
                Color.parseColor("#38BDF8"),
                Color.parseColor("#4285F4")
            )
        )

        private val PALETTE_LISTENING_SOFT = softenPalette(
            intArrayOf(
                Color.parseColor("#00E5FF"),
                Color.parseColor("#3B82F6"),
                Color.parseColor("#A855F7"),
                Color.parseColor("#F43F5E"),
                Color.parseColor("#22D3EE"),
                Color.parseColor("#00E5FF")
            )
        )

        private val PALETTE_THINKING_SOFT = softenPalette(
            intArrayOf(
                Color.parseColor("#60A5FA"),
                Color.parseColor("#818CF8"),
                Color.parseColor("#C084FC"),
                Color.parseColor("#38BDF8"),
                Color.parseColor("#60A5FA")
            )
        )

        private val PALETTE_SPEAKING_SOFT = softenPalette(
            intArrayOf(
                Color.parseColor("#38BDF8"),
                Color.parseColor("#2DD4BF"),
                Color.parseColor("#A78BFA"),
                Color.parseColor("#F472B6"),
                Color.parseColor("#38BDF8")
            )
        )

        private val PALETTE_CONFIRM_SOFT = softenPalette(
            intArrayOf(
                Color.parseColor("#F59E0B"),
                Color.parseColor("#FB7185"),
                Color.parseColor("#FBBF24"),
                Color.parseColor("#F97316"),
                Color.parseColor("#F59E0B")
            )
        )

        private val PALETTE_ERROR_SOFT = softenPalette(
            intArrayOf(
                Color.parseColor("#EF4444"),
                Color.parseColor("#F97316"),
                Color.parseColor("#EC4899"),
                Color.parseColor("#EF4444")
            )
        )
    }
}

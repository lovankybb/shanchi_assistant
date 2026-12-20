package com.shanchi.assistant.service.threed

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.TextureView
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.service.AssistantBubbleController
import com.shanchi.assistant.service.BubbleMode
import com.shanchi.assistant.service.LivelyBehavior
import kotlin.math.exp

/**
 * Transparent 3D [TextureView] rendering mascots for
 * [com.shanchi.assistant.core.model.BubbleDisplayMode.LIVELY].
 *
 * Uses Google Filament + `gltfio` when a matching `.glb` asset exists under
 * `assets/mascots/`, and seamlessly falls back to the procedural OpenGL ES 2.0
 * renderer ([Mascot3DScene]) for `SIRI_ORB` or any missing `.glb`.
 */
class Mascot3DTextureView @JvmOverloads constructor(
    context: Context,
    initialStyle: BubbleStyle = BubbleStyle.CORGI,
    attrs: AttributeSet? = null
) : TextureView(context, attrs), TextureView.SurfaceTextureListener, AssistantBubbleController {

    @Volatile
    private var requestedStyle: BubbleStyle = initialStyle

    @Volatile
    private var requestedMode: BubbleMode = BubbleMode.IDLE

    @Volatile
    private var requestedBehavior: LivelyBehavior = LivelyBehavior.STROLL

    @Volatile
    private var requestedAudioLevel: Float = 0f

    @Volatile
    private var requestedPressed: Boolean = false

    @Volatile
    private var requestedDragging: Boolean = false

    @Volatile
    private var requestedDragVelX: Float = 0f

    @Volatile
    private var requestedDragVelY: Float = 0f

    @Volatile
    private var requestedTouchNormX: Float = 0f

    @Volatile
    private var requestedTouchNormY: Float = 0f

    @Volatile
    private var requestedTouchActive: Boolean = false

    @Volatile
    private var requestedWalkSpeedNorm: Float = 0f

    @Volatile
    private var requestedTargetYawDeg: Float = 0f

    @Volatile
    private var requestedHeadLookYawDeg: Float = 0f

    @Volatile
    private var happyTriggerFlag: Boolean = false

    @Volatile
    private var alertTriggerFlag: Boolean = false

    @Volatile
    private var speakEntryTriggerFlag: Boolean = false

    @Volatile
    private var landingSettleFlag: Boolean = false

    @Volatile
    private var animating: Boolean = false

    private var surfaceAvailable: Boolean = false
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0
    private var renderThread: GLRenderThread? = null
    private val threadLock = Any()

    // Main-thread Google Filament backend for `.glb` mascots
    private var filamentRenderer: FilamentMascotRenderer? = null
    private val filamentSim = Mascot3DSimulation()
    private var filamentLastTickMs: Long = 0L
    private var filamentLastRenderMs: Long = 0L
    private var choreographerScheduled: Boolean = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            choreographerScheduled = false
            val renderer = filamentRenderer
            if (!animating || renderer == null || !isAttachedToWindow) return

            val nowMs = SystemClock.uptimeMillis()
            val dt = if (filamentLastTickMs == 0L) 0.016f else ((nowMs - filamentLastTickMs) / 1000f)
            filamentLastTickMs = nowMs

            val input = snapshotControlInput(dt)
            consumeTriggerFlags(filamentSim)
            val animState = filamentSim.step(dt, input)

            val calm = filamentSim.isCalmIdle(input)
            val minPeriod = if (calm) FRAME_PERIOD_CALM_MS else 0L
            if (minPeriod == 0L || (nowMs - filamentLastRenderMs) >= minPeriod) {
                filamentLastRenderMs = nowMs
                val hop = Mascot3DScene.computeHopOffset(animState)
                val shake = Mascot3DScene.computeErrorShakeX(animState)
                renderer.renderFrame(frameTimeNanos, requestedStyle, animState, hop, shake)
            }

            if (animating && filamentRenderer != null) {
                scheduleNextChoreographerFrame()
            }
        }
    }

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun setMascotStyle(style: BubbleStyle) {
        if (requestedStyle == style) return
        requestedStyle = style
        triggerHappyReaction()
        if (isAttachedToWindow) {
            syncActiveBackend()
        }
    }

    override fun setBubbleMode(nextMode: BubbleMode) {
        if (requestedMode == nextMode) return
        requestedMode = nextMode
        when (nextMode) {
            BubbleMode.LISTENING -> alertTriggerFlag = true
            BubbleMode.SPEAKING -> speakEntryTriggerFlag = true
            else -> Unit
        }
    }

    override fun setAudioLevel(level: Float) {
        requestedAudioLevel = level.coerceIn(0f, 1f)
    }

    override fun onPressChanged(pressed: Boolean) {
        requestedPressed = pressed
        if (!pressed) {
            requestedDragging = false
            requestedDragVelX = 0f
            requestedDragVelY = 0f
        }
    }

    override fun onDragDelta(dx: Float, dy: Float) {
        requestedDragging = true
        requestedDragVelX = (dx * 0.7f).coerceIn(-35f, 35f)
        requestedDragVelY = (dy * 0.7f).coerceIn(-35f, 35f)
    }

    override fun onTouchFocus(normX: Float, normY: Float, active: Boolean) {
        requestedTouchActive = active
        if (active) {
            requestedTouchNormX = normX.coerceIn(-1f, 1f)
            requestedTouchNormY = normY.coerceIn(-1f, 1f)
        } else {
            requestedTouchNormX = 0f
            requestedTouchNormY = 0f
        }
    }

    override fun triggerHappyReaction() {
        happyTriggerFlag = true
    }

    override fun triggerLandingSettle() {
        requestedDragging = false
        requestedDragVelX = 0f
        requestedDragVelY = 0f
        landingSettleFlag = true
    }

    override fun setWalkMotion(walkSpeedNorm: Float, targetYawDeg: Float) {
        val clampedSpeed = walkSpeedNorm.coerceIn(0f, 1.8f)
        requestedBehavior = if (clampedSpeed > 0.05f) LivelyBehavior.STROLL else LivelyBehavior.LOOK_AROUND
        requestedWalkSpeedNorm = clampedSpeed
        requestedTargetYawDeg = targetYawDeg.coerceIn(-85f, 85f)
        requestedHeadLookYawDeg = 0f
    }

    override fun setLivelyBehavior(
        behavior: LivelyBehavior,
        walkSpeedNorm: Float,
        targetYawDeg: Float,
        headLookYawDeg: Float
    ) {
        requestedBehavior = behavior
        requestedWalkSpeedNorm = walkSpeedNorm.coerceIn(0f, 1.8f)
        requestedTargetYawDeg = targetYawDeg.coerceIn(-85f, 85f)
        requestedHeadLookYawDeg = headLookYawDeg.coerceIn(-45f, 45f)
    }

    override fun startAnimation() {
        animating = true
        if (!isAttachedToWindow) return
        if (filamentRenderer != null) {
            filamentLastTickMs = 0L
            scheduleNextChoreographerFrame()
        } else {
            synchronized(threadLock) {
                ensureRenderThreadLocked()
                renderThread?.setPaused(false)
            }
        }
    }

    override fun stopAnimation() {
        animating = false
        cancelChoreographerFrame()
        synchronized(threadLock) {
            renderThread?.setPaused(true)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val w = width.coerceAtLeast(1).toFloat()
                val h = height.coerceAtLeast(1).toFloat()
                val nx = ((event.x / w) * 2f - 1f).coerceIn(-1f, 1f)
                val ny = ((event.y / h) * 2f - 1f).coerceIn(-1f, 1f)
                onTouchFocus(nx, ny, active = true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                onTouchFocus(0f, 0f, active = false)
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onPressChanged(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onPressChanged(false)
        }
        return super.onTouchEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncActiveBackend()
        startAnimation()
    }

    override fun onDetachedFromWindow() {
        cancelChoreographerFrame()
        teardownFilament()
        shutdownRenderThread()
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        synchronized(threadLock) {
            surfaceAvailable = true
            surfaceWidth = width
            surfaceHeight = height
            if (filamentRenderer == null) {
                ensureRenderThreadLocked(surface)
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        synchronized(threadLock) {
            surfaceWidth = width
            surfaceHeight = height
            renderThread?.onResize(width, height)
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        synchronized(threadLock) {
            surfaceAvailable = false
        }
        shutdownRenderThread()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun syncActiveBackend() {
        val style = requestedStyle
        val shouldUseFilament = GlbMascotSpec.hasGlbAsset(context.assets, style)
        if (shouldUseFilament) {
            shutdownRenderThread()
            val renderer = filamentRenderer ?: runCatching {
                FilamentMascotRenderer(context, this)
            }.getOrNull()?.also {
                filamentRenderer = it
            }
            if (renderer != null && renderer.loadStyle(style)) {
                if (animating) {
                    scheduleNextChoreographerFrame()
                }
                return
            }
            // Corrupt or failed `.glb`: cleanly fall back to procedural GL ES 2.0
            teardownFilament()
        } else if (filamentRenderer != null) {
            teardownFilament()
        }

        // Restore TextureView listener because UiHelper.detach() clears it
        surfaceTextureListener = this
        val st = surfaceTexture
        if (isAvailable && st != null) {
            synchronized(threadLock) {
                surfaceAvailable = true
                surfaceWidth = width
                surfaceHeight = height
                ensureRenderThreadLocked(st)
                renderThread?.setPaused(!animating)
            }
        }
    }

    private fun teardownFilament() {
        cancelChoreographerFrame()
        filamentRenderer?.let { renderer ->
            renderer.destroy()
            filamentRenderer = null
        }
    }

    private fun scheduleNextChoreographerFrame() {
        if (choreographerScheduled || !animating || filamentRenderer == null) return
        choreographerScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun cancelChoreographerFrame() {
        if (!choreographerScheduled) return
        choreographerScheduled = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private fun snapshotControlInput(dtSec: Float): Mascot3DControlInput {
        val input = Mascot3DControlInput(
            mode = requestedMode,
            behavior = requestedBehavior,
            audioLevel = requestedAudioLevel,
            pressed = requestedPressed,
            dragging = requestedDragging,
            dragVelX = requestedDragVelX,
            dragVelY = requestedDragVelY,
            touchNormX = requestedTouchNormX,
            touchNormY = requestedTouchNormY,
            touchActive = requestedTouchActive,
            walkSpeedNorm = requestedWalkSpeedNorm,
            targetYawDeg = requestedTargetYawDeg,
            headLookYawDeg = requestedHeadLookYawDeg
        )
        if (requestedDragging) {
            val factor = 1f - exp(-10f * dtSec.coerceIn(0.001f, 0.05f))
            requestedDragVelX += (0f - requestedDragVelX) * factor
            requestedDragVelY += (0f - requestedDragVelY) * factor
        }
        return input
    }

    private fun consumeTriggerFlags(sim: Mascot3DSimulation) {
        if (happyTriggerFlag) {
            happyTriggerFlag = false
            sim.triggerHappy()
        }
        if (alertTriggerFlag) {
            alertTriggerFlag = false
            sim.triggerAlert()
        }
        if (speakEntryTriggerFlag) {
            speakEntryTriggerFlag = false
            sim.triggerSpeakEntry()
        }
        if (landingSettleFlag) {
            landingSettleFlag = false
            sim.triggerLandingSettle()
        }
    }

    private fun ensureRenderThreadLocked(surface: SurfaceTexture? = surfaceTexture) {
        if (!surfaceAvailable || surface == null || filamentRenderer != null) return
        if (renderThread != null) return
        val thread = GLRenderThread(surface, surfaceWidth, surfaceHeight, !animating)
        renderThread = thread
        thread.start()
    }

    private fun shutdownRenderThread() {
        val thread: GLRenderThread?
        synchronized(threadLock) {
            thread = renderThread
            renderThread = null
        }
        thread?.requestExitAndWait()
    }

    private inner class GLRenderThread(
        private val surfaceTexture: SurfaceTexture,
        initialWidth: Int,
        initialHeight: Int,
        initiallyPaused: Boolean
    ) : Thread("Shanchi3DMascotGL") {

        private val lock = Object()
        private var shouldExit = false
        private var paused = initiallyPaused
        private var pendingWidth = initialWidth
        private var pendingHeight = initialHeight
        private var sizeDirty = true

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private val simulation = Mascot3DSimulation()

        fun setPaused(pause: Boolean) {
            synchronized(lock) {
                paused = pause
                lock.notifyAll()
            }
        }

        fun onResize(width: Int, height: Int) {
            synchronized(lock) {
                pendingWidth = width
                pendingHeight = height
                sizeDirty = true
                lock.notifyAll()
            }
        }

        fun requestExitAndWait() {
            synchronized(lock) {
                shouldExit = true
                lock.notifyAll()
            }
            runCatching { join(1_000L) }
        }

        override fun run() {
            if (!initEgl()) return
            val scene = runCatching { Mascot3DScene() }.getOrNull()
            if (scene == null) {
                releaseEgl()
                return
            }

            var lastTickMs = SystemClock.uptimeMillis()
            try {
                while (true) {
                    var resizeW = 0
                    var resizeH = 0
                    var doResize = false

                    synchronized(lock) {
                        while (paused && !shouldExit) {
                            lock.wait()
                            lastTickMs = SystemClock.uptimeMillis()
                        }
                        if (shouldExit) return
                        if (sizeDirty) {
                            resizeW = pendingWidth
                            resizeH = pendingHeight
                            sizeDirty = false
                            doResize = true
                        }
                    }

                    if (doResize) {
                        scene.updateViewport(resizeW, resizeH)
                    }

                    val frameStartMs = SystemClock.uptimeMillis()
                    val dt = ((frameStartMs - lastTickMs) / 1000f).coerceIn(0.001f, 0.05f)
                    lastTickMs = frameStartMs

                    val input = snapshotControlInput(dt)
                    consumeTriggerFlags(simulation)
                    val animState = simulation.step(dt, input)
                    scene.render(requestedStyle, animState)
                    EGL14.eglSwapBuffers(eglDisplay, eglSurface)

                    val framePeriodMs = if (simulation.isCalmIdle(input)) {
                        FRAME_PERIOD_CALM_MS
                    } else {
                        FRAME_PERIOD_MS
                    }

                    val elapsedMs = SystemClock.uptimeMillis() - frameStartMs
                    val sleepMs = framePeriodMs - elapsedMs
                    if (sleepMs > 1L) {
                        synchronized(lock) {
                            if (!shouldExit && !paused) {
                                lock.wait(sleepMs)
                            }
                        }
                    }
                }
            } finally {
                scene.release()
                releaseEgl()
            }
        }

        private fun initEgl(): Boolean {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

            val config = chooseEglConfig(eglDisplay) ?: return false
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return false

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surfaceTexture, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return false

            return EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        }

        private fun chooseEglConfig(display: EGLDisplay): EGLConfig? {
            val msaaAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_SAMPLE_BUFFERS, 1,
                EGL14.EGL_SAMPLES, 4,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (EGL14.eglChooseConfig(display, msaaAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null
            ) {
                return configs[0]
            }

            val fallbackAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE
            )
            if (EGL14.eglChooseConfig(display, fallbackAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0
            ) {
                return configs[0]
            }
            return null
        }

        private fun releaseEgl() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface)
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                }
                EGL14.eglTerminate(eglDisplay)
            }
            eglSurface = EGL14.EGL_NO_SURFACE
            eglContext = EGL14.EGL_NO_CONTEXT
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    companion object {
        private const val FRAME_PERIOD_MS = 16L
        private const val FRAME_PERIOD_CALM_MS = 33L
    }
}

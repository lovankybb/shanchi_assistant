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
import android.view.TextureView
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.service.AssistantBubbleController
import com.shanchi.assistant.service.BubbleMode
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Transparent OpenGL ES 2.0 [TextureView] rendering 3D animated mascots for
 * [com.shanchi.assistant.core.model.BubbleDisplayMode.LIVELY].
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
    private var requestedAudioLevel: Float = 0f

    @Volatile
    private var requestedPressed: Boolean = false

    @Volatile
    private var requestedWalkSpeedNorm: Float = 0f

    @Volatile
    private var requestedTargetYawDeg: Float = 0f

    @Volatile
    private var happyTriggerFlag: Boolean = false

    @Volatile
    private var animating: Boolean = false

    private var surfaceAvailable: Boolean = false
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0
    private var renderThread: GLRenderThread? = null
    private val threadLock = Any()

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun setMascotStyle(style: BubbleStyle) {
        if (requestedStyle == style) return
        requestedStyle = style
        triggerHappyReaction()
    }

    override fun setBubbleMode(nextMode: BubbleMode) {
        if (requestedMode == nextMode) return
        requestedMode = nextMode
        if (nextMode == BubbleMode.LISTENING || nextMode == BubbleMode.SPEAKING) {
            happyTriggerFlag = true
        }
    }

    override fun setAudioLevel(level: Float) {
        requestedAudioLevel = level.coerceIn(0f, 1f)
    }

    override fun onPressChanged(pressed: Boolean) {
        requestedPressed = pressed
    }

    override fun triggerHappyReaction() {
        happyTriggerFlag = true
    }

    override fun setWalkMotion(walkSpeedNorm: Float, targetYawDeg: Float) {
        requestedWalkSpeedNorm = walkSpeedNorm.coerceIn(0f, 1f)
        requestedTargetYawDeg = targetYawDeg.coerceIn(-85f, 85f)
    }

    override fun startAnimation() {
        synchronized(threadLock) {
            animating = true
            ensureRenderThreadLocked()
            renderThread?.setPaused(false)
        }
    }

    override fun stopAnimation() {
        synchronized(threadLock) {
            animating = false
            renderThread?.setPaused(true)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimation()
    }

    override fun onDetachedFromWindow() {
        shutdownRenderThread()
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        synchronized(threadLock) {
            surfaceAvailable = true
            surfaceWidth = width
            surfaceHeight = height
            ensureRenderThreadLocked(surface)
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

    private fun ensureRenderThreadLocked(surface: SurfaceTexture? = surfaceTexture) {
        if (!surfaceAvailable || surface == null) return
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

        // Simulation state (owned by GL thread)
        private var timeSec = 0f
        private var walkPhase = 0f
        private var smoothWalkSpeed = 0f
        private var currentYawDeg = 0f
        private var smoothAudio = 0f
        private var pressWeight = 0f
        private var happyTime = 0f
        private var listenWeight = 0f
        private var thinkWeight = 0f
        private var speakWeight = 0f
        private var confirmWeight = 0f
        private var errorWeight = 0f
        private var errorAnimSec = 0f
        private var lastMode = BubbleMode.IDLE

        private var nextBlinkSec = 2.0f
        private var blinkTimer = -1f
        private var blinkAmount = 0f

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

                    val animState = stepSimulation(dt)
                    scene.render(requestedStyle, animState)
                    EGL14.eglSwapBuffers(eglDisplay, eglSurface)

                    val elapsedMs = SystemClock.uptimeMillis() - frameStartMs
                    val sleepMs = FRAME_PERIOD_MS - elapsedMs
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

        private fun stepSimulation(dt: Float): Mascot3DAnimState {
            timeSec += dt
            val mode = requestedMode
            if (mode != lastMode) {
                if (mode == BubbleMode.ERROR) errorAnimSec = 0f
                lastMode = mode
            }

            if (happyTriggerFlag) {
                happyTriggerFlag = false
                happyTime = Mascot3DScene.HAPPY_DURATION_SEC
            }
            if (happyTime > 0f) {
                happyTime = max(0f, happyTime - dt)
            }

            smoothAudio = damp(smoothAudio, requestedAudioLevel, 12f, dt)
            pressWeight = damp(pressWeight, if (requestedPressed) 1f else 0f, 18f, dt)
            listenWeight = damp(listenWeight, if (mode == BubbleMode.LISTENING) 1f else 0f, 8f, dt)
            thinkWeight = damp(thinkWeight, if (mode == BubbleMode.THINKING) 1f else 0f, 7f, dt)
            speakWeight = damp(speakWeight, if (mode == BubbleMode.SPEAKING) 1f else 0f, 8f, dt)
            confirmWeight = damp(confirmWeight, if (mode == BubbleMode.AWAITING_CONFIRMATION) 1f else 0f, 8f, dt)
            errorWeight = damp(errorWeight, if (mode == BubbleMode.ERROR) 1f else 0f, 10f, dt)
            if (mode == BubbleMode.ERROR) errorAnimSec += dt

            smoothWalkSpeed = damp(smoothWalkSpeed, requestedWalkSpeedNorm, 10f, dt)
            walkPhase += dt * (2.5f + smoothWalkSpeed * 8.5f) * smoothWalkSpeed
            currentYawDeg = damp(currentYawDeg, requestedTargetYawDeg, 9f, dt)

            if (blinkTimer >= 0f) {
                blinkTimer += dt
                if (blinkTimer >= BLINK_DURATION_SEC) {
                    blinkAmount = 0f
                    blinkTimer = -1f
                    nextBlinkSec = timeSec + 2.6f + Random.nextFloat() * 2.4f
                } else {
                    blinkAmount = sin((blinkTimer / BLINK_DURATION_SEC) * PI.toFloat()).coerceIn(0f, 1f)
                }
            } else if (timeSec >= nextBlinkSec) {
                blinkTimer = 0f
            }

            // Accent color blend for aura/orb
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
                blinkAmount = blinkAmount,
                happyTime = happyTime,
                pressWeight = pressWeight,
                audioLevel = smoothAudio,
                listenWeight = listenWeight,
                thinkWeight = thinkWeight,
                speakWeight = speakWeight,
                confirmWeight = confirmWeight,
                errorWeight = errorWeight,
                errorAnimSec = errorAnimSec,
                accentR = ar,
                accentG = ag,
                accentB = ab
            )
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

    private fun damp(current: Float, target: Float, rate: Float, dt: Float): Float {
        val factor = 1f - exp(-rate * dt)
        return current + (target - current) * factor
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    companion object {
        private const val FRAME_PERIOD_MS = 16L
        private const val BLINK_DURATION_SEC = 0.21f
    }
}

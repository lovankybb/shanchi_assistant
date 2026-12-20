package com.shanchi.assistant.service.threed

import android.opengl.GLES20
import android.opengl.Matrix
import com.shanchi.assistant.core.model.BubbleStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Shared animation snapshot consumed on the GL render thread each frame.
 */
internal data class Mascot3DAnimState(
    val timeSec: Float = 0f,
    val walkPhase: Float = 0f,
    val walkSpeedNorm: Float = 0f,
    val currentYawDeg: Float = 0f,
    val blinkAmount: Float = 0f,
    val happyTime: Float = 0f,
    val pressWeight: Float = 0f,
    val audioLevel: Float = 0f,
    val listenWeight: Float = 0f,
    val thinkWeight: Float = 0f,
    val speakWeight: Float = 0f,
    val confirmWeight: Float = 0f,
    val errorWeight: Float = 0f,
    val errorAnimSec: Float = 0f,
    val accentR: Float = 0.38f,
    val accentG: Float = 0.65f,
    val accentB: Float = 0.98f
)

/**
 * Renders 3D rigged mascots matching the 4 Figma artworks (Corgi, Penguin, Rabbit, Iguana)
 * plus a 3D iridescent Siri Orb using OpenGL ES 2.0.
 */
internal class Mascot3DScene {

    private val shaders = Mascot3DShaders()

    // Shared reusable outward-CCW meshes
    private val sphere = MeshBuilder3D.ellipsoid(1f, 1f, 1f, latSegs = 22, lonSegs = 30)
    private val pearBody = MeshBuilder3D.ellipsoid(
        1f, 1f, 1f, latSegs = 22, lonSegs = 30, topTaper = 0.72f, flatBottom = 0.08f
    )
    private val flatPaw = MeshBuilder3D.ellipsoid(
        1f, 1f, 1f, latSegs = 16, lonSegs = 22, topTaper = 0.90f, flatBottom = 0.25f
    )
    private val capsuleLimb = MeshBuilder3D.capsule(0.32f, 0.55f)
    private val corgiEarMesh = MeshBuilder3D.taperedEar(0.24f, 0.14f, 0.54f, bendZ = 0.04f)
    private val penguinEggMesh = MeshBuilder3D.penguinEggBody(
        rx = 0.40f, height = 0.94f, rz = 0.36f, neckYNorm = 0.62f, neckGrooveDepth = 0.032f
    )
    private val beakMesh = MeshBuilder3D.penguinBeak(0.14f, 0.11f, 0.18f)
    private val webbedFootMesh = MeshBuilder3D.webbedFoot(0.135f, 0.048f, 0.175f)
    private val frillMesh = MeshBuilder3D.iguanaFrill(0.28f, 0.36f, 0.075f)
    private val smileWMesh = MeshBuilder3D.smileArc(
        halfWidth = 0.125f, dropHeight = 0.042f, tubeRadius = 0.013f, wShape = true
    )
    private val smileUMesh = MeshBuilder3D.smileArc(
        halfWidth = 0.08f, dropHeight = 0.032f, tubeRadius = 0.010f, wShape = false
    )
    private val yCleftMesh = MeshBuilder3D.yCleft(
        halfWidth = 0.048f, stemHeight = 0.038f, tubeRadius = 0.008f
    )
    private val starSparkleMesh = MeshBuilder3D.fourPointStar(
        outerRadius = 0.024f, innerRadius = 0.0085f, thickness = 0.007f
    )
    private val torusRing = MeshBuilder3D.torus(0.66f, 0.036f)
    private val shadowDisc = MeshBuilder3D.unitXZQuad()

    // Matrix stack scratchpads (render-thread only)
    private val viewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val rootMatrix = FloatArray(16)
    private val headMatrix = FloatArray(16)
    private val partMatrix = FloatArray(16)
    private val subMatrix = FloatArray(16)
    private val pivotMatrix = FloatArray(16)
    private val invMatrix = FloatArray(16)
    private val normalMat3 = FloatArray(9)

    private var aspectRatio: Float = 1f

    fun updateViewport(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        aspectRatio = width.toFloat() / height.toFloat()
        GLES20.glViewport(0, 0, width, height)
        Matrix.perspectiveM(projMatrix, 0, 36f, aspectRatio, 0.5f, 20f)
        Matrix.setLookAtM(
            viewMatrix, 0,
            0f, 0.34f, 3.25f,
            0f, 0.04f, 0f,
            0f, 1f, 0f
        )
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)
    }

    fun render(style: BubbleStyle, anim: Mascot3DAnimState) {
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val hopOffset = computeHopOffset(anim)
        val shakeX = if (anim.errorWeight > 0.02f) {
            anim.errorWeight * sin(anim.errorAnimSec * 28f) * exp(-anim.errorAnimSec * 3.5f) * 0.14f
        } else 0f

        // 1. Soft grounded shadow + reactive aura disc beneath mascot (synced with shakeX)
        drawGroundShadowAndAura(style, anim, hopOffset, shakeX)

        // 2. 3D Mascot or 3D Siri Orb
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)

        Matrix.setIdentityM(rootMatrix, 0)
        val walkBob = anim.walkSpeedNorm * abs(sin(anim.walkPhase)) * 0.052f
        val idleBreath = sin(anim.timeSec * 2.4f) * 0.012f
        val squash = anim.pressWeight * 0.12f
        val happySpin = if (anim.happyTime > 0f) {
            val p = 1f - (anim.happyTime / HAPPY_DURATION_SEC)
            sin(p * PI.toFloat()) * 16f
        } else 0f

        Matrix.translateM(rootMatrix, 0, shakeX, -0.47f + hopOffset + walkBob + idleBreath, 0f)
        Matrix.rotateM(rootMatrix, 0, anim.currentYawDeg + happySpin, 0f, 1f, 0f)

        val walkRoll = if (style == BubbleStyle.PENGUIN) {
            anim.walkSpeedNorm * sin(anim.walkPhase) * 8.0f
        } else {
            anim.walkSpeedNorm * sin(anim.walkPhase) * 3.0f
        }
        val thinkTilt = anim.thinkWeight * sin(anim.timeSec * 2.2f) * 7f
        Matrix.rotateM(rootMatrix, 0, walkRoll + thinkTilt, 0f, 0f, 1f)
        Matrix.scaleM(
            rootMatrix, 0,
            1f + squash * 0.55f,
            1f - squash * 0.65f,
            1f + squash * 0.55f
        )

        when (style) {
            BubbleStyle.CORGI -> drawCorgi(anim)
            BubbleStyle.PENGUIN -> drawPenguin(anim)
            BubbleStyle.RABBIT -> drawRabbit(anim)
            BubbleStyle.IGUANA -> drawIguana(anim)
            BubbleStyle.SIRI_ORB -> drawSiriOrb(anim)
        }

        // 3. Thinking orbiting spheres above head
        if (anim.thinkWeight > 0.05f) {
            drawThinkingDots(anim, style)
        }

        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    }

    private fun computeHopOffset(anim: Mascot3DAnimState): Float {
        val happyHop = if (anim.happyTime > 0f) {
            val p = 1f - (anim.happyTime / HAPPY_DURATION_SEC)
            sin(p * PI.toFloat()) * 0.20f
        } else 0f
        val listenBounce = anim.listenWeight * anim.audioLevel * 0.085f
        val speakHop = anim.speakWeight * abs(sin(anim.timeSec * 7.2f)) * 0.045f
        return happyHop + listenBounce + speakHop
    }

    private fun drawGroundShadowAndAura(
        style: BubbleStyle,
        anim: Mascot3DAnimState,
        hopOffset: Float,
        shakeX: Float
    ) {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(shaders.discProgram)

        val shadowScale = (0.50f - hopOffset * 0.35f).coerceIn(0.28f, 0.56f)
        Matrix.setIdentityM(partMatrix, 0)
        Matrix.translateM(partMatrix, 0, shakeX, -0.50f, 0f)
        Matrix.scaleM(partMatrix, 0, shadowScale, 1f, shadowScale * 0.72f)
        Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, partMatrix, 0)
        GLES20.glUniformMatrix4fv(shaders.discMvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniform4f(shaders.discColorLoc, 0.06f, 0.09f, 0.16f, 0.30f)
        GLES20.glUniform1f(shaders.discRingModeLoc, 0f)
        GLES20.glUniform1f(shaders.discTimeLoc, anim.timeSec)
        shadowDisc.draw(shaders.discPosLoc, -1)

        val auraEnergy = max(
            anim.listenWeight * (0.45f + anim.audioLevel * 0.55f),
            anim.speakWeight * 0.65f
        )
        if (auraEnergy > 0.04f || anim.confirmWeight > 0.04f || anim.errorWeight > 0.04f) {
            val ringScale = if (style == BubbleStyle.SIRI_ORB) 0.85f else 0.76f + anim.audioLevel * 0.16f
            Matrix.setIdentityM(partMatrix, 0)
            Matrix.translateM(partMatrix, 0, shakeX, -0.49f, 0f)
            Matrix.scaleM(partMatrix, 0, ringScale, 1f, ringScale * 0.78f)
            Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, partMatrix, 0)
            GLES20.glUniformMatrix4fv(shaders.discMvpLoc, 1, false, mvpMatrix, 0)
            val alpha = max(auraEnergy, max(anim.confirmWeight * 0.7f, anim.errorWeight * 0.7f)) * 0.65f
            GLES20.glUniform4f(shaders.discColorLoc, anim.accentR, anim.accentG, anim.accentB, alpha)
            GLES20.glUniform1f(shaders.discRingModeLoc, 1f)
            GLES20.glUniform1f(shaders.discTimeLoc, anim.timeSec)
            shadowDisc.draw(shaders.discPosLoc, -1)
        }

        GLES20.glDepthMask(true)
    }

    // -------------------------------------------------------------------------
    // CORGI (matching figma/corgi.png)
    // -------------------------------------------------------------------------
    private fun drawCorgi(anim: Mascot3DAnimState) {
        val orange = floatArrayOf(0.95f, 0.62f, 0.25f)
        val cream = floatArrayOf(0.99f, 0.95f, 0.88f)
        val pink = floatArrayOf(0.98f, 0.65f, 0.72f)
        val blush = floatArrayOf(0.98f, 0.64f, 0.70f)
        val rim = floatArrayOf(1.0f, 0.85f, 0.64f)
        val darkBrown = floatArrayOf(0.24f, 0.14f, 0.10f)
        val legSwing = anim.walkSpeedNorm * sin(anim.walkPhase) * 28f

        // Plump loaf body + broad cream chest bib
        drawPart(
            sphere, rootMatrix, 0f, 0.21f, -0.04f, 0f, 0f, 0f,
            0.38f, 0.25f, 0.42f, orange, rim, fresnel = 0.34f, fur = 0.70f, contour = 0.50f
        )
        drawPart(
            sphere, rootMatrix, 0f, 0.22f, 0.21f, 14f, 0f, 0f,
            0.31f, 0.21f, 0.22f, cream, rim, fresnel = 0.28f, fur = 0.68f, contour = 0.60f
        )

        // Stubby white bobtail pivoted at rump root so wag swings cleanly side-to-side
        val tailWag = sin(anim.timeSec * (4.5f + anim.walkSpeedNorm * 6f) + anim.happyTime * 10f) * 22f
        Matrix.setIdentityM(pivotMatrix, 0)
        Matrix.multiplyMM(pivotMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(pivotMatrix, 0, 0f, 0.28f, -0.39f)
        Matrix.rotateM(pivotMatrix, 0, tailWag, 0f, 1f, 0f)
        Matrix.rotateM(pivotMatrix, 0, 22f, 1f, 0f, 0f)
        drawPart(
            sphere, pivotMatrix, 0f, 0.03f, -0.07f, 0f, 0f, 0f,
            0.10f, 0.10f, 0.11f, cream, rim, fresnel = 0.34f, fur = 0.70f, contour = 0.60f
        )

        // 4 short legs (diagonal trot gait, orange stub stops cleanly above cream paw)
        drawCorgiLeg(-0.20f, 0.18f, legSwing, isFront = true, orange, cream, pink, darkBrown, rim)
        drawCorgiLeg(0.20f, 0.18f, -legSwing, isFront = true, orange, cream, pink, darkBrown, rim)
        drawCorgiLeg(-0.22f, -0.20f, -legSwing, isFront = false, orange, cream, pink, darkBrown, rim)
        drawCorgiLeg(0.22f, -0.20f, legSwing, isFront = false, orange, cream, pink, darkBrown, rim)

        // Head nestled snugly on chest bib
        Matrix.setIdentityM(headMatrix, 0)
        Matrix.multiplyMM(headMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(headMatrix, 0, 0f, 0.56f, 0.13f)
        val headNod = sin(anim.timeSec * 2.2f) * 2.2f +
            anim.speakWeight * sin(anim.timeSec * 12f) * 3.8f -
            anim.listenWeight * 3.5f
        Matrix.rotateM(headMatrix, 0, headNod, 1f, 0f, 0f)

        // Main round orange head
        drawPart(
            sphere, headMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            0.42f, 0.35f, 0.36f, orange, rim, fresnel = 0.36f, fur = 0.72f, contour = 0.45f
        )
        // Wide curving cream lower cheeks
        drawPart(
            sphere, headMatrix, -0.155f, -0.10f, 0.135f, 0f, -18f, 0f,
            0.255f, 0.180f, 0.240f, cream, rim, fresnel = 0.26f, fur = 0.68f, contour = 0.62f
        )
        drawPart(
            sphere, headMatrix, 0.155f, -0.10f, 0.135f, 0f, 18f, 0f,
            0.255f, 0.180f, 0.240f, cream, rim, fresnel = 0.26f, fur = 0.68f, contour = 0.62f
        )
        // Soft pink cheek blush flush on cream cheeks
        drawPart(
            sphere, headMatrix, -0.250f, -0.095f, 0.322f, 6f, -32f, 0f,
            0.072f, 0.050f, 0.022f, blush, rim, fresnel = 0.12f, fur = 0.45f, contour = 0.10f
        )
        drawPart(
            sphere, headMatrix, 0.250f, -0.095f, 0.322f, 6f, 32f, 0f,
            0.072f, 0.050f, 0.022f, blush, rim, fresnel = 0.12f, fur = 0.45f, contour = 0.10f
        )

        // Split :3 cream upper muzzle pads + chin
        drawPart(
            sphere, headMatrix, -0.054f, -0.098f, 0.342f, 0f, -8f, 0f,
            0.088f, 0.068f, 0.078f, cream, rim, fresnel = 0.24f, fur = 0.60f, contour = 0.55f
        )
        drawPart(
            sphere, headMatrix, 0.054f, -0.098f, 0.342f, 0f, 8f, 0f,
            0.088f, 0.068f, 0.078f, cream, rim, fresnel = 0.24f, fur = 0.60f, contour = 0.55f
        )
        drawPart(
            sphere, headMatrix, 0f, -0.16f, 0.31f, 0f, 0f, 0f,
            0.12f, 0.07f, 0.09f, cream, rim, fresnel = 0.22f, fur = 0.60f, contour = 0.55f
        )

        // Flush tapered white blaze hugging forehead curvature
        drawPart(
            sphere, headMatrix, 0f, 0.095f, 0.285f, -28f, 0f, 0f,
            0.068f, 0.155f, 0.052f, cream, rim, fresnel = 0.18f, fur = 0.60f, contour = 0.30f
        )
        // Cream eyebrow dots sitting flush on forehead
        drawPart(
            sphere, headMatrix, -0.145f, 0.145f, 0.305f, -18f, -18f, 0f,
            0.044f, 0.032f, 0.022f, cream, rim, fresnel = 0.15f, fur = 0.55f, contour = 0.25f
        )
        drawPart(
            sphere, headMatrix, 0.145f, 0.145f, 0.305f, -18f, 18f, 0f,
            0.044f, 0.032f, 0.022f, cream, rim, fresnel = 0.15f, fur = 0.55f, contour = 0.25f
        )

        // Glossy black nose
        drawPart(
            sphere, headMatrix, 0f, -0.052f, 0.415f, 0f, 0f, 0f,
            0.062f, 0.044f, 0.048f, floatArrayOf(0.08f, 0.08f, 0.10f), rim,
            spec = 0.85f, shininess = 56f, fresnel = 0.25f, fur = 0f, contour = 0.2f
        )

        // Dark mouth cavity behind happy pink tongue
        drawPart(
            sphere, headMatrix, 0f, -0.145f, 0.375f, 0f, 0f, 0f,
            0.062f, 0.042f, 0.032f, floatArrayOf(0.22f, 0.08f, 0.10f), rim,
            spec = 0.10f, fur = 0f, contour = 0.1f
        )
        val tongueScale = 1f + anim.speakWeight * (0.28f * abs(sin(anim.timeSec * 14f))) +
            (if (anim.happyTime > 0f) 0.20f else 0f)
        drawPart(
            sphere, headMatrix, 0f, -0.165f, 0.395f, 26f, 0f, 0f,
            0.046f, 0.066f * tongueScale, 0.028f, floatArrayOf(0.98f, 0.40f, 0.48f), rim,
            spec = 0.35f, shininess = 24f, fur = 0f, contour = 0.35f
        )

        // Glossy dark eyes + skin-matched blink lids
        drawEyePair(
            parent = headMatrix,
            eyeX = 0.175f,
            eyeY = 0.015f,
            eyeZ = 0.308f,
            eyeRx = 0.062f,
            eyeRy = 0.068f,
            eyeRz = 0.056f,
            blink = anim.blinkAmount,
            eyeColor = floatArrayOf(0.04f, 0.04f, 0.06f),
            lidColor = orange
        )

        // Pointed rounded ears with non-clipping pink inner ear + orange tragus fold tuft
        val earPerk = anim.listenWeight * 6f + anim.walkSpeedNorm * sin(anim.walkPhase * 2f) * 3f
        drawCorgiEar(-0.24f, 0.20f, 24f + earPerk, sideSign = -1f, orange, pink, rim)
        drawCorgiEar(0.24f, 0.20f, -(24f + earPerk), sideSign = 1f, orange, pink, rim)
    }

    private fun drawCorgiLeg(
        x: Float,
        z: Float,
        swingDeg: Float,
        isFront: Boolean,
        orange: FloatArray,
        cream: FloatArray,
        pink: FloatArray,
        darkCrease: FloatArray,
        rim: FloatArray
    ) {
        Matrix.setIdentityM(pivotMatrix, 0)
        Matrix.multiplyMM(pivotMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(pivotMatrix, 0, x, 0.14f, z)
        Matrix.rotateM(pivotMatrix, 0, swingDeg, 1f, 0f, 0f)

        // Upper orange stub stops cleanly above the cream paw
        drawPart(
            capsuleLimb, pivotMatrix, 0f, -0.01f, 0f, 0f, 0f, 0f,
            0.25f, 0.09f, 0.25f, orange, rim, fresnel = 0.30f, fur = 0.65f, contour = 0.50f
        )
        // Plump cream paw resting cleanly on floor
        drawPart(
            flatPaw, pivotMatrix, 0f, -0.092f, 0.035f, 0f, 0f, 0f,
            0.115f, 0.068f, 0.135f, cream, rim, fresnel = 0.24f, fur = 0.60f, contour = 0.65f
        )
        // Two subtle toe creases on front paws + subtle pink pad hint on rear outer paw
        if (isFront) {
            for (tx in floatArrayOf(-0.038f, 0.038f)) {
                drawPart(
                    sphere, pivotMatrix, tx, -0.108f, 0.148f, 15f, 0f, 0f,
                    0.008f, 0.024f, 0.012f, darkCrease, rim, fur = 0f, contour = 0f
                )
            }
        } else {
            drawPart(
                sphere, pivotMatrix, 0f, -0.132f, 0.065f, 0f, 0f, 0f,
                0.048f, 0.018f, 0.045f, pink, rim, fur = 0.2f, contour = 0.2f
            )
        }
    }

    private fun drawCorgiEar(
        x: Float,
        y: Float,
        tiltZ: Float,
        sideSign: Float,
        orange: FloatArray,
        pink: FloatArray,
        rim: FloatArray
    ) {
        Matrix.setIdentityM(pivotMatrix, 0)
        Matrix.multiplyMM(pivotMatrix, 0, headMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(pivotMatrix, 0, x, y, -0.02f)
        Matrix.rotateM(pivotMatrix, 0, tiltZ, 0f, 0f, 1f)

        drawPart(
            corgiEarMesh, pivotMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            0.90f, 0.84f, 0.80f, orange, rim, fresnel = 0.35f, fur = 0.68f, contour = 0.50f
        )
        // Positioned clearly proud of outer ear's front surface (0.072 + 0.14*0.35 = 0.121 > 0.112)
        drawPart(
            corgiEarMesh, pivotMatrix, 0f, 0.045f, 0.072f, 0f, 0f, 0f,
            0.58f, 0.64f, 0.35f, pink, rim, fresnel = 0.20f, fur = 0.45f, contour = 0.35f
        )
        // Subtle orange ear-base fold tucked inside lower inner rim (not protruding onto forehead)
        drawPart(
            sphere, pivotMatrix, -sideSign * 0.075f, 0.055f, 0.068f, 0f, 0f, -sideSign * 18f,
            0.042f, 0.048f, 0.032f, orange, rim, fresnel = 0.25f, fur = 0.60f, contour = 0.40f
        )
    }

    // -------------------------------------------------------------------------
    // PENGUIN (matching figma/penguin.png)
    // -------------------------------------------------------------------------
    private fun drawPenguin(anim: Mascot3DAnimState) {
        val cream = floatArrayOf(0.99f, 0.96f, 0.92f)
        val coolRim = floatArrayOf(0.70f, 0.83f, 0.99f)
        val orange = floatArrayOf(0.99f, 0.56f, 0.10f)
        val blush = floatArrayOf(0.99f, 0.66f, 0.74f)
        val navyEye = floatArrayOf(0.04f, 0.09f, 0.24f)

        // Seamless egg/capsule body with subtle neck crease & vertical front seam
        drawPart(
            penguinEggMesh, rootMatrix, 0f, 0.042f, 0f, 0f, 0f, 0f,
            1f, 1f, 1f, cream, coolRim,
            spec = 0.14f, shininess = 22f, fresnel = 0.32f, fur = 0f, contour = 0.65f
        )

        // Soft rosy cheeks flush on face
        drawPart(
            sphere, rootMatrix, -0.225f, 0.625f, 0.252f, 0f, -28f, 0f,
            0.068f, 0.048f, 0.022f, blush, coolRim, fresnel = 0.12f, fur = 0.15f, contour = 0.12f
        )
        drawPart(
            sphere, rootMatrix, 0.225f, 0.625f, 0.252f, 0f, 28f, 0f,
            0.068f, 0.048f, 0.022f, blush, coolRim, fresnel = 0.12f, fur = 0.15f, contour = 0.12f
        )

        // Glossy deep-navy eyes protruding cleanly on front face
        drawEyePair(
            parent = rootMatrix,
            eyeX = 0.150f,
            eyeY = 0.720f,
            eyeZ = 0.262f,
            eyeRx = 0.056f,
            eyeRy = 0.058f,
            eyeRz = 0.048f,
            blink = anim.blinkAmount,
            eyeColor = navyEye,
            lidColor = cream,
            highlightTopRight = true
        )

        // Glossy diamond orange beak
        val beakOpen = anim.speakWeight * abs(sin(anim.timeSec * 14f)) * 18f
        drawPart(
            beakMesh, rootMatrix, 0f, 0.655f, 0.285f, -beakOpen * 0.35f, 0f, 0f,
            0.76f, 0.72f, 0.78f, orange, coolRim,
            spec = 0.55f, shininess = 36f, fresnel = 0.22f, fur = 0f, contour = 0.35f
        )
        if (beakOpen > 1f) {
            drawPart(
                beakMesh, rootMatrix, 0f, 0.630f, 0.280f, 10f + beakOpen, 0f, 180f,
                0.62f, 0.48f, 0.64f, orange, coolRim,
                spec = 0.40f, shininess = 28f, fur = 0f, contour = 0.35f
            )
        }

        // Smooth flippers tucked snugly along lower sides
        val flap = anim.walkSpeedNorm * sin(anim.walkPhase) * 18f +
            anim.listenWeight * 12f +
            anim.speakWeight * sin(anim.timeSec * 10f) * 14f
        drawPart(
            capsuleLimb, rootMatrix, -0.355f, 0.34f, 0.015f, flap, 0f, 14f,
            0.16f, 0.24f, 0.28f, cream, coolRim,
            spec = 0.14f, shininess = 22f, fresnel = 0.28f, fur = 0f, contour = 0.52f
        )
        drawPart(
            capsuleLimb, rootMatrix, 0.355f, 0.34f, 0.015f, -flap, 0f, -14f,
            0.16f, 0.24f, 0.28f, cream, coolRim,
            spec = 0.14f, shininess = 22f, fresnel = 0.28f, fur = 0f, contour = 0.52f
        )

        // Two 3-toed webbed orange feet peeking forward at bottom
        val leftStep = anim.walkSpeedNorm * sin(anim.walkPhase)
        val rightStep = -leftStep
        drawPenguinFoot(-0.145f, leftStep, orange, coolRim)
        drawPenguinFoot(0.145f, rightStep, orange, coolRim)
    }

    private fun drawPenguinFoot(x: Float, step: Float, orange: FloatArray, rim: FloatArray) {
        val lift = max(0f, step) * 0.055f
        val fwd = step * 0.075f
        drawPart(
            webbedFootMesh, rootMatrix, x, 0.004f + lift, 0.055f + fwd, -step * 16f, 0f, 0f,
            0.85f, 0.85f, 0.85f, orange, rim,
            spec = 0.38f, shininess = 26f, fresnel = 0.22f, fur = 0f, contour = 0.40f
        )
    }

    // -------------------------------------------------------------------------
    // RABBIT (matching figma/rabbit.png)
    // -------------------------------------------------------------------------
    private fun drawRabbit(anim: Mascot3DAnimState) {
        val ivory = floatArrayOf(0.98f, 0.94f, 0.88f)
        val pink = floatArrayOf(0.97f, 0.76f, 0.80f)
        val rim = floatArrayOf(1.0f, 0.90f, 0.92f)
        val darkEye = floatArrayOf(0.04f, 0.04f, 0.06f)
        val mouthTaupe = floatArrayOf(0.56f, 0.40f, 0.40f)

        // Upright chubby plush torso positioned cleanly above paws + pom-pom tail
        drawPart(
            pearBody, rootMatrix, 0f, 0.34f, 0f, 0f, 0f, 0f,
            0.30f, 0.28f, 0.28f, ivory, rim, fresnel = 0.38f, fur = 0.78f, contour = 0.65f
        )
        drawPart(
            sphere, rootMatrix, 0f, 0.19f, -0.27f, 0f, 0f, 0f,
            0.10f, 0.10f, 0.10f, ivory, rim, fresnel = 0.40f, fur = 0.80f, contour = 0.60f
        )

        // Short plush arms hanging closely down along sides (forward enough to be clearly visible)
        val armSwing = anim.walkSpeedNorm * sin(anim.walkPhase) * 26f
        drawPart(
            capsuleLimb, rootMatrix, -0.245f, 0.335f, 0.085f, armSwing, 0f, 12f,
            0.18f, 0.21f, 0.18f, ivory, rim, fresnel = 0.34f, fur = 0.75f, contour = 0.45f
        )
        drawPart(
            capsuleLimb, rootMatrix, 0.245f, 0.335f, 0.085f, -armSwing, 0f, -12f,
            0.18f, 0.21f, 0.18f, ivory, rim, fresnel = 0.34f, fur = 0.75f, contour = 0.45f
        )

        // Stubby rounded feet close together at bottom + toe creases
        val stepL = anim.walkSpeedNorm * sin(anim.walkPhase)
        val stepR = -stepL
        drawRabbitFoot(-0.125f, stepL, ivory, mouthTaupe, rim)
        drawRabbitFoot(0.125f, stepR, ivory, mouthTaupe, rim)

        // Head group
        Matrix.setIdentityM(headMatrix, 0)
        Matrix.multiplyMM(headMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(headMatrix, 0, 0f, 0.71f, 0.02f)
        val headNod = sin(anim.timeSec * 2.5f) * 2.8f + anim.speakWeight * sin(anim.timeSec * 12f) * 4.5f
        Matrix.rotateM(headMatrix, 0, headNod, 1f, 0f, 0f)

        drawPart(
            sphere, headMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            0.36f, 0.33f, 0.34f, ivory, rim, fresnel = 0.38f, fur = 0.78f, contour = 0.58f
        )
        // Prominent chubby lower cheek cushions (softly blended into head)
        drawPart(
            sphere, headMatrix, -0.135f, -0.085f, 0.140f, 0f, -12f, 0f,
            0.190f, 0.142f, 0.190f, ivory, rim, fresnel = 0.30f, fur = 0.78f, contour = 0.35f
        )
        drawPart(
            sphere, headMatrix, 0.135f, -0.085f, 0.140f, 0f, 12f, 0f,
            0.190f, 0.142f, 0.190f, ivory, rim, fresnel = 0.30f, fur = 0.78f, contour = 0.35f
        )

        // Small pink nose + always-visible inverted-Y mouth cleft
        drawPart(
            sphere, headMatrix, 0f, -0.045f, 0.345f, 0f, 0f, 0f,
            0.042f, 0.030f, 0.032f, pink, rim,
            spec = 0.32f, shininess = 22f, fresnel = 0.2f, fur = 0.2f, contour = 0.35f
        )
        drawPart(
            yCleftMesh, headMatrix, 0f, -0.062f, 0.346f, 0f, 0f, 0f,
            0.85f, 0.85f, 0.85f, mouthTaupe, rim, fur = 0f, contour = 0.2f
        )
        if (anim.speakWeight > 0.08f) {
            val open = anim.speakWeight * abs(sin(anim.timeSec * 14f)) * 0.040f
            drawPart(
                sphere, headMatrix, 0f, -0.125f, 0.335f, 0f, 0f, 0f,
                0.040f, 0.022f + open, 0.026f, floatArrayOf(0.95f, 0.52f, 0.62f), rim,
                fur = 0f, contour = 0.2f
            )
        }

        // Tall glossy dark eyes
        drawEyePair(
            parent = headMatrix,
            eyeX = 0.155f,
            eyeY = 0.020f,
            eyeZ = 0.295f,
            eyeRx = 0.050f,
            eyeRy = 0.060f,
            eyeRz = 0.046f,
            blink = anim.blinkAmount,
            eyeColor = darkEye,
            lidColor = ivory
        )

        // Long floppy lop ears hanging smoothly from sides of head dome
        val earSwing = anim.walkSpeedNorm * sin(anim.walkPhase) * 10f + anim.listenWeight * 14f
        drawFloppyRabbitEar(-0.265f, 0.145f, 166f - earSwing, sideSign = -1f, ivory, pink, rim)
        drawFloppyRabbitEar(0.265f, 0.145f, -(166f - earSwing), sideSign = 1f, ivory, pink, rim)
    }

    private fun drawRabbitFoot(
        x: Float,
        step: Float,
        ivory: FloatArray,
        creaseColor: FloatArray,
        rim: FloatArray
    ) {
        val lift = max(0f, step) * 0.065f
        val fwd = step * 0.085f
        val py = 0.045f + lift
        val pz = 0.05f + fwd
        drawPart(
            flatPaw, rootMatrix, x, py, pz, -step * 18f, 0f, 0f,
            0.105f, 0.065f, 0.145f, ivory, rim, fresnel = 0.30f, fur = 0.72f, contour = 0.65f
        )
        for (tx in floatArrayOf(-0.032f, 0.032f)) {
            drawPart(
                sphere, rootMatrix, x + tx, py - 0.012f, pz + 0.130f, 15f - step * 18f, 0f, 0f,
                0.007f, 0.022f, 0.012f, creaseColor, rim, fur = 0f, contour = 0f
            )
        }
    }

    private fun drawFloppyRabbitEar(
        x: Float,
        y: Float,
        droopDeg: Float,
        sideSign: Float,
        ivory: FloatArray,
        pink: FloatArray,
        rim: FloatArray
    ) {
        Matrix.setIdentityM(pivotMatrix, 0)
        Matrix.multiplyMM(pivotMatrix, 0, headMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(pivotMatrix, 0, x, y, 0.005f)
        // Rotate around ear root so ear drops cleanly down-outward with no flat upper edge
        Matrix.rotateM(pivotMatrix, 0, droopDeg - sideSign * 180f, 0f, 0f, 1f)
        Matrix.rotateM(pivotMatrix, 0, sideSign * 22f, 0f, 1f, 0f)

        // Smooth rounded plush lop paddle (tapered softly at upper root, plump & rounded at lower tip)
        drawPart(
            pearBody, pivotMatrix, 0f, -0.26f, 0f, 0f, 0f, 0f,
            0.155f, 0.34f, 0.085f, ivory, rim, fresnel = 0.36f, fur = 0.75f, contour = 0.45f
        )
        drawPart(
            pearBody, pivotMatrix, 0f, -0.29f, 0.045f, 0f, 0f, 0f,
            0.105f, 0.27f, 0.048f, pink, rim, fresnel = 0.20f, fur = 0.55f, contour = 0.25f
        )
    }

    // -------------------------------------------------------------------------
    // IGUANA / AXOLOTL PLUSH (matching figma/iguana.png)
    // -------------------------------------------------------------------------
    private fun drawIguana(anim: Mascot3DAnimState) {
        val pastelPink = floatArrayOf(0.99f, 0.83f, 0.86f)
        val magenta = floatArrayOf(0.92f, 0.02f, 0.42f)
        val blush = floatArrayOf(0.94f, 0.48f, 0.67f)
        val rim = floatArrayOf(1.0f, 0.78f, 0.86f)
        val darkEye = floatArrayOf(0.04f, 0.04f, 0.05f)
        val mouthInk = floatArrayOf(0.11f, 0.08f, 0.10f)

        // Compact pear torso (noticeably smaller than wide head, matching figma/iguana.png)
        drawPart(
            pearBody, rootMatrix, 0f, 0.23f, 0f, 0f, 0f, 0f,
            0.27f, 0.25f, 0.25f, pastelPink, rim, fresnel = 0.34f, fur = 0.42f, contour = 0.65f
        )
        // Closed-tip rounded tail behind
        val tailWag = sin(anim.timeSec * 3.5f) * 16f
        drawPart(
            corgiEarMesh, rootMatrix, 0f, 0.12f, -0.22f, -76f, tailWag, 0f,
            0.48f, 0.42f, 0.48f, pastelPink, rim, fresnel = 0.30f, fur = 0.40f, contour = 0.55f
        )

        // Short stubby arms angled down-and-out from shoulders (matching figma/iguana.png)
        val swing = anim.walkSpeedNorm * sin(anim.walkPhase) * 24f
        drawPart(
            capsuleLimb, rootMatrix, -0.255f, 0.31f, 0.045f, swing, 0f, -46f,
            0.17f, 0.17f, 0.17f, pastelPink, rim, fresnel = 0.30f, fur = 0.40f, contour = 0.45f
        )
        drawPart(
            capsuleLimb, rootMatrix, 0.255f, 0.31f, 0.045f, -swing, 0f, 46f,
            0.17f, 0.17f, 0.17f, pastelPink, rim, fresnel = 0.30f, fur = 0.40f, contour = 0.45f
        )

        // Tiny stubby bottom nub feet barely peeking beneath pear body
        val stepL = anim.walkSpeedNorm * sin(anim.walkPhase)
        val stepR = -stepL
        drawPart(
            flatPaw, rootMatrix, -0.13f, 0.030f + max(0f, stepL) * 0.05f, 0.035f + stepL * 0.07f,
            -stepL * 16f, 0f, 0f, 0.075f, 0.045f, 0.085f, pastelPink, rim,
            fresnel = 0.25f, fur = 0.40f, contour = 0.60f
        )
        drawPart(
            flatPaw, rootMatrix, 0.13f, 0.030f + max(0f, stepR) * 0.05f, 0.035f + stepR * 0.07f,
            -stepR * 16f, 0f, 0f, 0.075f, 0.045f, 0.085f, pastelPink, rim,
            fresnel = 0.25f, fur = 0.40f, contour = 0.60f
        )

        // Extra-wide chubby oblate pastel-pink head
        Matrix.setIdentityM(headMatrix, 0)
        Matrix.multiplyMM(headMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(headMatrix, 0, 0f, 0.63f, 0.03f)
        val headBob = sin(anim.timeSec * 2.1f) * 2.2f + anim.speakWeight * sin(anim.timeSec * 12f) * 4f
        Matrix.rotateM(headMatrix, 0, headBob, 1f, 0f, 0f)

        drawPart(
            sphere, headMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            0.45f, 0.35f, 0.34f, pastelPink, rim, fresnel = 0.35f, fur = 0.42f, contour = 0.58f
        )

        // 3-lobed vivid magenta gill frills on left & right sides
        val frillFan = sin(anim.timeSec * 3.2f) * 6f + anim.listenWeight * 10f
        drawPart(
            frillMesh, headMatrix, 0.40f, -0.015f, -0.02f, 0f, -8f + frillFan, 0f,
            0.86f, 0.86f, 0.86f, magenta, rim, fresnel = 0.28f, fur = 0.25f, contour = 0.45f
        )
        drawPart(
            frillMesh, headMatrix, -0.40f, -0.015f, -0.02f, 0f, 188f - frillFan, 0f,
            0.86f, 0.86f, 0.86f, magenta, rim, fresnel = 0.28f, fur = 0.25f, contour = 0.45f
        )

        // Distinct rose-pink embroidered oval cheek blush spots directly under eyes
        drawPart(
            sphere, headMatrix, -0.220f, -0.095f, 0.278f, 16f, -28f, 0f,
            0.056f, 0.036f, 0.015f, blush, rim, fresnel = 0.10f, fur = 0.20f, contour = 0.25f
        )
        drawPart(
            sphere, headMatrix, 0.220f, -0.095f, 0.278f, 16f, 28f, 0f,
            0.056f, 0.036f, 0.015f, blush, rim, fresnel = 0.10f, fur = 0.20f, contour = 0.25f
        )

        // Iconic ω (:3) smile proudly centered between the eyes
        drawPart(
            smileWMesh, headMatrix, 0f, 0.022f, 0.340f, -4f, 0f, 0f,
            0.94f, 0.94f, 0.94f, mouthInk, rim, fur = 0f, contour = 0.15f
        )
        if (anim.speakWeight > 0.08f) {
            val open = anim.speakWeight * abs(sin(anim.timeSec * 13f)) * 0.048f
            drawPart(
                sphere, headMatrix, 0f, -0.045f, 0.336f, 0f, 0f, 0f,
                0.042f, 0.020f + open, 0.022f, floatArrayOf(0.95f, 0.42f, 0.58f), rim,
                fur = 0f, contour = 0.2f
            )
        }

        // Big vertically-oval axolotl eyes with grey upper oval + 4-point star sparkle
        drawIguanaStarEyes(headMatrix, anim.blinkAmount, darkEye, pastelPink)
    }

    private fun drawIguanaStarEyes(
        parent: FloatArray,
        blink: Float,
        eyeColor: FloatArray,
        lidColor: FloatArray
    ) {
        val lidScaleY = max(0.12f, 1f - blink * 0.88f)
        val white = floatArrayOf(1f, 1f, 1f)
        val softGrey = floatArrayOf(0.76f, 0.78f, 0.83f)
        val eyeX = 0.215f
        val eyeY = 0.00f
        val eyeZ = 0.286f
        val eyeRx = 0.060f
        val eyeRy = 0.078f
        val eyeRz = 0.044f

        for (sign in intArrayOf(-1, 1)) {
            val x = sign * eyeX
            val yaw = sign * 24f
            Matrix.setIdentityM(pivotMatrix, 0)
            Matrix.multiplyMM(pivotMatrix, 0, parent, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
            Matrix.translateM(pivotMatrix, 0, x, eyeY, eyeZ)
            Matrix.rotateM(pivotMatrix, 0, yaw, 0f, 1f, 0f)

            // Black oval eye
            drawPart(
                sphere, pivotMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
                eyeRx, eyeRy * lidScaleY, eyeRz, eyeColor, white,
                spec = 0.70f, shininess = 48f, fresnel = 0.18f, fur = 0f, contour = 0.15f
            )

            if (blink < 0.55f) {
                // Soft grey/white upper-left oval highlight
                drawPart(
                    sphere, pivotMatrix, -0.015f, 0.022f * lidScaleY, eyeRz * 0.84f, 0f, 0f, 0f,
                    0.021f, 0.027f * lidScaleY, 0.010f, softGrey, white,
                    emissive = floatArrayOf(0.30f, 0.30f, 0.32f), fur = 0f, contour = 0f
                )
                // Crisp 4-point white star sparkle at bottom-right
                drawPart(
                    starSparkleMesh, pivotMatrix, 0.020f, -0.020f * lidScaleY, eyeRz * 0.96f, 0f, 0f, 0f,
                    0.82f, 0.82f * lidScaleY, 0.82f, white, white,
                    emissive = floatArrayOf(0.65f, 0.65f, 0.65f), fur = 0f, contour = 0f
                )
            } else {
                // Curved plush eyelid arch while blinking
                drawPart(
                    smileUMesh, pivotMatrix, 0f, 0.005f, eyeRz * 0.95f, 0f, 0f, 180f,
                    0.65f, 0.55f, 0.75f, lidColor, white, fur = 0.3f, contour = 0.2f
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // SIRI ORB 3D (for SIRI_ORB style in LIVELY mode)
    // -------------------------------------------------------------------------
    private fun drawSiriOrb(anim: Mascot3DAnimState) {
        val hoverY = 0.48f + sin(anim.timeSec * 2.4f) * 0.06f
        val energy = max(
            anim.listenWeight * (0.4f + anim.audioLevel * 0.8f),
            max(anim.speakWeight * 0.7f, anim.thinkWeight * 0.6f)
        )
        val orbScale = 0.46f * (1f + anim.listenWeight * anim.audioLevel * 0.15f + 0.03f * sin(anim.timeSec * 3.1f))

        GLES20.glUseProgram(shaders.orbProgram)
        Matrix.setIdentityM(partMatrix, 0)
        Matrix.multiplyMM(partMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(partMatrix, 0, 0f, hoverY, 0f)
        Matrix.scaleM(partMatrix, 0, orbScale, orbScale, orbScale)
        Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, partMatrix, 0)

        GLES20.glUniformMatrix4fv(shaders.orbMvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(shaders.orbModelLoc, 1, false, partMatrix, 0)
        GLES20.glUniform1f(shaders.orbTimeLoc, anim.timeSec)
        GLES20.glUniform3f(shaders.orbAccentLoc, anim.accentR, anim.accentG, anim.accentB)
        GLES20.glUniform1f(shaders.orbEnergyLoc, energy)
        sphere.draw(shaders.orbPosLoc, shaders.orbNormLoc)

        // Two counter-rotating translucent energy rings (depthWrite = false avoids self-occlusion)
        val ringColor = floatArrayOf(anim.accentR, anim.accentG, anim.accentB)
        val spin = anim.timeSec * (45f + anim.thinkWeight * 120f + anim.listenWeight * 65f)
        drawPart(
            torusRing, rootMatrix, 0f, hoverY, 0f, 28f, spin, 18f,
            0.88f, 0.88f, 0.88f, ringColor, ringColor,
            emissive = floatArrayOf(ringColor[0] * 0.35f, ringColor[1] * 0.35f, ringColor[2] * 0.35f),
            alpha = 0.72f, fur = 0f, contour = 0f, depthWrite = false
        )
        drawPart(
            torusRing, rootMatrix, 0f, hoverY, 0f, -34f, -spin * 0.8f, -24f,
            0.94f, 0.94f, 0.94f, floatArrayOf(0.55f, 0.85f, 1f), ringColor,
            emissive = floatArrayOf(0.18f, 0.35f, 0.5f),
            alpha = 0.55f, fur = 0f, contour = 0f, depthWrite = false
        )
    }

    private fun drawThinkingDots(anim: Mascot3DAnimState, style: BubbleStyle) {
        val baseHeight = if (style == BubbleStyle.SIRI_ORB) 1.02f else 1.08f
        val dotColors = arrayOf(
            floatArrayOf(0.38f, 0.65f, 0.98f),
            floatArrayOf(0.51f, 0.55f, 0.97f),
            floatArrayOf(0.75f, 0.52f, 0.99f)
        )
        for (i in 0 until 3) {
            val angle = anim.timeSec * 3.2f + i * (2f * PI.toFloat() / 3f)
            val dx = cos(angle) * 0.32f
            val dz = sin(angle) * 0.22f
            val dy = baseHeight + sin(anim.timeSec * 5f - i) * 0.045f
            val r = (0.048f + i * 0.007f) * anim.thinkWeight
            drawPart(
                sphere, rootMatrix, dx, dy, dz, 0f, 0f, 0f, r, r, r,
                dotColors[i], dotColors[i],
                emissive = floatArrayOf(dotColors[i][0] * 0.4f, dotColors[i][1] * 0.4f, dotColors[i][2] * 0.4f),
                alpha = anim.thinkWeight, fur = 0f, contour = 0f, depthWrite = false
            )
        }
    }

    private fun drawEyePair(
        parent: FloatArray,
        eyeX: Float,
        eyeY: Float,
        eyeZ: Float,
        eyeRx: Float,
        eyeRy: Float,
        eyeRz: Float,
        blink: Float,
        eyeColor: FloatArray,
        lidColor: FloatArray,
        highlightTopRight: Boolean = false
    ) {
        val lidScaleY = max(0.10f, 1f - blink * 0.90f)
        val white = floatArrayOf(1f, 1f, 1f)
        val hlXSign = if (highlightTopRight) 1f else -1f

        for (sign in intArrayOf(-1, 1)) {
            val x = sign * eyeX
            val yaw = sign * 18f
            Matrix.setIdentityM(pivotMatrix, 0)
            Matrix.multiplyMM(pivotMatrix, 0, parent, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
            Matrix.translateM(pivotMatrix, 0, x, eyeY, eyeZ)
            Matrix.rotateM(pivotMatrix, 0, yaw, 0f, 1f, 0f)

            drawPart(
                sphere, pivotMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
                eyeRx, eyeRy * lidScaleY, eyeRz,
                eyeColor, white, spec = 0.88f, shininess = 64f, fresnel = 0.20f, fur = 0f, contour = 0.15f
            )
            if (blink < 0.55f) {
                drawPart(
                    sphere, pivotMatrix,
                    hlXSign * eyeRx * 0.30f, eyeRy * 0.32f * lidScaleY, eyeRz * 0.82f,
                    0f, 0f, 0f,
                    eyeRx * 0.26f, eyeRx * 0.26f * lidScaleY, eyeRz * 0.18f,
                    white, white, emissive = floatArrayOf(0.58f, 0.58f, 0.58f), fur = 0f, contour = 0f
                )
            } else {
                drawPart(
                    smileUMesh, pivotMatrix, 0f, 0.004f, eyeRz * 0.90f, 0f, 0f, 180f,
                    0.58f, 0.45f, 0.70f, lidColor, white, fur = 0.3f, contour = 0.25f
                )
            }
        }
    }

    private fun drawPart(
        mesh: GpuMesh,
        parent: FloatArray,
        tx: Float,
        ty: Float,
        tz: Float,
        rx: Float,
        ry: Float,
        rz: Float,
        sx: Float,
        sy: Float,
        sz: Float,
        baseColor: FloatArray,
        rimColor: FloatArray,
        emissive: FloatArray = ZERO_VEC3,
        spec: Float = 0.06f,
        shininess: Float = 10f,
        fresnel: Float = 0.28f,
        fur: Float = 0.35f,
        contour: Float = 0.50f,
        alpha: Float = 1f,
        depthWrite: Boolean = true
    ) {
        Matrix.setIdentityM(subMatrix, 0)
        Matrix.translateM(subMatrix, 0, tx, ty, tz)
        if (ry != 0f) Matrix.rotateM(subMatrix, 0, ry, 0f, 1f, 0f)
        if (rx != 0f) Matrix.rotateM(subMatrix, 0, rx, 1f, 0f, 0f)
        if (rz != 0f) Matrix.rotateM(subMatrix, 0, rz, 0f, 0f, 1f)
        Matrix.scaleM(subMatrix, 0, sx, sy, sz)

        Matrix.multiplyMM(partMatrix, 0, parent, 0, subMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, partMatrix, 0)
        computeNormalMatrix3x3(partMatrix, normalMat3)

        if (!depthWrite) {
            GLES20.glDepthMask(false)
        }

        GLES20.glUseProgram(shaders.plushProgram)
        GLES20.glUniformMatrix4fv(shaders.plushMvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(shaders.plushModelLoc, 1, false, partMatrix, 0)
        GLES20.glUniformMatrix3fv(shaders.plushNormalMatLoc, 1, false, normalMat3, 0)
        GLES20.glUniform4f(shaders.plushBaseColorLoc, baseColor[0], baseColor[1], baseColor[2], alpha)
        GLES20.glUniform3f(shaders.plushRimColorLoc, rimColor[0], rimColor[1], rimColor[2])
        GLES20.glUniform3f(shaders.plushEmissiveLoc, emissive[0], emissive[1], emissive[2])
        GLES20.glUniform1f(shaders.plushSpecLoc, spec)
        GLES20.glUniform1f(shaders.plushShininessLoc, shininess)
        GLES20.glUniform1f(shaders.plushFresnelLoc, fresnel)
        GLES20.glUniform1f(shaders.plushFurLoc, fur)
        GLES20.glUniform1f(shaders.plushContourLoc, contour)

        mesh.draw(shaders.plushPosLoc, shaders.plushNormLoc)

        if (!depthWrite) {
            GLES20.glDepthMask(true)
        }
    }

    /**
     * Computes inverse-transpose of the upper-left 3x3 of [modelMatrix4x4] in column-major order
     * so normals on non-uniformly scaled ellipsoids (cheeks, ears, paws) remain perpendicular.
     */
    private fun computeNormalMatrix3x3(modelMatrix4x4: FloatArray, out3x3: FloatArray) {
        if (Matrix.invertM(invMatrix, 0, modelMatrix4x4, 0)) {
            out3x3[0] = invMatrix[0]; out3x3[1] = invMatrix[4]; out3x3[2] = invMatrix[8]
            out3x3[3] = invMatrix[1]; out3x3[4] = invMatrix[5]; out3x3[5] = invMatrix[9]
            out3x3[6] = invMatrix[2]; out3x3[7] = invMatrix[6]; out3x3[8] = invMatrix[10]
        } else {
            out3x3[0] = modelMatrix4x4[0]; out3x3[1] = modelMatrix4x4[1]; out3x3[2] = modelMatrix4x4[2]
            out3x3[3] = modelMatrix4x4[4]; out3x3[4] = modelMatrix4x4[5]; out3x3[5] = modelMatrix4x4[6]
            out3x3[6] = modelMatrix4x4[8]; out3x3[7] = modelMatrix4x4[9]; out3x3[8] = modelMatrix4x4[10]
        }
    }

    fun release() {
        sphere.release()
        pearBody.release()
        flatPaw.release()
        capsuleLimb.release()
        corgiEarMesh.release()
        penguinEggMesh.release()
        beakMesh.release()
        webbedFootMesh.release()
        frillMesh.release()
        smileWMesh.release()
        smileUMesh.release()
        yCleftMesh.release()
        starSparkleMesh.release()
        torusRing.release()
        shadowDisc.release()
        shaders.release()
    }

    companion object {
        const val HAPPY_DURATION_SEC = 0.85f
        private val ZERO_VEC3 = floatArrayOf(0f, 0f, 0f)
    }
}

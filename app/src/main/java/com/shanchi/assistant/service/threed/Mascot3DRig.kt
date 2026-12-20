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
    val headYawDeg: Float = 0f,
    val headPitchDeg: Float = 0f,
    val headRollDeg: Float = 0f,
    val dragTiltDeg: Float = 0f,
    val isDragged: Boolean = false,
    val blinkAmount: Float = 0f,
    val happyTime: Float = 0f,
    val alertTime: Float = 0f,
    val speakEntryTime: Float = 0f,
    val pressWeight: Float = 0f,
    val audioLevel: Float = 0f,
    val speakCadence: Float = 0f,
    val sitWeight: Float = 0f,
    val napWeight: Float = 0f,
    val waveWeight: Float = 0f,
    val listenWeight: Float = 0f,
    val thinkWeight: Float = 0f,
    val speakWeight: Float = 0f,
    val confirmWeight: Float = 0f,
    val errorWeight: Float = 0f,
    val errorAnimSec: Float = 0f,
    val gazeX: Float = 0f,
    val gazeY: Float = 0f,
    val eyeScale: Float = 1f,
    val happyEyeWeight: Float = 0f,
    val sleepyEyeWeight: Float = 0f,
    val errorEyeWeight: Float = 0f,
    val earLagDeg: Float = 0f,
    val springBounceY: Float = 0f,
    val springSquash: Float = 0f,
    val touchTiltRollDeg: Float = 0f,
    val touchTiltPitchDeg: Float = 0f,
    val touchLookYawDeg: Float = 0f,
    val dragPitchDeg: Float = 0f,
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
    private val sphere = MeshBuilder3D.ellipsoid(1f, 1f, 1f, latSegs = 24, lonSegs = 32)
    private val pearBody = MeshBuilder3D.ellipsoid(
        1f, 1f, 1f, latSegs = 24, lonSegs = 32, topTaper = 0.72f, flatBottom = 0.08f
    )
    private val flatPaw = MeshBuilder3D.ellipsoid(
        1f, 1f, 1f, latSegs = 16, lonSegs = 22, topTaper = 0.90f, flatBottom = 0.25f
    )
    private val capsuleLimb = MeshBuilder3D.capsule(0.32f, 0.55f)
    private val flipperMesh = MeshBuilder3D.taperedLimb(
        rx = 0.095f, rz = 0.155f, length = 0.38f,
        rootScale = 0.92f, midBulge = 0.38f, curveX = -0.055f, curveZ = 0.02f
    )
    private val plushArmMesh = MeshBuilder3D.taperedLimb(
        rx = 0.088f, rz = 0.088f, length = 0.28f,
        rootScale = 0.78f, midBulge = 0.48f, curveX = 0f, curveZ = 0.03f
    )
    private val rabbitLopEarMesh = MeshBuilder3D.taperedLimb(
        rx = 0.155f, rz = 0.086f, length = 0.56f,
        rootScale = 0.52f, midBulge = 0.86f, curveX = 0.045f, curveZ = 0.045f
    )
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
    private val happyEyeArchMesh = MeshBuilder3D.smileArc(
        halfWidth = 0.068f, dropHeight = 0.034f, tubeRadius = 0.012f, wShape = false
    )
    private val yCleftMesh = MeshBuilder3D.yCleft(
        halfWidth = 0.048f, stemHeight = 0.038f, tubeRadius = 0.008f
    )
    private val starSparkleMesh = MeshBuilder3D.fourPointStar(
        outerRadius = 0.034f, innerRadius = 0.012f, thickness = 0.009f
    )
    private val heartMesh = MeshBuilder3D.heart(size = 0.065f, thickness = 0.022f)
    private val questionHookMesh = MeshBuilder3D.questionMarkHook(scale = 0.11f, tubeRadius = 0.018f)
    private val sleepZMesh = MeshBuilder3D.sleepZ(width = 0.080f, height = 0.098f, tubeRadius = 0.015f)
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
            0f, 0.28f, 2.84f,
            0f, 0.09f, 0f,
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
        val shakeX = computeErrorShakeX(anim)

        // 1. Soft grounded shadow + reactive aura / sound ripples beneath mascot
        drawGroundShadowAndAura(style, anim, hopOffset, shakeX)

        // 2. 3D Mascot or 3D Siri Orb
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)

        Matrix.setIdentityM(rootMatrix, 0)
        val walkBob = anim.walkSpeedNorm * abs(sin(anim.walkPhase)) * 0.055f
        val breathRate = if (anim.napWeight > 0.5f) 1.5f else 2.4f
        val breathAmp = if (anim.napWeight > 0.5f) 0.018f else 0.012f
        val idleBreath = sin(anim.timeSec * breathRate) * breathAmp
        val sitDrop = anim.sitWeight * 0.060f + anim.napWeight * 0.025f
        val squash = anim.pressWeight * 0.12f
        val happySpin = if (anim.happyTime > 0f) {
            val p = 1f - (anim.happyTime / HAPPY_DURATION_SEC)
            sin(p * PI.toFloat()) * 16f
        } else 0f
        val stretchFromHop = (hopOffset * 0.38f).coerceAtMost(0.08f)

        Matrix.translateM(
            rootMatrix, 0,
            shakeX,
            -0.47f - sitDrop + hopOffset + walkBob + idleBreath,
            0f
        )
        Matrix.rotateM(rootMatrix, 0, anim.currentYawDeg + happySpin, 0f, 1f, 0f)

        // Penguin has a unified egg body, so gentle head orientation is blended onto root
        if (style == BubbleStyle.PENGUIN) {
            Matrix.rotateM(rootMatrix, 0, anim.headYawDeg * 0.45f, 0f, 1f, 0f)
            Matrix.rotateM(rootMatrix, 0, anim.headPitchDeg * 0.50f, 1f, 0f, 0f)
        }

        val walkRoll = if (style == BubbleStyle.PENGUIN) {
            anim.walkSpeedNorm * sin(anim.walkPhase) * 8.5f
        } else {
            anim.walkSpeedNorm * sin(anim.walkPhase) * 3.0f
        }
        val penguinHeadRoll = if (style == BubbleStyle.PENGUIN) anim.headRollDeg * 0.55f else 0f
        val walkForwardPitch = anim.walkSpeedNorm * 4.5f - anim.sitWeight * 5.0f
        Matrix.rotateM(rootMatrix, 0, walkForwardPitch, 1f, 0f, 0f)
        Matrix.rotateM(rootMatrix, 0, walkRoll + anim.dragTiltDeg + penguinHeadRoll, 0f, 0f, 1f)
        Matrix.scaleM(
            rootMatrix, 0,
            1f + squash * 0.55f - stretchFromHop * 0.30f,
            1f - squash * 0.65f + stretchFromHop * 0.55f,
            1f + squash * 0.55f - stretchFromHop * 0.30f
        )

        when (style) {
            BubbleStyle.CORGI -> drawCorgi(anim)
            BubbleStyle.PENGUIN -> drawPenguin(anim)
            BubbleStyle.RABBIT -> drawRabbit(anim)
            BubbleStyle.IGUANA -> drawIguana(anim)
            BubbleStyle.SIRI_ORB -> drawSiriOrb(anim)
        }

        // 3. 3D State & Behavior Accents (thinking clouds, sound waves, ? badge, Zzz, hearts/stars)
        drawStateAndBehaviorAccents(anim, style)

        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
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

        val shadowScale = (0.50f + anim.sitWeight * 0.05f - hopOffset * 0.35f).coerceIn(0.28f, 0.58f)
        Matrix.setIdentityM(partMatrix, 0)
        Matrix.translateM(partMatrix, 0, shakeX, -0.50f, 0f)
        Matrix.scaleM(partMatrix, 0, shadowScale, 1f, shadowScale * 0.72f)
        Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, partMatrix, 0)
        GLES20.glUniformMatrix4fv(shaders.discMvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniform4f(shaders.discColorLoc, 0.06f, 0.09f, 0.16f, 0.30f)
        GLES20.glUniform1f(shaders.discRingModeLoc, 0f)
        GLES20.glUniform1f(shaders.discTimeLoc, anim.timeSec)
        shadowDisc.draw(shaders.discPosLoc, -1)

        val rippleEnergy = max(
            anim.listenWeight * (0.50f + anim.audioLevel * 0.50f),
            anim.speakWeight * (0.45f + anim.speakCadence * 0.55f)
        )
        val haloEnergy = max(anim.thinkWeight * 0.52f, max(anim.confirmWeight * 0.78f, anim.errorWeight * 0.80f))
        val auraEnergy = max(rippleEnergy, haloEnergy)
        if (auraEnergy > 0.04f) {
            val useRipples = rippleEnergy >= haloEnergy
            val ringScale = if (style == BubbleStyle.SIRI_ORB) {
                0.86f
            } else {
                0.78f + anim.audioLevel * 0.15f + anim.speakCadence * 0.08f
            }
            Matrix.setIdentityM(partMatrix, 0)
            Matrix.translateM(partMatrix, 0, shakeX, -0.49f, 0f)
            Matrix.scaleM(partMatrix, 0, ringScale, 1f, ringScale * 0.78f)
            Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, partMatrix, 0)
            GLES20.glUniformMatrix4fv(shaders.discMvpLoc, 1, false, mvpMatrix, 0)
            GLES20.glUniform4f(shaders.discColorLoc, anim.accentR, anim.accentG, anim.accentB, auraEnergy * 0.72f)
            GLES20.glUniform1f(shaders.discRingModeLoc, if (useRipples) 1f else 2f)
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
        val blushBoost = max(anim.happyEyeWeight * 0.6f, max(anim.listenWeight * 0.35f, anim.speakWeight * 0.45f))
        val blush = floatArrayOf(0.98f, (0.64f - blushBoost * 0.10f), (0.70f - blushBoost * 0.05f))
        val rim = floatArrayOf(1.0f, 0.85f, 0.64f)
        val darkBrown = floatArrayOf(0.24f, 0.14f, 0.10f)
        val stepWave = sin(anim.walkPhase)
        val legSwing = anim.walkSpeedNorm * stepWave * 28f

        // Plump loaf body + broad cream chest bib
        drawPart(
            sphere, rootMatrix, 0f, 0.21f, -0.04f, 0f, 0f, 0f,
            0.38f, 0.25f, 0.42f, orange, rim, fresnel = 0.34f, fur = 0.72f, contour = 0.50f
        )
        drawPart(
            sphere, rootMatrix, 0f, 0.22f, 0.21f, 14f, 0f, 0f,
            0.31f, 0.21f, 0.22f, cream, rim, fresnel = 0.28f, fur = 0.70f, contour = 0.55f
        )

        // Stubby white bobtail pivoted at rump root so wag swings cleanly side-to-side
        val wagSpeed = 4.5f + anim.walkSpeedNorm * 7f + anim.speakWeight * 3.5f
        val wagAmp = (20f + anim.happyEyeWeight * 16f + anim.listenWeight * 8f) * (1f - anim.napWeight * 0.8f)
        val tailWag = sin(anim.timeSec * wagSpeed + anim.happyTime * 10f) * wagAmp
        Matrix.setIdentityM(pivotMatrix, 0)
        Matrix.multiplyMM(pivotMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(pivotMatrix, 0, 0f, 0.28f, -0.39f)
        Matrix.rotateM(pivotMatrix, 0, tailWag, 0f, 1f, 0f)
        Matrix.rotateM(pivotMatrix, 0, 22f, 1f, 0f, 0f)
        drawPart(
            sphere, pivotMatrix, 0f, 0.03f, -0.07f, 0f, 0f, 0f,
            0.10f, 0.10f, 0.11f, cream, rim, fresnel = 0.34f, fur = 0.72f, contour = 0.55f
        )

        // 4 short legs with vertical step arc, sit tuck, drag dangle, wave & think pose
        val dangle = if (anim.isDragged) sin(anim.timeSec * 14f) * 14f else 0f
        val sitRearTuck = anim.sitWeight * 38f
        val frontRightWave = anim.waveWeight * (-52f + sin(anim.timeSec * 11f) * 24f) +
            anim.thinkWeight * (-32f)
        drawCorgiLeg(
            -0.20f, 0.18f, legSwing + dangle, max(0f, stepWave) * anim.walkSpeedNorm,
            isFront = true, orange, cream, pink, darkBrown, rim
        )
        drawCorgiLeg(
            0.20f, 0.18f, -legSwing - dangle + frontRightWave, max(0f, -stepWave) * anim.walkSpeedNorm,
            isFront = true, orange, cream, pink, darkBrown, rim
        )
        drawCorgiLeg(
            -0.22f, -0.20f, -legSwing + sitRearTuck - dangle, max(0f, -stepWave) * anim.walkSpeedNorm,
            isFront = false, orange, cream, pink, darkBrown, rim
        )
        drawCorgiLeg(
            0.22f, -0.20f, legSwing + sitRearTuck + dangle, max(0f, stepWave) * anim.walkSpeedNorm,
            isFront = false, orange, cream, pink, darkBrown, rim
        )

        // Head nestled snugly on chest bib with independent yaw / pitch / roll
        Matrix.setIdentityM(headMatrix, 0)
        Matrix.multiplyMM(headMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(headMatrix, 0, 0f, 0.56f, 0.13f)
        val headNod = sin(anim.timeSec * 2.2f) * 2.0f +
            anim.speakWeight * sin(anim.timeSec * 11f) * (2.5f + anim.speakCadence * 3.5f) +
            anim.headPitchDeg
        Matrix.rotateM(headMatrix, 0, anim.headYawDeg, 0f, 1f, 0f)
        Matrix.rotateM(headMatrix, 0, headNod, 1f, 0f, 0f)
        Matrix.rotateM(headMatrix, 0, anim.headRollDeg, 0f, 0f, 1f)

        // Main round orange head
        drawPart(
            sphere, headMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            0.42f, 0.35f, 0.36f, orange, rim, fresnel = 0.36f, fur = 0.74f, contour = 0.45f
        )
        // Wide curving cream lower cheeks
        drawPart(
            sphere, headMatrix, -0.155f, -0.10f, 0.135f, 0f, -18f, 0f,
            0.255f, 0.180f, 0.240f, cream, rim, fresnel = 0.26f, fur = 0.70f, contour = 0.58f
        )
        drawPart(
            sphere, headMatrix, 0.155f, -0.10f, 0.135f, 0f, 18f, 0f,
            0.255f, 0.180f, 0.240f, cream, rim, fresnel = 0.26f, fur = 0.70f, contour = 0.58f
        )
        // Soft pink cheek blush flush on cream cheeks (brightens when happy/listening/speaking)
        val blushScale = 1f + blushBoost * 0.22f
        drawPart(
            sphere, headMatrix, -0.250f, -0.095f, 0.322f, 6f, -32f, 0f,
            0.072f * blushScale, 0.050f * blushScale, 0.022f, blush, rim,
            emissive = floatArrayOf(blushBoost * 0.10f, blushBoost * 0.02f, blushBoost * 0.04f),
            fresnel = 0.12f, fur = 0.45f, contour = 0.10f
        )
        drawPart(
            sphere, headMatrix, 0.250f, -0.095f, 0.322f, 6f, 32f, 0f,
            0.072f * blushScale, 0.050f * blushScale, 0.022f, blush, rim,
            emissive = floatArrayOf(blushBoost * 0.10f, blushBoost * 0.02f, blushBoost * 0.04f),
            fresnel = 0.12f, fur = 0.45f, contour = 0.10f
        )

        // Split :3 cream upper muzzle pads + chin
        drawPart(
            sphere, headMatrix, -0.054f, -0.098f, 0.342f, 0f, -8f, 0f,
            0.088f, 0.068f, 0.078f, cream, rim, fresnel = 0.24f, fur = 0.62f, contour = 0.52f
        )
        drawPart(
            sphere, headMatrix, 0.054f, -0.098f, 0.342f, 0f, 8f, 0f,
            0.088f, 0.068f, 0.078f, cream, rim, fresnel = 0.24f, fur = 0.62f, contour = 0.52f
        )
        drawPart(
            sphere, headMatrix, 0f, -0.16f, 0.31f, 0f, 0f, 0f,
            0.12f, 0.07f, 0.09f, cream, rim, fresnel = 0.22f, fur = 0.62f, contour = 0.52f
        )

        // Flush tapered white blaze hugging forehead curvature
        drawPart(
            sphere, headMatrix, 0f, 0.095f, 0.292f, -26f, 0f, 0f,
            0.066f, 0.150f, 0.048f, cream, rim, fresnel = 0.18f, fur = 0.60f, contour = 0.25f
        )
        // Cream eyebrow dots sitting flush on forehead (lift slightly on perk/listen)
        val browLift = anim.listenWeight * 0.015f + anim.happyEyeWeight * 0.012f
        drawPart(
            sphere, headMatrix, -0.145f, 0.145f + browLift, 0.305f, -18f, -18f, 0f,
            0.044f, 0.032f, 0.022f, cream, rim, fresnel = 0.15f, fur = 0.55f, contour = 0.25f
        )
        drawPart(
            sphere, headMatrix, 0.145f, 0.145f + browLift, 0.305f, -18f, 18f, 0f,
            0.044f, 0.032f, 0.022f, cream, rim, fresnel = 0.15f, fur = 0.55f, contour = 0.25f
        )

        // Glossy black nose
        drawPart(
            sphere, headMatrix, 0f, -0.052f, 0.415f, 0f, 0f, 0f,
            0.062f, 0.044f, 0.048f, floatArrayOf(0.08f, 0.08f, 0.10f), rim,
            spec = 0.85f, shininess = 56f, fresnel = 0.25f, fur = 0f, contour = 0.2f
        )

        // Dark mouth cavity + expressive pink tongue synced with speaking cadence
        val mouthOpen = anim.speakWeight * anim.speakCadence
        drawPart(
            sphere, headMatrix, 0f, -0.145f, 0.375f, 0f, 0f, 0f,
            0.064f + mouthOpen * 0.015f, 0.042f + mouthOpen * 0.026f, 0.032f,
            floatArrayOf(0.22f, 0.08f, 0.10f), rim,
            spec = 0.10f, fur = 0f, contour = 0.1f
        )
        val tongueScale = 1f + mouthOpen * 0.42f + (if (anim.happyTime > 0f) 0.22f else 0f)
        drawPart(
            sphere, headMatrix, 0f, -0.165f - mouthOpen * 0.01f, 0.395f, 26f + mouthOpen * 12f, 0f, 0f,
            0.046f, 0.066f * tongueScale, 0.028f, floatArrayOf(0.98f, 0.40f, 0.48f), rim,
            spec = 0.35f, shininess = 24f, fur = 0f, contour = 0.35f
        )

        // Expressive glossy dark eyes (open / gaze / ^_^ / u_u / >_<)
        drawEyePair(
            parent = headMatrix,
            eyeX = 0.175f,
            eyeY = 0.015f,
            eyeZ = 0.308f,
            eyeRx = 0.062f,
            eyeRy = 0.068f,
            eyeRz = 0.056f,
            anim = anim,
            eyeColor = floatArrayOf(0.04f, 0.04f, 0.06f),
            lidColor = orange,
            archInkColor = darkBrown
        )

        // Pointed rounded ears with spring lag, alert perk, and curious asymmetric tilt
        val earPerk = anim.listenWeight * 8f +
            anim.walkSpeedNorm * sin(anim.walkPhase * 2f) * 3f +
            anim.earLagDeg * 0.45f -
            anim.napWeight * 10f -
            anim.errorWeight * 14f
        val confirmAsym = anim.confirmWeight * 9f
        drawCorgiEar(-0.24f, 0.20f, 24f + earPerk + confirmAsym, sideSign = -1f, orange, pink, rim)
        drawCorgiEar(0.24f, 0.20f, -(24f + earPerk - confirmAsym * 0.5f), sideSign = 1f, orange, pink, rim)
    }

    private fun drawCorgiLeg(
        x: Float,
        z: Float,
        swingDeg: Float,
        stepLiftNorm: Float,
        isFront: Boolean,
        orange: FloatArray,
        cream: FloatArray,
        pink: FloatArray,
        darkCrease: FloatArray,
        rim: FloatArray
    ) {
        val liftY = stepLiftNorm * 0.048f
        Matrix.setIdentityM(pivotMatrix, 0)
        Matrix.multiplyMM(pivotMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(pivotMatrix, 0, x, 0.14f + liftY, z)
        Matrix.rotateM(pivotMatrix, 0, swingDeg, 1f, 0f, 0f)

        drawPart(
            capsuleLimb, pivotMatrix, 0f, -0.01f, 0f, 0f, 0f, 0f,
            0.25f, 0.09f, 0.25f, orange, rim, fresnel = 0.30f, fur = 0.65f, contour = 0.50f
        )
        drawPart(
            flatPaw, pivotMatrix, 0f, -0.092f, 0.035f, 0f, 0f, 0f,
            0.115f, 0.068f, 0.135f, cream, rim, fresnel = 0.24f, fur = 0.60f, contour = 0.65f
        )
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
        drawPart(
            corgiEarMesh, pivotMatrix, 0f, 0.045f, 0.072f, 0f, 0f, 0f,
            0.58f, 0.64f, 0.35f, pink, rim, fresnel = 0.20f, fur = 0.45f, contour = 0.35f
        )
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
        val blushBoost = max(anim.happyEyeWeight * 0.6f, max(anim.listenWeight * 0.35f, anim.speakWeight * 0.45f))
        val blush = floatArrayOf(0.99f, 0.66f - blushBoost * 0.08f, 0.74f - blushBoost * 0.05f)
        val navyEye = floatArrayOf(0.04f, 0.09f, 0.24f)

        // Seamless egg/capsule body with subtle neck crease & vertical front seam
        drawPart(
            penguinEggMesh, rootMatrix, 0f, 0.042f, 0f, 0f, 0f, 0f,
            1f, 1f, 1f, cream, coolRim,
            spec = 0.14f, shininess = 22f, fresnel = 0.32f, fur = 0.10f, contour = 0.65f
        )

        // Soft rosy cheeks flush on face
        val blushScale = 1f + blushBoost * 0.22f
        drawPart(
            sphere, rootMatrix, -0.225f, 0.625f, 0.252f, 0f, -28f, 0f,
            0.068f * blushScale, 0.048f * blushScale, 0.022f, blush, coolRim,
            emissive = floatArrayOf(blushBoost * 0.10f, blushBoost * 0.02f, blushBoost * 0.04f),
            fresnel = 0.12f, fur = 0.15f, contour = 0.12f
        )
        drawPart(
            sphere, rootMatrix, 0.225f, 0.625f, 0.252f, 0f, 28f, 0f,
            0.068f * blushScale, 0.048f * blushScale, 0.022f, blush, coolRim,
            emissive = floatArrayOf(blushBoost * 0.10f, blushBoost * 0.02f, blushBoost * 0.04f),
            fresnel = 0.12f, fur = 0.15f, contour = 0.12f
        )

        // Expressive deep-navy eyes protruding cleanly on front face
        drawEyePair(
            parent = rootMatrix,
            eyeX = 0.150f,
            eyeY = 0.720f,
            eyeZ = 0.262f,
            eyeRx = 0.056f,
            eyeRy = 0.058f,
            eyeRz = 0.048f,
            anim = anim,
            eyeColor = navyEye,
            lidColor = cream,
            archInkColor = navyEye,
            highlightTopRight = true
        )

        // Glossy diamond orange beak with smooth upper + lower jaw articulation
        val beakOpen = anim.speakWeight * anim.speakCadence * 20f +
            (if (anim.happyTime > 0f) 7f else 0f)
        drawPart(
            beakMesh, rootMatrix, 0f, 0.655f, 0.285f, -beakOpen * 0.42f, 0f, 0f,
            0.76f, 0.72f, 0.78f, orange, coolRim,
            spec = 0.55f, shininess = 36f, fresnel = 0.22f, fur = 0f, contour = 0.35f
        )
        if (beakOpen > 0.5f) {
            drawPart(
                beakMesh, rootMatrix, 0f, 0.630f, 0.280f, 10f + beakOpen * 0.85f, 0f, 180f,
                0.62f, 0.48f, 0.64f, orange, coolRim,
                spec = 0.40f, shininess = 28f, fur = 0f, contour = 0.35f
            )
        }

        // Tapered flippers hugging sides, waving on WAVE_GREET, raised slightly on THINKING
        val baseFlapX = anim.walkSpeedNorm * sin(anim.walkPhase) * 20f +
            anim.speakWeight * sin(anim.timeSec * 10f) * (10f + anim.speakCadence * 12f)
        val listenRaiseZ = anim.listenWeight * 16f + anim.earLagDeg * 0.35f
        val leftFlipperZ = 18f + listenRaiseZ - anim.sitWeight * 6f
        val rightFlipperZ = -(18f + listenRaiseZ - anim.sitWeight * 6f +
            anim.waveWeight * (78f + sin(anim.timeSec * 11f) * 24f) +
            anim.thinkWeight * 42f)

        drawPart(
            flipperMesh, rootMatrix, -0.355f, 0.50f, 0.02f, baseFlapX, 0f, leftFlipperZ,
            1.0f, 1.0f, 1.0f, cream, coolRim,
            spec = 0.14f, shininess = 22f, fresnel = 0.28f, fur = 0.08f, contour = 0.52f
        )
        drawPart(
            flipperMesh, rootMatrix, 0.355f, 0.50f, 0.02f, -baseFlapX, 0f, rightFlipperZ,
            -1.0f, 1.0f, 1.0f, cream, coolRim,
            spec = 0.14f, shininess = 22f, fresnel = 0.28f, fur = 0.08f, contour = 0.52f
        )

        // Two 3-toed webbed orange feet peeking forward at bottom
        val dangle = if (anim.isDragged) sin(anim.timeSec * 14f) * 0.45f else 0f
        val leftStep = anim.walkSpeedNorm * sin(anim.walkPhase) + dangle
        val rightStep = -anim.walkSpeedNorm * sin(anim.walkPhase) - dangle
        drawPenguinFoot(-0.145f, leftStep, anim.sitWeight, orange, coolRim)
        drawPenguinFoot(0.145f, rightStep, anim.sitWeight, orange, coolRim)
    }

    private fun drawPenguinFoot(
        x: Float,
        step: Float,
        sitWeight: Float,
        orange: FloatArray,
        rim: FloatArray
    ) {
        val lift = max(0f, step) * 0.055f
        val fwd = step * 0.075f + sitWeight * 0.025f
        drawPart(
            webbedFootMesh, rootMatrix, x, 0.004f + lift, 0.055f + fwd, -step * 16f - sitWeight * 10f, 0f, 0f,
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
        val blushBoost = max(anim.happyEyeWeight * 0.6f, max(anim.listenWeight * 0.35f, anim.speakWeight * 0.45f))

        // Upright chubby plush torso + gently wiggling pom-pom tail
        drawPart(
            pearBody, rootMatrix, 0f, 0.34f, 0f, 0f, 0f, 0f,
            0.30f, 0.28f, 0.28f, ivory, rim, fresnel = 0.38f, fur = 0.80f, contour = 0.65f
        )
        val tailWiggle = sin(anim.timeSec * (5f + anim.walkSpeedNorm * 6f)) * 0.015f
        drawPart(
            sphere, rootMatrix, tailWiggle, 0.19f, -0.27f, 0f, 0f, 0f,
            0.10f, 0.10f, 0.10f, ivory, rim, fresnel = 0.40f, fur = 0.82f, contour = 0.60f
        )

        // Tapered plush arms hanging smoothly along sides, raising for WAVE_GREET / THINKING
        val armSwing = anim.walkSpeedNorm * sin(anim.walkPhase) * 26f +
            anim.speakWeight * sin(anim.timeSec * 9f) * 12f
        val rightArmZ = -14f - anim.waveWeight * (72f + sin(anim.timeSec * 11f) * 24f) - anim.thinkWeight * 48f
        val rightArmX = -armSwing - anim.thinkWeight * 28f
        drawPart(
            plushArmMesh, rootMatrix, -0.245f, 0.45f, 0.085f, armSwing, 0f, 14f + anim.listenWeight * 8f,
            1.0f, 1.0f, 1.0f, ivory, rim, fresnel = 0.34f, fur = 0.78f, contour = 0.45f
        )
        drawPart(
            plushArmMesh, rootMatrix, 0.245f, 0.45f, 0.085f, rightArmX, 0f, rightArmZ,
            -1.0f, 1.0f, 1.0f, ivory, rim, fresnel = 0.34f, fur = 0.78f, contour = 0.45f
        )

        // Stubby rounded feet close together at bottom + toe creases
        val dangle = if (anim.isDragged) sin(anim.timeSec * 14f) * 0.45f else 0f
        val stepL = anim.walkSpeedNorm * sin(anim.walkPhase) + dangle
        val stepR = -anim.walkSpeedNorm * sin(anim.walkPhase) - dangle
        drawRabbitFoot(-0.125f, stepL, anim.sitWeight, ivory, mouthTaupe, rim)
        drawRabbitFoot(0.125f, stepR, anim.sitWeight, ivory, mouthTaupe, rim)

        // Head group with independent yaw / pitch / roll
        Matrix.setIdentityM(headMatrix, 0)
        Matrix.multiplyMM(headMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(headMatrix, 0, 0f, 0.71f, 0.02f)
        val headNod = sin(anim.timeSec * 2.5f) * 2.2f +
            anim.speakWeight * sin(anim.timeSec * 12f) * (2.5f + anim.speakCadence * 3.5f) +
            anim.headPitchDeg
        Matrix.rotateM(headMatrix, 0, anim.headYawDeg, 0f, 1f, 0f)
        Matrix.rotateM(headMatrix, 0, headNod, 1f, 0f, 0f)
        Matrix.rotateM(headMatrix, 0, anim.headRollDeg, 0f, 0f, 1f)

        drawPart(
            sphere, headMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            0.36f, 0.33f, 0.34f, ivory, rim, fresnel = 0.38f, fur = 0.80f, contour = 0.58f
        )
        // Prominent chubby lower cheek cushions
        drawPart(
            sphere, headMatrix, -0.135f, -0.085f, 0.140f, 0f, -12f, 0f,
            0.190f, 0.142f, 0.190f, ivory, rim, fresnel = 0.30f, fur = 0.80f, contour = 0.35f
        )
        drawPart(
            sphere, headMatrix, 0.135f, -0.085f, 0.140f, 0f, 12f, 0f,
            0.190f, 0.142f, 0.190f, ivory, rim, fresnel = 0.30f, fur = 0.80f, contour = 0.35f
        )

        // Subtle rosy cheek blush when happy/speaking/listening
        if (blushBoost > 0.05f) {
            val blushColor = floatArrayOf(0.99f, 0.68f, 0.76f)
            drawPart(
                sphere, headMatrix, -0.205f, -0.068f, 0.270f, 10f, -26f, 0f,
                0.052f, 0.036f, 0.014f, blushColor, rim,
                emissive = floatArrayOf(blushBoost * 0.10f, blushBoost * 0.02f, blushBoost * 0.04f),
                alpha = (0.35f + blushBoost * 0.55f).coerceIn(0f, 0.9f),
                fresnel = 0.1f, fur = 0.3f, contour = 0.1f, depthWrite = false
            )
            drawPart(
                sphere, headMatrix, 0.205f, -0.068f, 0.270f, 10f, 26f, 0f,
                0.052f, 0.036f, 0.014f, blushColor, rim,
                emissive = floatArrayOf(blushBoost * 0.10f, blushBoost * 0.02f, blushBoost * 0.04f),
                alpha = (0.35f + blushBoost * 0.55f).coerceIn(0f, 0.9f),
                fresnel = 0.1f, fur = 0.3f, contour = 0.1f, depthWrite = false
            )
        }

        // Small pink nose + always-visible inverted-Y mouth cleft + rhythmic speak open mouth
        drawPart(
            sphere, headMatrix, 0f, -0.045f, 0.345f, 0f, 0f, 0f,
            0.042f, 0.030f, 0.032f, pink, rim,
            spec = 0.32f, shininess = 22f, fresnel = 0.2f, fur = 0.2f, contour = 0.35f
        )
        drawPart(
            yCleftMesh, headMatrix, 0f, -0.062f, 0.346f, 0f, 0f, 0f,
            0.85f, 0.85f, 0.85f, mouthTaupe, rim, fur = 0f, contour = 0.2f
        )
        val openAmount = anim.speakWeight * anim.speakCadence * 0.046f +
            (if (anim.happyTime > 0f) 0.022f else 0f)
        if (openAmount > 0.008f) {
            drawPart(
                sphere, headMatrix, 0f, -0.128f, 0.335f, 0f, 0f, 0f,
                0.040f, 0.016f + openAmount, 0.026f, floatArrayOf(0.95f, 0.52f, 0.62f), rim,
                fur = 0f, contour = 0.2f
            )
        }

        // Tall expressive glossy dark eyes
        drawEyePair(
            parent = headMatrix,
            eyeX = 0.155f,
            eyeY = 0.020f,
            eyeZ = 0.295f,
            eyeRx = 0.050f,
            eyeRy = 0.060f,
            eyeRz = 0.046f,
            anim = anim,
            eyeColor = darkEye,
            lidColor = ivory,
            archInkColor = darkEye
        )

        // Soft curved lop ears draping gracefully along cheeks with spring lag
        val earSwing = anim.walkSpeedNorm * sin(anim.walkPhase) * 11f +
            anim.listenWeight * 16f +
            anim.earLagDeg * 0.70f
        drawFloppyRabbitEar(-0.260f, 0.140f, 16f + earSwing, sideSign = -1f, ivory, pink, rim)
        drawFloppyRabbitEar(0.260f, 0.140f, -(16f + earSwing), sideSign = 1f, ivory, pink, rim)
    }

    private fun drawRabbitFoot(
        x: Float,
        step: Float,
        sitWeight: Float,
        ivory: FloatArray,
        creaseColor: FloatArray,
        rim: FloatArray
    ) {
        val lift = max(0f, step) * 0.065f
        val fwd = step * 0.085f + sitWeight * 0.03f
        val py = 0.045f + lift
        val pz = 0.05f + fwd
        drawPart(
            flatPaw, rootMatrix, x, py, pz, -step * 18f - sitWeight * 12f, 0f, 0f,
            0.105f, 0.065f, 0.145f, ivory, rim, fresnel = 0.30f, fur = 0.72f, contour = 0.65f
        )
        for (tx in floatArrayOf(-0.032f, 0.032f)) {
            drawPart(
                sphere, rootMatrix, x + tx, py - 0.012f, pz + 0.130f, 15f - step * 18f - sitWeight * 12f, 0f, 0f,
                0.007f, 0.022f, 0.012f, creaseColor, rim, fur = 0f, contour = 0f
            )
        }
    }

    private fun drawFloppyRabbitEar(
        x: Float,
        y: Float,
        flareDeg: Float,
        sideSign: Float,
        ivory: FloatArray,
        pink: FloatArray,
        rim: FloatArray
    ) {
        Matrix.setIdentityM(pivotMatrix, 0)
        Matrix.multiplyMM(pivotMatrix, 0, headMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(pivotMatrix, 0, x, y, 0.005f)
        Matrix.rotateM(pivotMatrix, 0, -flareDeg, 0f, 0f, 1f)
        Matrix.rotateM(pivotMatrix, 0, sideSign * 20f, 0f, 1f, 0f)

        drawPart(
            rabbitLopEarMesh, pivotMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            sideSign, 1.0f, 1.0f, ivory, rim, fresnel = 0.36f, fur = 0.78f, contour = 0.45f
        )
        drawPart(
            rabbitLopEarMesh, pivotMatrix, sideSign * 0.01f, -0.04f, 0.042f, 0f, 0f, 0f,
            sideSign * 0.68f, 0.84f, 0.52f, pink, rim, fresnel = 0.20f, fur = 0.55f, contour = 0.25f
        )
    }

    // -------------------------------------------------------------------------
    // IGUANA / AXOLOTL PLUSH (matching figma/iguana.png)
    // -------------------------------------------------------------------------
    private fun drawIguana(anim: Mascot3DAnimState) {
        val pastelPink = floatArrayOf(0.99f, 0.83f, 0.86f)
        val magenta = floatArrayOf(0.92f, 0.02f, 0.42f)
        val blushBoost = max(anim.happyEyeWeight * 0.6f, max(anim.listenWeight * 0.35f, anim.speakWeight * 0.45f))
        val blush = floatArrayOf(0.95f, 0.48f - blushBoost * 0.10f, 0.67f - blushBoost * 0.05f)
        val rim = floatArrayOf(1.0f, 0.78f, 0.86f)
        val darkEye = floatArrayOf(0.04f, 0.04f, 0.05f)
        val mouthInk = floatArrayOf(0.11f, 0.08f, 0.10f)

        // Compact pear torso + wagging tail
        drawPart(
            pearBody, rootMatrix, 0f, 0.23f, 0f, 0f, 0f, 0f,
            0.27f, 0.25f, 0.25f, pastelPink, rim, fresnel = 0.34f, fur = 0.44f, contour = 0.65f
        )
        val tailWag = sin(anim.timeSec * (3.8f + anim.walkSpeedNorm * 5f)) * (14f + anim.happyEyeWeight * 10f)
        drawPart(
            corgiEarMesh, rootMatrix, 0f, 0.12f, -0.22f, -76f, tailWag, 0f,
            0.48f, 0.42f, 0.48f, pastelPink, rim, fresnel = 0.30f, fur = 0.42f, contour = 0.55f
        )

        // Short stubby tapered arms angled down-and-out, raising on WAVE_GREET / THINKING
        val swing = anim.walkSpeedNorm * sin(anim.walkPhase) * 24f +
            anim.speakWeight * sin(anim.timeSec * 9f) * 12f
        val rightArmZ = 44f + anim.waveWeight * (64f + sin(anim.timeSec * 11f) * 24f) + anim.thinkWeight * 48f
        drawPart(
            plushArmMesh, rootMatrix, -0.225f, 0.39f, 0.045f, swing, 0f, -44f - anim.listenWeight * 10f,
            0.95f, 0.78f, 0.95f, pastelPink, rim, fresnel = 0.30f, fur = 0.42f, contour = 0.45f
        )
        drawPart(
            plushArmMesh, rootMatrix, 0.225f, 0.39f, 0.045f, -swing - anim.thinkWeight * 24f, 0f, rightArmZ,
            -0.95f, 0.78f, 0.95f, pastelPink, rim, fresnel = 0.30f, fur = 0.42f, contour = 0.45f
        )

        // Tiny stubby bottom nub feet
        val dangle = if (anim.isDragged) sin(anim.timeSec * 14f) * 0.45f else 0f
        val stepL = anim.walkSpeedNorm * sin(anim.walkPhase) + dangle
        val stepR = -anim.walkSpeedNorm * sin(anim.walkPhase) - dangle
        drawPart(
            flatPaw, rootMatrix, -0.13f, 0.030f + max(0f, stepL) * 0.05f, 0.035f + stepL * 0.07f + anim.sitWeight * 0.02f,
            -stepL * 16f, 0f, 0f, 0.075f, 0.045f, 0.085f, pastelPink, rim,
            fresnel = 0.25f, fur = 0.40f, contour = 0.60f
        )
        drawPart(
            flatPaw, rootMatrix, 0.13f, 0.030f + max(0f, stepR) * 0.05f, 0.035f + stepR * 0.07f + anim.sitWeight * 0.02f,
            -stepR * 16f, 0f, 0f, 0.075f, 0.045f, 0.085f, pastelPink, rim,
            fresnel = 0.25f, fur = 0.40f, contour = 0.60f
        )

        // Extra-wide chubby oblate pastel-pink head with independent yaw / pitch / roll
        Matrix.setIdentityM(headMatrix, 0)
        Matrix.multiplyMM(headMatrix, 0, rootMatrix, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
        Matrix.translateM(headMatrix, 0, 0f, 0.63f, 0.03f)
        val headBob = sin(anim.timeSec * 2.1f) * 2.0f +
            anim.speakWeight * sin(anim.timeSec * 11f) * (2.5f + anim.speakCadence * 3.5f) +
            anim.headPitchDeg
        Matrix.rotateM(headMatrix, 0, anim.headYawDeg, 0f, 1f, 0f)
        Matrix.rotateM(headMatrix, 0, headBob, 1f, 0f, 0f)
        Matrix.rotateM(headMatrix, 0, anim.headRollDeg, 0f, 0f, 1f)

        drawPart(
            sphere, headMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
            0.45f, 0.35f, 0.34f, pastelPink, rim, fresnel = 0.35f, fur = 0.44f, contour = 0.58f
        )

        // 3-lobed vivid magenta gill frills fanning with listening, lag & speech
        val frillBase = sin(anim.timeSec * 3.2f) * 6f +
            anim.listenWeight * (10f + anim.audioLevel * 8f) +
            anim.speakWeight * anim.speakCadence * 7f
        val frillLag = anim.earLagDeg * 0.4f
        drawPart(
            frillMesh, headMatrix, 0.40f, -0.015f, -0.02f, frillLag, -8f + frillBase, 0f,
            0.86f, 0.86f, 0.86f, magenta, rim, fresnel = 0.28f, fur = 0.25f, contour = 0.45f
        )
        drawPart(
            frillMesh, headMatrix, -0.40f, -0.015f, -0.02f, -frillLag, 188f - frillBase, 0f,
            0.86f, 0.86f, 0.86f, magenta, rim, fresnel = 0.28f, fur = 0.25f, contour = 0.45f
        )

        // Distinct rose-pink embroidered oval cheek blush spots directly under eyes
        val blushScale = 1f + blushBoost * 0.22f
        drawPart(
            sphere, headMatrix, -0.220f, -0.095f, 0.278f, 16f, -28f, 0f,
            0.056f * blushScale, 0.036f * blushScale, 0.015f, blush, rim,
            emissive = floatArrayOf(blushBoost * 0.12f, blushBoost * 0.02f, blushBoost * 0.06f),
            fresnel = 0.10f, fur = 0.20f, contour = 0.25f
        )
        drawPart(
            sphere, headMatrix, 0.220f, -0.095f, 0.278f, 16f, 28f, 0f,
            0.056f * blushScale, 0.036f * blushScale, 0.015f, blush, rim,
            emissive = floatArrayOf(blushBoost * 0.12f, blushBoost * 0.02f, blushBoost * 0.06f),
            fresnel = 0.10f, fur = 0.20f, contour = 0.25f
        )

        // Iconic ω (:3) smile proudly centered between the eyes + rhythmic open mouth
        val mouthStretch = 1f + anim.speakWeight * anim.speakCadence * 0.14f
        drawPart(
            smileWMesh, headMatrix, 0f, 0.022f, 0.340f, -4f, 0f, 0f,
            0.94f * mouthStretch, 0.94f, 0.94f, mouthInk, rim, fur = 0f, contour = 0.15f
        )
        val openAmount = anim.speakWeight * anim.speakCadence * 0.052f +
            (if (anim.happyTime > 0f) 0.024f else 0f)
        if (openAmount > 0.008f) {
            drawPart(
                sphere, headMatrix, 0f, -0.048f, 0.336f, 0f, 0f, 0f,
                0.042f, 0.016f + openAmount, 0.022f, floatArrayOf(0.95f, 0.42f, 0.58f), rim,
                fur = 0f, contour = 0.2f
            )
        }

        // Big vertically-oval axolotl eyes with grey upper oval + star sparkle + ^_^ / u_u / >_<
        drawIguanaStarEyes(headMatrix, anim, darkEye, pastelPink)
    }

    private fun drawIguanaStarEyes(
        parent: FloatArray,
        anim: Mascot3DAnimState,
        eyeColor: FloatArray,
        lidColor: FloatArray
    ) {
        val white = floatArrayOf(1f, 1f, 1f)
        val softGrey = floatArrayOf(0.76f, 0.78f, 0.83f)
        val eyeX = 0.215f
        val eyeY = 0.00f
        val eyeZ = 0.286f
        val eyeRx = 0.060f * anim.eyeScale
        val eyeRy = 0.078f * anim.eyeScale
        val eyeRz = 0.044f

        val effectiveBlink = max(anim.blinkAmount, anim.sleepyEyeWeight * 0.94f)
        val lidScaleY = max(0.12f, 1f - effectiveBlink * 0.88f)
        val gx = anim.gazeX * eyeRx * 0.28f
        val gy = anim.gazeY * eyeRy * 0.24f

        for (sign in intArrayOf(-1, 1)) {
            val x = sign * eyeX
            val yaw = sign * 24f
            Matrix.setIdentityM(pivotMatrix, 0)
            Matrix.multiplyMM(pivotMatrix, 0, parent, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
            Matrix.translateM(pivotMatrix, 0, x, eyeY, eyeZ)
            Matrix.rotateM(pivotMatrix, 0, yaw, 0f, 1f, 0f)

            when {
                anim.errorEyeWeight > 0.45f -> {
                    drawPart(
                        happyEyeArchMesh, pivotMatrix, 0f, 0.010f, eyeRz * 0.90f,
                        0f, 0f, 180f + sign * 26f,
                        0.72f, 0.65f, 0.75f, eyeColor, white, fur = 0f, contour = 0.1f
                    )
                }
                anim.happyEyeWeight > 0.45f -> {
                    drawPart(
                        happyEyeArchMesh, pivotMatrix, 0f, -0.012f, eyeRz * 0.90f,
                        0f, 0f, 180f,
                        0.78f, 0.78f, 0.78f, eyeColor, white, fur = 0f, contour = 0.1f
                    )
                }
                effectiveBlink >= 0.55f -> {
                    drawPart(
                        happyEyeArchMesh, pivotMatrix, 0f, 0.008f, eyeRz * 0.92f,
                        0f, 0f, 0f,
                        0.72f, 0.58f, 0.78f, eyeColor, lidColor, fur = 0f, contour = 0.15f
                    )
                }
                else -> {
                    drawPart(
                        sphere, pivotMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
                        eyeRx, eyeRy * lidScaleY, eyeRz, eyeColor, white,
                        spec = 0.70f, shininess = 48f, fresnel = 0.18f, fur = 0f, contour = 0.15f
                    )
                    drawPart(
                        sphere, pivotMatrix,
                        -0.015f + gx, 0.022f * lidScaleY + gy, eyeRz * 0.84f,
                        0f, 0f, 0f,
                        0.021f * anim.eyeScale, 0.027f * lidScaleY * anim.eyeScale, 0.010f,
                        softGrey, white, emissive = floatArrayOf(0.32f, 0.32f, 0.34f),
                        fur = 0f, contour = 0f
                    )
                    val sparkleBoost = 1f + anim.listenWeight * (0.15f + 0.18f * anim.audioLevel)
                    drawPart(
                        starSparkleMesh, pivotMatrix,
                        0.020f + gx * 0.6f, -0.020f * lidScaleY + gy * 0.6f, eyeRz * 0.96f,
                        0f, 0f, 0f,
                        0.62f * sparkleBoost, 0.62f * lidScaleY * sparkleBoost, 0.62f,
                        white, white, emissive = floatArrayOf(0.68f, 0.68f, 0.68f),
                        fur = 0f, contour = 0f
                    )
                }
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
            max(anim.speakWeight * (0.5f + anim.speakCadence * 0.5f), anim.thinkWeight * 0.65f)
        )
        val orbScale = 0.46f * (
            1f +
                anim.listenWeight * anim.audioLevel * 0.16f +
                anim.speakWeight * anim.speakCadence * 0.10f +
                0.03f * sin(anim.timeSec * 3.1f)
            )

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

        val ringColor = floatArrayOf(anim.accentR, anim.accentG, anim.accentB)
        val spin = anim.timeSec * (45f + anim.thinkWeight * 125f + anim.listenWeight * 65f + anim.speakWeight * 55f)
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

    // -------------------------------------------------------------------------
    // SHARED STATE & BEHAVIOR 3D ACCENTS
    // -------------------------------------------------------------------------
    private fun drawStateAndBehaviorAccents(anim: Mascot3DAnimState, style: BubbleStyle) {
        val topAnchor = if (style == BubbleStyle.SIRI_ORB) 0.92f else 0.96f

        // 1. Thinking: ascending cloud spheres clearly visible in small 59dp-88dp overlay
        if (anim.thinkWeight > 0.05f) {
            val dotColors = arrayOf(
                floatArrayOf(0.38f, 0.65f, 0.98f),
                floatArrayOf(0.51f, 0.55f, 0.97f),
                floatArrayOf(0.75f, 0.52f, 0.99f)
            )
            for (i in 0 until 3) {
                val bob = sin(anim.timeSec * 4.2f - i * 0.9f) * 0.032f
                val dx = 0.30f + i * 0.11f
                val dy = (topAnchor - 0.14f) + i * 0.12f + bob
                val dz = 0.10f
                val r = (0.044f + i * 0.015f) * anim.thinkWeight
                drawPart(
                    sphere, rootMatrix, dx, dy, dz, 0f, 0f, 0f, r, r, r,
                    dotColors[i], dotColors[i],
                    emissive = floatArrayOf(dotColors[i][0] * 0.45f, dotColors[i][1] * 0.45f, dotColors[i][2] * 0.45f),
                    alpha = anim.thinkWeight * 0.95f, fur = 0f, contour = 0f, depthWrite = false
                )
            }
        }

        // 2. Listening: glowing cyan sound-wave bars flanking the head
        if (anim.listenWeight > 0.05f) {
            val cyan = floatArrayOf(0.16f, 0.85f, 0.96f)
            val pulse = 0.55f + anim.audioLevel * 0.95f + 0.18f * sin(anim.timeSec * 8f)
            for (side in intArrayOf(-1, 1)) {
                val bx = side * (0.50f + anim.audioLevel * 0.06f)
                val by = 0.66f
                drawPart(
                    capsuleLimb, rootMatrix, bx, by, 0.05f, 0f, 0f, side * -12f,
                    0.065f, 0.11f * pulse * anim.listenWeight, 0.065f,
                    cyan, cyan,
                    emissive = floatArrayOf(0.15f, 0.55f, 0.65f),
                    alpha = anim.listenWeight * 0.90f, fur = 0f, contour = 0f, depthWrite = false
                )
            }
        }

        // 3. Speaking: joyful mint/gold sparkle stars pulsing with cadence
        if (anim.speakWeight > 0.08f) {
            val mint = floatArrayOf(0.22f, 0.88f, 0.78f)
            val gold = floatArrayOf(1.0f, 0.86f, 0.36f)
            val s1 = anim.speakWeight * (0.65f + anim.speakCadence * 0.55f)
            val bob1 = sin(anim.timeSec * 5.2f) * 0.03f
            drawPart(
                starSparkleMesh, rootMatrix, -0.46f, 0.84f + bob1, 0.14f, 0f, anim.timeSec * 40f, 0f,
                s1, s1, s1, gold, gold,
                emissive = floatArrayOf(0.55f, 0.45f, 0.12f),
                alpha = anim.speakWeight * 0.92f, fur = 0f, contour = 0f, depthWrite = false
            )
            drawPart(
                starSparkleMesh, rootMatrix, 0.48f, 0.76f - bob1, 0.14f, 0f, -anim.timeSec * 35f, 0f,
                s1 * 0.82f, s1 * 0.82f, s1 * 0.82f, mint, mint,
                emissive = floatArrayOf(0.12f, 0.52f, 0.46f),
                alpha = anim.speakWeight * 0.88f, fur = 0f, contour = 0f, depthWrite = false
            )
        }

        // 4. Awaiting confirmation: floating amber 3D '?' badge
        if (anim.confirmWeight > 0.05f) {
            val amber = floatArrayOf(0.98f, 0.65f, 0.08f)
            val bob = sin(anim.timeSec * 4.0f) * 0.035f
            val bx = 0.45f
            val by = topAnchor - 0.05f + bob
            val s = anim.confirmWeight * 1.05f
            drawPart(
                questionHookMesh, rootMatrix, bx, by + 0.025f, 0.14f, 0f, 0f, 0f,
                s, s, s, amber, amber,
                emissive = floatArrayOf(0.45f, 0.28f, 0.04f),
                alpha = anim.confirmWeight, fur = 0f, contour = 0.15f, depthWrite = false
            )
            drawPart(
                sphere, rootMatrix, bx, by - 0.038f, 0.14f, 0f, 0f, 0f,
                0.022f * s, 0.022f * s, 0.022f * s, amber, amber,
                emissive = floatArrayOf(0.45f, 0.28f, 0.04f),
                alpha = anim.confirmWeight, fur = 0f, contour = 0.15f, depthWrite = false
            )
        }

        // 5. Happy tap / wave reaction: floating 3D pink hearts & stars
        val happyStrength = max(
            if (anim.happyTime > 0f) sin((1f - anim.happyTime / HAPPY_DURATION_SEC) * PI.toFloat()) else 0f,
            anim.waveWeight * 0.78f
        )
        if (happyStrength > 0.08f) {
            val coralPink = floatArrayOf(0.99f, 0.42f, 0.58f)
            val goldStar = floatArrayOf(1.0f, 0.88f, 0.42f)
            val rise = (1f - happyStrength) * 0.12f
            drawPart(
                heartMesh, rootMatrix, 0.40f, 0.86f + rise, 0.16f, 0f, sin(anim.timeSec * 4f) * 18f, -10f,
                happyStrength, happyStrength, happyStrength, coralPink, coralPink,
                emissive = floatArrayOf(0.42f, 0.12f, 0.22f),
                alpha = happyStrength, fur = 0f, contour = 0.1f, depthWrite = false
            )
            drawPart(
                starSparkleMesh, rootMatrix, -0.42f, 0.82f + rise * 0.8f, 0.15f, 0f, anim.timeSec * 65f, 0f,
                happyStrength * 0.9f, happyStrength * 0.9f, happyStrength * 0.9f, goldStar, goldStar,
                emissive = floatArrayOf(0.50f, 0.42f, 0.12f),
                alpha = happyStrength, fur = 0f, contour = 0f, depthWrite = false
            )
        }

        // 6. Nap: slow drifting sky-blue 'Z' glyphs
        if (anim.napWeight > 0.22f) {
            val sleepBlue = floatArrayOf(0.52f, 0.78f, 1.0f)
            for (i in 0 until 2) {
                val p = (anim.timeSec * 0.48f + i * 0.5f) % 1f
                val alpha = anim.napWeight * sin(p * PI.toFloat()).coerceIn(0f, 1f) * 0.92f
                val zx = 0.32f + p * 0.16f + i * 0.05f
                val zy = 0.80f + p * 0.26f
                val zs = (0.62f + p * 0.38f) * anim.napWeight
                drawPart(
                    sleepZMesh, rootMatrix, zx, zy, 0.15f, 0f, 0f, -8f + p * 12f,
                    zs, zs, zs, sleepBlue, sleepBlue,
                    emissive = floatArrayOf(0.24f, 0.40f, 0.55f),
                    alpha = alpha, fur = 0f, contour = 0.1f, depthWrite = false
                )
            }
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
        anim: Mascot3DAnimState,
        eyeColor: FloatArray,
        lidColor: FloatArray,
        archInkColor: FloatArray,
        highlightTopRight: Boolean = false
    ) {
        val white = floatArrayOf(1f, 1f, 1f)
        val hlXSign = if (highlightTopRight) 1f else -1f
        val effectiveBlink = max(anim.blinkAmount, anim.sleepyEyeWeight * 0.94f)
        val lidScaleY = max(0.10f, 1f - effectiveBlink * 0.90f)
        val scaledRx = eyeRx * anim.eyeScale
        val scaledRy = eyeRy * anim.eyeScale
        val gx = anim.gazeX * scaledRx * 0.32f
        val gy = anim.gazeY * scaledRy * 0.26f

        for (sign in intArrayOf(-1, 1)) {
            val x = sign * eyeX
            val yaw = sign * 18f
            Matrix.setIdentityM(pivotMatrix, 0)
            Matrix.multiplyMM(pivotMatrix, 0, parent, 0, Matrix.setIdentityM(subMatrix, 0).let { subMatrix }, 0)
            Matrix.translateM(pivotMatrix, 0, x, eyeY, eyeZ)
            Matrix.rotateM(pivotMatrix, 0, yaw, 0f, 1f, 0f)

            when {
                anim.errorEyeWeight > 0.45f -> {
                    drawPart(
                        happyEyeArchMesh, pivotMatrix, 0f, 0.008f, eyeRz * 0.88f,
                        0f, 0f, 180f + sign * 26f,
                        0.68f, 0.62f, 0.72f, archInkColor, white, fur = 0f, contour = 0.1f
                    )
                }
                anim.happyEyeWeight > 0.45f -> {
                    drawPart(
                        happyEyeArchMesh, pivotMatrix, 0f, -0.010f, eyeRz * 0.88f,
                        0f, 0f, 180f,
                        0.72f, 0.72f, 0.72f, archInkColor, white, fur = 0f, contour = 0.1f
                    )
                }
                effectiveBlink >= 0.55f -> {
                    drawPart(
                        happyEyeArchMesh, pivotMatrix, 0f, 0.006f, eyeRz * 0.90f,
                        0f, 0f, 0f,
                        0.68f, 0.54f, 0.72f, archInkColor, lidColor, fur = 0f, contour = 0.15f
                    )
                }
                else -> {
                    drawPart(
                        sphere, pivotMatrix, 0f, 0f, 0f, 0f, 0f, 0f,
                        scaledRx, scaledRy * lidScaleY, eyeRz,
                        eyeColor, white, spec = 0.88f, shininess = 64f, fresnel = 0.20f, fur = 0f, contour = 0.15f
                    )
                    // Primary catchlight shifted by gaze
                    val twinkle = 1f + anim.listenWeight * (0.14f + 0.18f * anim.audioLevel)
                    drawPart(
                        sphere, pivotMatrix,
                        hlXSign * scaledRx * 0.30f + gx, scaledRy * 0.30f * lidScaleY + gy, eyeRz * 0.82f,
                        0f, 0f, 0f,
                        scaledRx * 0.27f * twinkle, scaledRx * 0.27f * lidScaleY * twinkle, eyeRz * 0.18f,
                        white, white, emissive = floatArrayOf(0.62f, 0.62f, 0.62f), fur = 0f, contour = 0f
                    )
                    // Secondary lower sparkle dot
                    drawPart(
                        sphere, pivotMatrix,
                        -hlXSign * scaledRx * 0.24f + gx * 0.5f, -scaledRy * 0.26f * lidScaleY + gy * 0.5f, eyeRz * 0.84f,
                        0f, 0f, 0f,
                        scaledRx * 0.13f, scaledRx * 0.13f * lidScaleY, eyeRz * 0.12f,
                        white, white, emissive = floatArrayOf(0.50f, 0.50f, 0.50f), fur = 0f, contour = 0f
                    )
                }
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
        // Negative X scale mirrors geometry; flip cull face temporarily so outward triangles aren't culled.
        val flipCull = (sx * sy * sz) < 0f
        if (flipCull) {
            GLES20.glCullFace(GLES20.GL_FRONT)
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

        if (flipCull) {
            GLES20.glCullFace(GLES20.GL_BACK)
        }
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
        flipperMesh.release()
        plushArmMesh.release()
        rabbitLopEarMesh.release()
        corgiEarMesh.release()
        penguinEggMesh.release()
        beakMesh.release()
        webbedFootMesh.release()
        frillMesh.release()
        smileWMesh.release()
        smileUMesh.release()
        happyEyeArchMesh.release()
        yCleftMesh.release()
        starSparkleMesh.release()
        heartMesh.release()
        questionHookMesh.release()
        sleepZMesh.release()
        torusRing.release()
        shadowDisc.release()
        shaders.release()
    }

    companion object {
        const val HAPPY_DURATION_SEC = 0.85f
        const val ALERT_DURATION_SEC = 0.40f
        const val SPEAK_ENTRY_DURATION_SEC = 0.34f
        private val ZERO_VEC3 = floatArrayOf(0f, 0f, 0f)

        fun computeHopOffset(anim: Mascot3DAnimState): Float {
            val happyHop = if (anim.happyTime > 0f) {
                val p = 1f - (anim.happyTime / HAPPY_DURATION_SEC)
                sin(p * PI.toFloat()) * 0.17f
            } else 0f
            val alertHop = if (anim.alertTime > 0f) {
                val p = 1f - (anim.alertTime / ALERT_DURATION_SEC)
                sin(p * PI.toFloat()) * 0.12f
            } else 0f
            val speakEntryHop = if (anim.speakEntryTime > 0f) {
                val p = 1f - (anim.speakEntryTime / SPEAK_ENTRY_DURATION_SEC)
                sin(p * PI.toFloat()) * 0.085f
            } else 0f
            val listenBounce = anim.listenWeight * anim.audioLevel * 0.075f
            val speakHop = anim.speakWeight * anim.speakCadence * 0.042f
            return max(-0.04f, happyHop + alertHop + speakEntryHop + listenBounce + speakHop + anim.springBounceY)
        }

        fun computeErrorShakeX(anim: Mascot3DAnimState): Float =
            if (anim.errorWeight > 0.02f) {
                anim.errorWeight * sin(anim.errorAnimSec * 28f) * exp(-anim.errorAnimSec * 3.5f) * 0.14f
            } else {
                0f
            }
    }
}

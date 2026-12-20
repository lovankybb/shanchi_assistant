package com.shanchi.assistant.service.threed

import android.opengl.Matrix
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.gltfio.Animator
import com.google.android.filament.gltfio.FilamentAsset
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.service.threed.GlbMascotSpec.ClipSlot
import com.shanchi.assistant.service.threed.GlbMascotSpec.RigSlot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Drives a loaded [FilamentAsset] each frame using [Mascot3DAnimState]:
 * 1. Normalizes bounding box so any `.glb` fits cleanly above `y = 0` inside the overlay viewport.
 * 2. Applies embedded glTF skeletal/node animation clips when present.
 * 3. Uses a dual-pivot hierarchy (`wrapperRootEntity` for grounded squash & stretch + yaw + hop,
 *    `tiltPivotEntity` at hip height for upper-body pitch/roll toward touch & drag direction)
 *    alongside procedural child bone overrides when rig nodes exist.
 */
internal class GlbRigAnimator(
    private val engine: Engine,
    private val asset: FilamentAsset,
    private val style: BubbleStyle
) {
    val wrapperRootEntity: Int = EntityManager.get().create()
    private val tiltPivotEntity: Int = EntityManager.get().create()

    private val animator: Animator = asset.instance.animator
    private val slotEntities = HashMap<RigSlot, Int>()
    private val restTransforms = HashMap<RigSlot, FloatArray>()
    private val clipIndices = HashMap<ClipSlot, Int>()

    private val rootMatrix = FloatArray(16)
    private val tiltMatrix = FloatArray(16)
    private val normMatrix = FloatArray(16)
    private val assetLocalMatrix = FloatArray(16)
    private val deltaMatrix = FloatArray(16)
    private val composedMatrix = FloatArray(16)
    private val tmpMatrix = FloatArray(16)

    init {
        val tm = engine.transformManager
        tm.create(wrapperRootEntity)
        tm.create(tiltPivotEntity)

        val bbox = asset.boundingBox
        val norm = GlbMascotSpec.computeNormalization(bbox.center, bbox.halfExtent)
        Matrix.setIdentityM(normMatrix, 0)
        Matrix.translateM(normMatrix, 0, norm.offsetX, norm.offsetY, norm.offsetZ)
        Matrix.scaleM(normMatrix, 0, norm.scale, norm.scale, norm.scale)

        Matrix.setIdentityM(assetLocalMatrix, 0)
        Matrix.translateM(assetLocalMatrix, 0, 0f, -PIVOT_HIP_Y, 0f)
        Matrix.multiplyMM(tmpMatrix, 0, assetLocalMatrix, 0, normMatrix, 0)
        System.arraycopy(tmpMatrix, 0, assetLocalMatrix, 0, 16)

        val wrapperInst = tm.getInstance(wrapperRootEntity)
        val tiltInst = tm.getInstance(tiltPivotEntity)
        tm.setParent(tiltInst, wrapperInst)

        val assetRoot = asset.root
        if (!tm.hasComponent(assetRoot)) {
            tm.create(assetRoot)
        }
        val assetRootInst = tm.getInstance(assetRoot)
        tm.setParent(assetRootInst, tiltInst)
        tm.setTransform(assetRootInst, assetLocalMatrix)

        for (entity in asset.entities) {
            val slot = GlbMascotSpec.matchRigSlot(asset.getName(entity)) ?: continue
            if (slot !in slotEntities && tm.hasComponent(entity)) {
                slotEntities[slot] = entity
                val rest = FloatArray(16)
                tm.getTransform(tm.getInstance(entity), rest)
                restTransforms[slot] = rest
            }
        }

        val animCount = animator.animationCount
        for (i in 0 until animCount) {
            val slot = GlbMascotSpec.matchClipSlot(animator.getAnimationName(i)) ?: continue
            if (slot !in clipIndices) {
                clipIndices[slot] = i
            }
        }
    }

    fun apply(anim: Mascot3DAnimState, hopOffset: Float, shakeX: Float) {
        val tm = engine.transformManager
        val hasClips = clipIndices.isNotEmpty()
        val hasHeadBone = slotEntities.containsKey(RigSlot.HEAD)

        if (hasClips) {
            applyEmbeddedClips(anim)
        }

        tm.openLocalTransformTransaction()

        val walkWave = sin(anim.walkPhase)
        val legSwing = anim.walkSpeedNorm * walkWave * 24f
        val armSwing = anim.walkSpeedNorm * walkWave * 22f +
            anim.speakWeight * sin(anim.timeSec * 9f) * 10f

        val headNod = sin(anim.timeSec * 2.2f) * 2.0f +
            anim.speakWeight * sin(anim.timeSec * 11f) * (2.5f + anim.speakCadence * 3.5f) +
            anim.headPitchDeg
        if (hasHeadBone) {
            composeNodeRotation(
                slot = RigSlot.HEAD,
                rx = headNod + anim.touchTiltPitchDeg * 0.55f,
                ry = anim.headYawDeg + anim.touchLookYawDeg * 0.65f,
                rz = anim.headRollDeg + anim.touchTiltRollDeg * 0.55f,
                useCurrentAsBase = hasClips
            )
        }

        val earPerk = anim.listenWeight * 8f +
            anim.walkSpeedNorm * sin(anim.walkPhase * 2f) * 3f +
            anim.earLagDeg * 0.45f -
            anim.napWeight * 10f -
            anim.errorWeight * 14f
        val confirmAsym = anim.confirmWeight * 9f
        composeNodeRotation(
            slot = RigSlot.EAR_L,
            rx = anim.earLagDeg * 0.25f,
            ry = 0f,
            rz = earPerk + confirmAsym,
            useCurrentAsBase = hasClips
        )
        composeNodeRotation(
            slot = RigSlot.EAR_R,
            rx = anim.earLagDeg * 0.25f,
            ry = 0f,
            rz = -(earPerk - confirmAsym * 0.5f),
            useCurrentAsBase = hasClips
        )

        val rightArmWave = anim.waveWeight * (64f + sin(anim.timeSec * 11f) * 24f) + anim.thinkWeight * 40f
        composeNodeRotation(
            slot = RigSlot.ARM_L,
            rx = armSwing,
            ry = 0f,
            rz = anim.listenWeight * 10f,
            useCurrentAsBase = hasClips
        )
        composeNodeRotation(
            slot = RigSlot.ARM_R,
            rx = -armSwing - anim.thinkWeight * 24f,
            ry = 0f,
            rz = -rightArmWave,
            useCurrentAsBase = hasClips
        )

        val sitTuck = anim.sitWeight * -28f
        val dangle = if (anim.isDragged) sin(anim.timeSec * 14f) * 14f else 0f
        composeNodeRotation(RigSlot.LEG_FL, rx = legSwing + dangle, ry = 0f, rz = 0f, useCurrentAsBase = hasClips)
        composeNodeRotation(RigSlot.LEG_FR, rx = -legSwing - dangle, ry = 0f, rz = 0f, useCurrentAsBase = hasClips)
        composeNodeRotation(RigSlot.LEG_BL, rx = -legSwing + sitTuck - dangle, ry = 0f, rz = 0f, useCurrentAsBase = hasClips)
        composeNodeRotation(RigSlot.LEG_BR, rx = legSwing + sitTuck + dangle, ry = 0f, rz = 0f, useCurrentAsBase = hasClips)

        val wagSpeed = 4.5f + anim.walkSpeedNorm * 7f + anim.speakWeight * 3.5f
        val wagAmp = (18f + anim.happyEyeWeight * 14f + anim.listenWeight * 8f) * (1f - anim.napWeight * 0.8f)
        val tailWag = sin(anim.timeSec * wagSpeed + anim.happyTime * 10f) * wagAmp
        composeNodeRotation(RigSlot.TAIL, rx = 0f, ry = tailWag, rz = 0f, useCurrentAsBase = hasClips)

        val blinkScaleY = max(0.08f, 1f - max(anim.blinkAmount, anim.sleepyEyeWeight * 0.90f) * 0.92f)
        composeNodeScale(RigSlot.EYE_L, sx = anim.eyeScale, sy = blinkScaleY * anim.eyeScale, sz = 1f, useCurrentAsBase = hasClips)
        composeNodeScale(RigSlot.EYE_R, sx = anim.eyeScale, sy = blinkScaleY * anim.eyeScale, sz = 1f, useCurrentAsBase = hasClips)

        val jawOpenDeg = anim.speakWeight * anim.speakCadence * 18f + (if (anim.happyTime > 0f) 7f else 0f)
        composeNodeRotation(RigSlot.JAW, rx = jawOpenDeg, ry = 0f, rz = 0f, useCurrentAsBase = hasClips)

        // Grounded wrapper root: position + facing yaw + volume-preserving squash & stretch
        val walkBob = anim.walkSpeedNorm * abs(sin(anim.walkPhase)) * 0.055f
        val breathRate = if (anim.napWeight > 0.5f) 1.5f else 2.4f
        val breathAmp = if (anim.napWeight > 0.5f) 0.016f else 0.010f
        val idleBreath = sin(anim.timeSec * breathRate) * breathAmp
        val sitDrop = anim.sitWeight * 0.032f + anim.napWeight * 0.018f
        val happySpin = if (anim.happyTime > 0f) {
            val p = 1f - (anim.happyTime / Mascot3DScene.HAPPY_DURATION_SEC)
            sin(p * PI.toFloat()) * 16f
        } else 0f

        val yawShareFromHead = if (hasHeadBone) anim.headYawDeg * 0.25f else anim.headYawDeg * 0.65f
        val yawShareFromTouch = if (hasHeadBone) anim.touchLookYawDeg * 0.35f else anim.touchLookYawDeg
        val totalYaw = anim.currentYawDeg + happySpin + yawShareFromHead + yawShareFromTouch

        val (scaleXZ, scaleY) = computeVolumePreservingScale(anim, hopOffset)

        Matrix.setIdentityM(rootMatrix, 0)
        Matrix.translateM(rootMatrix, 0, shakeX, -0.47f - sitDrop + hopOffset + walkBob + idleBreath, 0f)
        Matrix.rotateM(rootMatrix, 0, totalYaw, 0f, 1f, 0f)
        Matrix.scaleM(rootMatrix, 0, scaleXZ, scaleY, scaleXZ)
        tm.setTransform(tm.getInstance(wrapperRootEntity), rootMatrix)

        // Hip-level tilt pivot: upper-body lean toward touch/drag & expressive head-nod feel
        val walkRoll = if (style == BubbleStyle.PENGUIN) {
            anim.walkSpeedNorm * sin(anim.walkPhase) * 8.5f
        } else {
            anim.walkSpeedNorm * sin(anim.walkPhase) * 3.8f
        }
        val walkPitch = anim.walkSpeedNorm * 4.5f - anim.sitWeight * 5.0f
        val speakNod = anim.speakWeight * sin(anim.timeSec * 11f) * (1.8f + anim.speakCadence * 2.8f)

        val headPitchShare = if (hasHeadBone) anim.headPitchDeg * 0.25f else anim.headPitchDeg * 0.72f + speakNod
        val headRollShare = if (hasHeadBone) anim.headRollDeg * 0.30f else anim.headRollDeg * 0.85f
        val touchPitchShare = if (hasHeadBone) anim.touchTiltPitchDeg * 0.45f else anim.touchTiltPitchDeg
        val touchRollShare = if (hasHeadBone) anim.touchTiltRollDeg * 0.45f else anim.touchTiltRollDeg

        val totalPitch = walkPitch + anim.dragPitchDeg + headPitchShare + touchPitchShare
        val totalRoll = walkRoll + anim.dragTiltDeg + headRollShare + touchRollShare

        Matrix.setIdentityM(tiltMatrix, 0)
        Matrix.translateM(tiltMatrix, 0, 0f, PIVOT_HIP_Y, 0f)
        if (totalPitch != 0f) Matrix.rotateM(tiltMatrix, 0, totalPitch, 1f, 0f, 0f)
        if (totalRoll != 0f) Matrix.rotateM(tiltMatrix, 0, totalRoll, 0f, 0f, 1f)
        tm.setTransform(tm.getInstance(tiltPivotEntity), tiltMatrix)

        tm.commitLocalTransformTransaction()

        if (hasClips) {
            animator.updateBoneMatrices()
        }
    }

    fun destroy() {
        val tm = engine.transformManager
        if (tm.hasComponent(tiltPivotEntity)) {
            tm.destroy(tiltPivotEntity)
        }
        EntityManager.get().destroy(tiltPivotEntity)
        if (tm.hasComponent(wrapperRootEntity)) {
            tm.destroy(wrapperRootEntity)
        }
        EntityManager.get().destroy(wrapperRootEntity)
    }

    private fun applyEmbeddedClips(anim: Mascot3DAnimState) {
        val primaryClip = when {
            anim.happyTime > 0f && clipIndices.containsKey(ClipSlot.HAPPY) -> ClipSlot.HAPPY
            anim.waveWeight > 0.35f && clipIndices.containsKey(ClipSlot.WAVE) -> ClipSlot.WAVE
            anim.napWeight > 0.45f && clipIndices.containsKey(ClipSlot.NAP) -> ClipSlot.NAP
            anim.sitWeight > 0.45f && clipIndices.containsKey(ClipSlot.SIT) -> ClipSlot.SIT
            anim.walkSpeedNorm > 1.25f && clipIndices.containsKey(ClipSlot.TROT) -> ClipSlot.TROT
            anim.walkSpeedNorm > 0.08f && clipIndices.containsKey(ClipSlot.WALK) -> ClipSlot.WALK
            anim.speakWeight > 0.35f && clipIndices.containsKey(ClipSlot.SPEAK) -> ClipSlot.SPEAK
            clipIndices.containsKey(ClipSlot.IDLE) -> ClipSlot.IDLE
            else -> null
        }
        val idx = primaryClip?.let { clipIndices[it] } ?: 0
        val duration = max(0.1f, animator.getAnimationDuration(idx))
        animator.applyAnimation(idx, anim.timeSec % duration)
    }

    private fun composeNodeRotation(
        slot: RigSlot,
        rx: Float,
        ry: Float,
        rz: Float,
        useCurrentAsBase: Boolean
    ) {
        if (rx == 0f && ry == 0f && rz == 0f) return
        val entity = slotEntities[slot] ?: return
        val tm = engine.transformManager
        if (!tm.hasComponent(entity)) return
        val inst = tm.getInstance(entity)
        val base = if (useCurrentAsBase) {
            tm.getTransform(inst, tmpMatrix)
            tmpMatrix
        } else {
            restTransforms[slot] ?: return
        }
        Matrix.setIdentityM(deltaMatrix, 0)
        if (ry != 0f) Matrix.rotateM(deltaMatrix, 0, ry, 0f, 1f, 0f)
        if (rx != 0f) Matrix.rotateM(deltaMatrix, 0, rx, 1f, 0f, 0f)
        if (rz != 0f) Matrix.rotateM(deltaMatrix, 0, rz, 0f, 0f, 1f)
        Matrix.multiplyMM(composedMatrix, 0, base, 0, deltaMatrix, 0)
        tm.setTransform(inst, composedMatrix)
    }

    private fun composeNodeScale(
        slot: RigSlot,
        sx: Float,
        sy: Float,
        sz: Float,
        useCurrentAsBase: Boolean
    ) {
        if (sx == 1f && sy == 1f && sz == 1f) return
        val entity = slotEntities[slot] ?: return
        val tm = engine.transformManager
        if (!tm.hasComponent(entity)) return
        val inst = tm.getInstance(entity)
        val base = if (useCurrentAsBase) {
            tm.getTransform(inst, tmpMatrix)
            tmpMatrix
        } else {
            restTransforms[slot] ?: return
        }
        Matrix.setIdentityM(deltaMatrix, 0)
        Matrix.scaleM(deltaMatrix, 0, sx, sy, sz)
        Matrix.multiplyMM(composedMatrix, 0, base, 0, deltaMatrix, 0)
        tm.setTransform(inst, composedMatrix)
    }

    companion object {
        private const val PIVOT_HIP_Y = 0.24f

        /**
         * Computes `(scaleXZ, scaleY)` preserving approximate volume (`scaleXZ^2 * scaleY = 1`)
         * within safe plush bounds `[0.76, 1.26]`.
         */
        fun computeVolumePreservingScale(
            anim: Mascot3DAnimState,
            hopOffset: Float
        ): Pair<Float, Float> {
            val stretchFromHop = (hopOffset * 0.42f).coerceIn(-0.04f, 0.10f)
            val sitSquash = anim.sitWeight * 0.04f
            val rawScaleY = 1f + anim.springSquash + stretchFromHop - sitSquash
            val scaleY = rawScaleY.coerceIn(0.76f, 1.26f)
            val scaleXZ = 1f / sqrt(scaleY)
            return scaleXZ to scaleY
        }
    }
}

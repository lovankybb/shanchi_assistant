package com.shanchi.assistant.service.threed

import android.content.res.AssetManager
import com.shanchi.assistant.core.model.BubbleStyle
import java.util.Locale
import kotlin.math.max

/**
 * Contract for `.glb` mascot assets loaded via Google Filament + gltfio.
 */
internal object GlbMascotSpec {

    const val ASSET_DIR = "mascots"

    enum class RigSlot(vararg val aliases: String) {
        ROOT("root", "mascot_root", "armature", "skeleton"),
        BODY("body", "torso", "chest", "pelvis"),
        HEAD("head", "neck", "head_bone"),
        EAR_L("ear_l", "ear.l", "left_ear", "leftear", "frill_l", "frill.l"),
        EAR_R("ear_r", "ear.r", "right_ear", "rightear", "frill_r", "frill.r"),
        ARM_L("arm_l", "arm.l", "left_arm", "leftarm", "flipper_l", "flipper.l", "wing_l"),
        ARM_R("arm_r", "arm.r", "right_arm", "rightarm", "flipper_r", "flipper.r", "wing_r"),
        LEG_FL("leg_fl", "leg_fl.l", "front_leg_l", "leg_l", "leg.l", "foot_l", "foot.l"),
        LEG_FR("leg_fr", "leg_fr.r", "front_leg_r", "leg_r", "leg.r", "foot_r", "foot.r"),
        LEG_BL("leg_bl", "back_leg_l", "hind_leg_l"),
        LEG_BR("leg_br", "back_leg_r", "hind_leg_r"),
        TAIL("tail", "tail_root"),
        EYE_L("eye_l", "eye.l", "left_eye", "lefteye"),
        EYE_R("eye_r", "eye.r", "right_eye", "righteye"),
        JAW("jaw", "mouth", "beak_lower", "tongue")
    }

    enum class ClipSlot(vararg val aliases: String) {
        IDLE("idle", "stand", "breathe"),
        WALK("walk", "stroll"),
        TROT("trot", "run", "jog"),
        SIT("sit", "rest", "sit_rest"),
        NAP("nap", "sleep"),
        WAVE("wave", "greet", "wave_greet"),
        HAPPY("happy", "jump", "celebrate"),
        SPEAK("speak", "talk")
    }

    data class NormalizationTransform(
        val scale: Float,
        val offsetX: Float,
        val offsetY: Float,
        val offsetZ: Float
    )

    fun assetPathFor(style: BubbleStyle): String? = when (style) {
        BubbleStyle.CORGI -> "$ASSET_DIR/corgi.glb"
        BubbleStyle.PENGUIN -> "$ASSET_DIR/penguin.glb"
        BubbleStyle.RABBIT -> "$ASSET_DIR/rabbit.glb"
        BubbleStyle.IGUANA -> "$ASSET_DIR/iguana.glb"
        BubbleStyle.SIRI_ORB -> null
    }

    fun hasGlbAsset(assets: AssetManager, style: BubbleStyle): Boolean {
        val path = assetPathFor(style) ?: return false
        val fileName = path.substringAfterLast('/')
        val entries = runCatching { assets.list(ASSET_DIR) }.getOrNull() ?: return false
        return entries.contains(fileName)
    }

    fun matchRigSlot(nodeName: String?): RigSlot? {
        val normalized = normalizeName(nodeName) ?: return null
        return RigSlot.entries.firstOrNull { slot ->
            slot.aliases.any { alias -> normalized == alias || normalized.endsWith(":$alias") }
        }
    }

    fun matchClipSlot(clipName: String?): ClipSlot? {
        val normalized = normalizeName(clipName) ?: return null
        return ClipSlot.entries.firstOrNull { slot ->
            slot.aliases.any { alias -> normalized == alias || normalized.contains(alias) }
        }
    }

    /**
     * Computes uniform scale & translation so any `.glb` bounding box sits centered at (0, 0, 0)
     * with bottom at `y = 0` and max extent fitting cleanly inside the mascot camera target height.
     */
    fun computeNormalization(
        center: FloatArray,
        halfExtent: FloatArray,
        targetHeight: Float = 0.98f
    ): NormalizationTransform {
        val fullHeight = max(1e-4f, halfExtent[1] * 2f)
        val fullWidth = max(1e-4f, halfExtent[0] * 2f)
        val fullDepth = max(1e-4f, halfExtent[2] * 2f)
        val dominantSpan = max(fullHeight, max(fullWidth * 0.95f, fullDepth * 0.95f))
        val scale = (targetHeight / dominantSpan).coerceIn(0.001f, 1000f)

        val minY = center[1] - halfExtent[1]
        return NormalizationTransform(
            scale = scale,
            offsetX = -center[0] * scale,
            offsetY = -minY * scale,
            offsetZ = -center[2] * scale
        )
    }

    private fun normalizeName(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (trimmed.isEmpty()) return null
        return trimmed.replace('-', '_').replace(' ', '_')
    }
}

package com.shanchi.assistant.service.threed

import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.service.threed.GlbMascotSpec.ClipSlot
import com.shanchi.assistant.service.threed.GlbMascotSpec.RigSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlbMascotSpecTest {

    @Test
    fun `assetPathFor maps four animal styles and returns null for Siri Orb`() {
        assertEquals("mascots/corgi.glb", GlbMascotSpec.assetPathFor(BubbleStyle.CORGI))
        assertEquals("mascots/penguin.glb", GlbMascotSpec.assetPathFor(BubbleStyle.PENGUIN))
        assertEquals("mascots/rabbit.glb", GlbMascotSpec.assetPathFor(BubbleStyle.RABBIT))
        assertEquals("mascots/iguana.glb", GlbMascotSpec.assetPathFor(BubbleStyle.IGUANA))
        assertNull(GlbMascotSpec.assetPathFor(BubbleStyle.SIRI_ORB))
    }

    @Test
    fun `matchRigSlot resolves common Blender and AI rig aliases`() {
        assertEquals(RigSlot.HEAD, GlbMascotSpec.matchRigSlot("Head"))
        assertEquals(RigSlot.HEAD, GlbMascotSpec.matchRigSlot("Armature:head_bone"))
        assertEquals(RigSlot.EAR_L, GlbMascotSpec.matchRigSlot("ear.L"))
        assertEquals(RigSlot.EAR_R, GlbMascotSpec.matchRigSlot("Right-Ear"))
        assertEquals(RigSlot.EAR_L, GlbMascotSpec.matchRigSlot("frill_l"))
        assertEquals(RigSlot.ARM_L, GlbMascotSpec.matchRigSlot("flipper_l"))
        assertEquals(RigSlot.ARM_R, GlbMascotSpec.matchRigSlot("wing_r"))
        assertEquals(RigSlot.EYE_L, GlbMascotSpec.matchRigSlot("left eye"))
        assertEquals(RigSlot.JAW, GlbMascotSpec.matchRigSlot("beak_lower"))
        assertNull(GlbMascotSpec.matchRigSlot("Camera"))
        assertNull(GlbMascotSpec.matchRigSlot("   "))
    }

    @Test
    fun `matchClipSlot resolves embedded animation clip names`() {
        assertEquals(ClipSlot.IDLE, GlbMascotSpec.matchClipSlot("Idle_Loop"))
        assertEquals(ClipSlot.WALK, GlbMascotSpec.matchClipSlot("Corgi_Walk"))
        assertEquals(ClipSlot.TROT, GlbMascotSpec.matchClipSlot("run_fast"))
        assertEquals(ClipSlot.NAP, GlbMascotSpec.matchClipSlot("sleep_pose"))
        assertEquals(ClipSlot.WAVE, GlbMascotSpec.matchClipSlot("wave_greet"))
        assertEquals(ClipSlot.SPEAK, GlbMascotSpec.matchClipSlot("talk"))
        assertNull(GlbMascotSpec.matchClipSlot("t_pose_calibration"))
    }

    @Test
    fun `computeNormalization grounds minY to zero and scales proportionally`() {
        // E.g. a 200-unit tall Blender/cm mesh offset from origin
        val norm = GlbMascotSpec.computeNormalization(
            center = floatArrayOf(10f, 50f, -4f),
            halfExtent = floatArrayOf(40f, 100f, 35f),
            targetHeight = 1.0f
        )
        assertEquals(0.005f, norm.scale, 1e-6f)
        // Center X/Z maps to 0
        assertEquals(-10f * 0.005f, norm.offsetX, 1e-5f)
        assertEquals(4f * 0.005f, norm.offsetZ, 1e-5f)
        // Original minY = 50 - 100 = -50 -> after scale + offsetY must be 0
        val transformedMinY = -50f * norm.scale + norm.offsetY
        assertEquals(0f, transformedMinY, 1e-5f)
        assertTrue(norm.scale > 0f)
    }
}

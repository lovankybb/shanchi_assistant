package com.shanchi.assistant.service.threed

import com.shanchi.assistant.service.BubbleMode
import com.shanchi.assistant.service.LivelyBehavior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Mascot3DSimulationTest {

    @Test
    fun `calm idle detection becomes true after sustained nap or sit`() {
        val sim = Mascot3DSimulation(randomFloat = { 0.5f })
        val napInput = Mascot3DControlInput(
            mode = BubbleMode.IDLE,
            behavior = LivelyBehavior.NAP
        )
        assertFalse(sim.isCalmIdle(napInput))

        repeat(60) {
            sim.step(0.05f, napInput)
        }
        assertTrue(sim.isCalmIdle(napInput))
        assertFalse(sim.isCalmIdle(napInput.copy(pressed = true)))
        assertFalse(sim.isCalmIdle(napInput.copy(touchActive = true)))
        assertFalse(sim.isCalmIdle(napInput.copy(mode = BubbleMode.LISTENING)))
    }

    @Test
    fun `listening mode triggers alert hop and cyan accent blend`() {
        val sim = Mascot3DSimulation(randomFloat = { 0.5f })
        sim.triggerAlert()
        var state = Mascot3DAnimState()
        repeat(15) {
            state = sim.step(0.02f, Mascot3DControlInput(mode = BubbleMode.LISTENING, audioLevel = 0.8f))
        }
        assertTrue(state.listenWeight > 0.8f)
        assertTrue(state.audioLevel > 0.5f)
        assertTrue(state.alertTime > 0f)
        assertTrue(Mascot3DScene.computeHopOffset(state) > 0f)
    }

    @Test
    fun `speaking mode produces rhythmic speak cadence and happy trigger sets duration`() {
        val sim = Mascot3DSimulation(randomFloat = { 0.5f })
        sim.triggerHappy()
        val state = sim.step(0.02f, Mascot3DControlInput(mode = BubbleMode.SPEAKING))
        assertTrue(state.happyTime > 0.7f)
        assertTrue(state.speakWeight > 0f)

        var maxCadence = 0f
        repeat(30) {
            val s = sim.step(0.02f, Mascot3DControlInput(mode = BubbleMode.SPEAKING))
            if (s.speakCadence > maxCadence) maxCadence = s.speakCadence
        }
        assertTrue("Expected positive synthetic speak cadence", maxCadence > 0.2f)
    }

    @Test
    fun `error mode produces bounded shake offset and zero when idle`() {
        val sim = Mascot3DSimulation(randomFloat = { 0.5f })
        val idleState = sim.step(0.016f, Mascot3DControlInput(mode = BubbleMode.IDLE))
        assertEquals(0f, Mascot3DScene.computeErrorShakeX(idleState), 1e-6f)

        var errState = idleState
        repeat(5) {
            errState = sim.step(0.016f, Mascot3DControlInput(mode = BubbleMode.ERROR))
        }
        assertTrue(errState.errorWeight > 0.4f)
        assertTrue(kotlin.math.abs(Mascot3DScene.computeErrorShakeX(errState)) > 0f)
    }

    @Test
    fun `spring1d overshoots target then converges`() {
        val spring = Spring1D(omega = 16.5f, dampingRatio = 0.40f)
        var maxValue = 0f
        repeat(45) {
            val v = spring.step(target = 1.0f, dtSec = 0.016f)
            if (v > maxValue) maxValue = v
        }
        assertTrue("Expected underdamped overshoot above 1.0, got $maxValue", maxValue > 1.15f)
        repeat(120) {
            spring.step(target = 1.0f, dtSec = 0.016f)
        }
        assertEquals(1.0f, spring.value, 0.01f)
    }

    @Test
    fun `landing settle squashes then rebounds with volume preserving scale`() {
        val sim = Mascot3DSimulation(randomFloat = { 0.5f })
        sim.triggerLandingSettle()

        var minSquash = 0f
        var maxSquash = 0f
        repeat(45) {
            val s = sim.step(0.016f, Mascot3DControlInput())
            if (s.springSquash < minSquash) minSquash = s.springSquash
            if (s.springSquash > maxSquash) maxSquash = s.springSquash
            val (sx, sy) = GlbRigAnimator.computeVolumePreservingScale(s, Mascot3DScene.computeHopOffset(s))
            assertTrue("scaleY out of bounds: $sy", sy in 0.76f..1.26f)
            assertEquals(1.0f, sx * sx * sy, 1e-4f)
        }
        assertTrue("Expected initial compression squash < -0.05, got $minSquash", minSquash < -0.05f)
        assertTrue("Expected elastic rebound > 0.01, got $maxSquash", maxSquash > 0.01f)
    }

    @Test
    fun `touch focus tilts and turns toward finger then returns to neutral`() {
        val sim = Mascot3DSimulation(randomFloat = { 0.5f })
        var touched = Mascot3DAnimState()
        repeat(20) {
            touched = sim.step(
                0.016f,
                Mascot3DControlInput(touchNormX = 0.9f, touchNormY = -0.8f, touchActive = true)
            )
        }
        // Touching top-right (+X, -Y) tilts right (negative Z roll), turns right (+Y yaw), looks up (negative X pitch)
        assertTrue("Expected right lean (rz < 0), got ${touched.touchTiltRollDeg}", touched.touchTiltRollDeg < -5f)
        assertTrue("Expected right turn (ry > 0), got ${touched.touchLookYawDeg}", touched.touchLookYawDeg > 8f)
        assertTrue("Expected upward pitch (rx < 0), got ${touched.touchTiltPitchDeg}", touched.touchTiltPitchDeg < -4f)

        var released = touched
        repeat(80) {
            released = sim.step(0.016f, Mascot3DControlInput(touchActive = false))
        }
        assertEquals(0f, released.touchTiltRollDeg, 0.3f)
        assertEquals(0f, released.touchLookYawDeg, 0.3f)
        assertEquals(0f, released.touchTiltPitchDeg, 0.3f)
    }

    @Test
    fun `vertical drag velocity drives dragPitchDeg`() {
        val sim = Mascot3DSimulation(randomFloat = { 0.5f })
        var state = Mascot3DAnimState()
        repeat(10) {
            state = sim.step(
                0.016f,
                Mascot3DControlInput(dragging = true, dragVelX = 12f, dragVelY = -18f)
            )
        }
        assertTrue("Expected positive pitch lag when lifting upward", state.dragPitchDeg > 3f)
        assertTrue("Expected negative Z roll when dragging right", state.dragTiltDeg < -3f)
    }
}

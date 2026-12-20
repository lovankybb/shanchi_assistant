package com.shanchi.assistant.service.threed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class MeshBuilder3DTest {

    @Test
    fun `ellipsoidData valid structure unit normals and outward CCW winding`() {
        val variants = listOf(
            MeshBuilder3D.ellipsoidData(1f, 1f, 1f),
            MeshBuilder3D.ellipsoidData(0.8f, 1.1f, 0.7f, topTaper = 0.72f, flatBottom = 0.08f),
            MeshBuilder3D.ellipsoidData(1f, 1f, 1f, latSegs = 14, lonSegs = 20, topTaper = 0.92f, flatBottom = 0.25f)
        )
        for (mesh in variants) {
            assertBasicMeshValidity(mesh)
            assertUnitNormals(mesh)
            assertOutwardFromPoint(mesh, refX = 0f, refY = 0.1f, refZ = 0f, minVertexDot = 0.05f)
            assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)
        }
    }

    @Test
    fun `capsuleData valid structure unit normals and outward CCW winding`() {
        val mesh = MeshBuilder3D.capsuleData(radius = 0.32f, halfLength = 0.55f)
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertOutwardFromCapsuleAxis(mesh, halfLength = 0.55f)
        assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)
    }

    @Test
    fun `taperedEarData is closed with outward CCW winding`() {
        val variants = listOf(
            MeshBuilder3D.taperedEarData(rx = 0.24f, rz = 0.14f, height = 0.54f, bendZ = 0.04f),
            MeshBuilder3D.taperedEarData(rx = 0.18f, rz = 0.11f, height = 0.72f, bendZ = 0.06f),
            MeshBuilder3D.taperedEarData(rx = 0.20f, rz = 0.12f, height = 0.50f, bendZ = 0f)
        )
        val bends = listOf(0.04f, 0.06f, 0f)
        val heights = listOf(0.54f, 0.72f, 0.50f)

        variants.forEachIndexed { idx, mesh ->
            val h = heights[idx]
            val bz = bends[idx]
            assertBasicMeshValidity(mesh)
            assertUnitNormals(mesh)
            assertOutwardFromPoint(mesh, refX = 0f, refY = h * 0.5f, refZ = bz * 0.25f, minVertexDot = 0.2f)
            assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)

            // Verify closed bottom center (0, 0, 0) and closed apex (0, height, bendZ)
            var hasBottomCenter = false
            var hasTipApex = false
            for (v in 0 until mesh.vertices.size / 6) {
                val x = mesh.vertices[v * 6]
                val y = mesh.vertices[v * 6 + 1]
                val z = mesh.vertices[v * 6 + 2]
                if (abs(x) < 1e-5f && abs(y) < 1e-5f && abs(z) < 1e-5f) hasBottomCenter = true
                if (abs(x) < 1e-5f && abs(y - h) < 1e-5f && abs(z - bz) < 1e-5f) hasTipApex = true
            }
            assertTrue("Bottom center cap vertex missing", hasBottomCenter)
            assertTrue("Tip apex vertex missing", hasTipApex)
        }
    }

    @Test
    fun `penguinBeakData is closed superellipse with outward CCW winding`() {
        val length = 0.18f
        val mesh = MeshBuilder3D.penguinBeakData(width = 0.14f, height = 0.11f, length = length)
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertOutwardFromPoint(mesh, refX = 0f, refY = -0.01f, refZ = length * 0.45f, minVertexDot = 0.2f)
        assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)

        var hasBackCenter = false
        var hasTipApex = false
        for (v in 0 until mesh.vertices.size / 6) {
            val x = mesh.vertices[v * 6]
            val y = mesh.vertices[v * 6 + 1]
            val z = mesh.vertices[v * 6 + 2]
            if (abs(x) < 1e-5f && abs(y) < 1e-5f && abs(z) < 1e-5f) hasBackCenter = true
            if (abs(x) < 1e-5f && abs(y + 0.02f) < 1e-5f && abs(z - length) < 1e-5f) hasTipApex = true
        }
        assertTrue("Back base cap center missing", hasBackCenter)
        assertTrue("Tip apex missing", hasTipApex)
    }

    @Test
    fun `penguinEggBodyData silhouette neck groove seam and outward CCW winding`() {
        val height = 0.94f
        val mesh = MeshBuilder3D.penguinEggBodyData(
            rx = 0.40f,
            height = height,
            rz = 0.36f,
            neckYNorm = 0.62f,
            neckGrooveDepth = 0.032f,
            seamDepth = 0.008f
        )
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertOutwardFromPoint(mesh, refX = 0f, refY = height * 0.5f, refZ = 0f, minVertexDot = 0.1f)
        assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)

        // Verify bounds: y in [0, height], closed poles at top and bottom, belly wider than upper head
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var bellyMaxX = 0f
        var upperHeadMaxX = 0f
        var frontSeamZ = 0f
        var backZ = 0f
        for (v in 0 until mesh.vertices.size / 6) {
            val x = mesh.vertices[v * 6]
            val y = mesh.vertices[v * 6 + 1]
            val z = mesh.vertices[v * 6 + 2]
            minY = min(minY, y)
            maxY = max(maxY, y)
            val yNorm = y / height
            if (yNorm in 0.30f..0.48f) bellyMaxX = max(bellyMaxX, abs(x))
            if (yNorm in 0.72f..0.84f) upperHeadMaxX = max(upperHeadMaxX, abs(x))
            if (yNorm in 0.38f..0.48f && abs(x) < 0.01f) {
                if (z > 0f) frontSeamZ = max(frontSeamZ, z)
                if (z < 0f) backZ = max(backZ, abs(z))
            }
        }
        assertEquals(0f, minY, 1e-4f)
        assertEquals(height, maxY, 1e-4f)
        assertTrue("Belly should be wider than upper head dome", bellyMaxX > upperHeadMaxX)
        assertTrue("Front vertical seam should indent +Z slightly relative to back -Z", frontSeamZ < backZ)
    }

    @Test
    fun `iguanaFrillData has 3 distinct lobes and outward CCW winding`() {
        val width = 0.28f
        val height = 0.36f
        val mesh = MeshBuilder3D.iguanaFrillData(width = width, height = height, thickness = 0.075f)
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertOutwardFromPoint(mesh, refX = 0f, refY = 0f, refZ = 0f, minVertexDot = 0.05f)
        assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)

        var topLobeMaxX = 0f
        var midLobeMaxX = 0f
        var botLobeMaxX = 0f
        var upperValleyMaxX = 0f
        var lowerValleyMaxX = 0f
        for (v in 0 until mesh.vertices.size / 6) {
            val x = mesh.vertices[v * 6]
            val y = mesh.vertices[v * 6 + 1]
            val yn = y / height
            if (yn in 0.48f..0.64f) topLobeMaxX = max(topLobeMaxX, x)
            if (yn in -0.10f..0.10f) midLobeMaxX = max(midLobeMaxX, x)
            if (yn in -0.64f..-0.48f) botLobeMaxX = max(botLobeMaxX, x)
            if (yn in 0.24f..0.36f) upperValleyMaxX = max(upperValleyMaxX, x)
            if (yn in -0.36f..-0.24f) lowerValleyMaxX = max(lowerValleyMaxX, x)
        }
        assertTrue("Top lobe ($topLobeMaxX) should protrude beyond upper valley ($upperValleyMaxX)", topLobeMaxX > upperValleyMaxX + 0.02f)
        assertTrue("Bottom lobe ($botLobeMaxX) should protrude beyond lower valley ($lowerValleyMaxX)", botLobeMaxX > lowerValleyMaxX + 0.02f)
        assertTrue("Middle lobe ($midLobeMaxX) should be largest lobe", midLobeMaxX > topLobeMaxX && midLobeMaxX > botLobeMaxX)
    }

    @Test
    fun `fourPointStarData valid geometry and outward CCW winding`() {
        val mesh = MeshBuilder3D.fourPointStarData(outerRadius = 0.030f, innerRadius = 0.010f, thickness = 0.008f)
        assertBasicMeshValidity(mesh)
        assertEquals(10, mesh.vertices.size / 6)
        assertEquals(48, mesh.indices.size)
        assertUnitNormals(mesh)
        assertOutwardFromPoint(mesh, refX = 0f, refY = 0f, refZ = 0f, minVertexDot = 0.05f)
        assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)
    }

    @Test
    fun `torusData face normals point away from major circle centerline`() {
        val majorR = 0.66f
        val minorR = 0.036f
        val mesh = MeshBuilder3D.torusData(majorRadius = majorR, minorRadius = minorR)
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertTrue("Expected positive signed volume", computeSignedVolume(mesh) > 0.0)

        forEachTriangle(mesh) { p0, p1, p2, n0, n1, n2 ->
            val fn = faceNormal(p0, p1, p2)
            val fnLen = length(fn)
            assertTrue("Degenerate torus triangle found", fnLen > 1e-8f)

            val cx = (p0[0] + p1[0] + p2[0]) / 3f
            val cy = (p0[1] + p1[1] + p2[1]) / 3f
            val cz = (p0[2] + p1[2] + p2[2]) / 3f
            val horiz = hypot(cx, cz)
            assertTrue(horiz > 1e-5f)
            val mx = majorR * (cx / horiz)
            val mz = majorR * (cz / horiz)
            val out = floatArrayOf(cx - mx, cy, cz - mz)

            assertTrue("Torus face normal must point away from major circle", dot(fn, out) > 0f)
            assertTrue("Torus face normal must agree with vertex normal 0", dot(fn, n0) > 0f)
            assertTrue("Torus face normal must agree with vertex normal 1", dot(fn, n1) > 0f)
            assertTrue("Torus face normal must agree with vertex normal 2", dot(fn, n2) > 0f)
        }
    }

    @Test
    fun `unitXZQuadData valid structure unit normals and upward winding`() {
        val mesh = MeshBuilder3D.unitXZQuadData()
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        forEachTriangle(mesh) { p0, p1, p2, n0, n1, n2 ->
            val fn = faceNormal(p0, p1, p2)
            assertTrue("unitXZQuad face normal must point +Y", fn[1] > 0f)
            assertTrue(dot(fn, n0) > 0.99f)
            assertTrue(dot(fn, n1) > 0.99f)
            assertTrue(dot(fn, n2) > 0.99f)
        }
    }

    @Test
    fun `webbedFootData is closed watertight 3-toed mesh with positive signed volume`() {
        val length = 0.18f
        val mesh = MeshBuilder3D.webbedFootData(width = 0.14f, height = 0.05f, length = length)
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertFaceNormalsAgreeWithVertexNormals(mesh, minDot = 0.2f)
        val volume = computeSignedVolume(mesh)
        assertTrue("Expected positive signed volume for webbedFoot, got $volume", volume > 0.0)

        var minZ = Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var leftToeReach = 0f
        var midToeReach = 0f
        var rightToeReach = 0f
        for (v in 0 until mesh.vertices.size / 6) {
            val x = mesh.vertices[v * 6]
            val z = mesh.vertices[v * 6 + 2]
            minZ = min(minZ, z)
            maxZ = max(maxZ, z)
            if (x < -0.04f) leftToeReach = max(leftToeReach, z)
            if (abs(x) < 0.02f) midToeReach = max(midToeReach, z)
            if (x > 0.04f) rightToeReach = max(rightToeReach, z)
        }
        assertEquals(0f, minZ, 0.01f)
        assertEquals(length, maxZ, 0.01f)
        assertTrue("Left toe should fan forward", leftToeReach > length * 0.7f)
        assertTrue("Middle toe should reach forward", midToeReach > length * 0.95f)
        assertTrue("Right toe should fan forward", rightToeReach > length * 0.7f)
    }

    @Test
    fun `smileArcData wShape and single U-curve have matching normals and positive signed volume`() {
        for (wShape in listOf(true, false)) {
            val mesh = MeshBuilder3D.smileArcData(
                halfWidth = 0.12f,
                dropHeight = 0.042f,
                tubeRadius = 0.013f,
                wShape = wShape
            )
            assertBasicMeshValidity(mesh)
            assertUnitNormals(mesh)
            assertFaceNormalsAgreeWithVertexNormals(mesh, minDot = 0.2f)
            val volume = computeSignedVolume(mesh)
            assertTrue("Expected positive signed volume for smileArc(wShape=$wShape), got $volume", volume > 0.0)
        }
    }

    @Test
    fun `yCleftData has matching normals and positive signed volume`() {
        val mesh = MeshBuilder3D.yCleftData(halfWidth = 0.052f, stemHeight = 0.045f, tubeRadius = 0.009f)
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertFaceNormalsAgreeWithVertexNormals(mesh, minDot = 0.2f)
        val volume = computeSignedVolume(mesh)
        assertTrue("Expected positive signed volume for yCleft, got $volume", volume > 0.0)
    }

    @Test
    fun `taperedLimbData flipper and lopEar have outward CCW winding and positive volume`() {
        val variants = listOf(
            MeshBuilder3D.taperedLimbData(
                rx = 0.095f, rz = 0.155f, length = 0.38f,
                rootScale = 0.92f, midBulge = 0.38f, curveX = -0.055f, curveZ = 0.02f
            ),
            MeshBuilder3D.taperedLimbData(
                rx = 0.155f, rz = 0.086f, length = 0.56f,
                rootScale = 0.52f, midBulge = 0.86f, curveX = 0.045f, curveZ = 0.045f
            )
        )
        for (mesh in variants) {
            assertBasicMeshValidity(mesh)
            assertUnitNormals(mesh)
            assertFaceNormalsAgreeWithVertexNormals(mesh, minDot = 0.15f)
            val volume = computeSignedVolume(mesh)
            assertTrue("Expected positive signed volume for taperedLimb, got $volume", volume > 0.0)
        }
    }

    @Test
    fun `heartData has outward CCW winding and positive signed volume`() {
        val mesh = MeshBuilder3D.heartData(size = 0.065f, thickness = 0.022f)
        assertBasicMeshValidity(mesh)
        assertUnitNormals(mesh)
        assertFaceNormalsAgreeWithVertexNormals(mesh, minDot = 0.15f)
        val volume = computeSignedVolume(mesh)
        assertTrue("Expected positive signed volume for heart, got $volume", volume > 0.0)
    }

    @Test
    fun `questionMarkHookData and sleepZData have valid geometry and positive signed volume`() {
        val qMesh = MeshBuilder3D.questionMarkHookData(scale = 0.11f, tubeRadius = 0.018f)
        assertBasicMeshValidity(qMesh)
        assertUnitNormals(qMesh)
        assertFaceNormalsAgreeWithVertexNormals(qMesh, minDot = 0.15f)
        assertTrue("Expected positive volume for questionMarkHook", computeSignedVolume(qMesh) > 0.0)

        val zMesh = MeshBuilder3D.sleepZData(width = 0.080f, height = 0.098f, tubeRadius = 0.015f)
        assertBasicMeshValidity(zMesh)
        assertUnitNormals(zMesh)
        assertFaceNormalsAgreeWithVertexNormals(zMesh, minDot = 0.15f)
        assertTrue("Expected positive volume for sleepZ", computeSignedVolume(zMesh) > 0.0)
    }

    // -------------------------------------------------------------------------
    // Geometry Verification Helpers
    // -------------------------------------------------------------------------

    private fun assertBasicMeshValidity(mesh: MeshData) {
        assertTrue("Vertices must not be empty", mesh.vertices.isNotEmpty())
        assertTrue("Indices must not be empty", mesh.indices.isNotEmpty())
        assertEquals("Vertex array length must be a multiple of 6", 0, mesh.vertices.size % 6)
        assertEquals("Index count must be a multiple of 3", 0, mesh.indices.size % 3)

        val vertCount = mesh.vertices.size / 6
        for (f in mesh.vertices) {
            assertTrue("Vertex float must be finite, got $f", f.isFinite())
        }
        for (idx in mesh.indices) {
            val i = idx.toInt() and 0xFFFF
            assertTrue("Index $i out of bounds [0, $vertCount)", i in 0 until vertCount)
        }
    }

    private fun assertUnitNormals(mesh: MeshData) {
        val vertCount = mesh.vertices.size / 6
        for (v in 0 until vertCount) {
            val nx = mesh.vertices[v * 6 + 3]
            val ny = mesh.vertices[v * 6 + 4]
            val nz = mesh.vertices[v * 6 + 5]
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            assertTrue("Vertex $v normal length $len outside [0.99, 1.01]", len in 0.99f..1.01f)
        }
    }

    private fun assertOutwardFromPoint(
        mesh: MeshData,
        refX: Float,
        refY: Float,
        refZ: Float,
        minVertexDot: Float
    ) {
        forEachTriangle(mesh) { p0, p1, p2, n0, n1, n2 ->
            val fn = faceNormal(p0, p1, p2)
            val fnLen = length(fn)
            if (fnLen > 1e-9f) {
                val fnUnit = floatArrayOf(fn[0] / fnLen, fn[1] / fnLen, fn[2] / fnLen)
                val cx = (p0[0] + p1[0] + p2[0]) / 3f - refX
                val cy = (p0[1] + p1[1] + p2[1]) / 3f - refY
                val cz = (p0[2] + p1[2] + p2[2]) / 3f - refZ
                val outDot = fnUnit[0] * cx + fnUnit[1] * cy + fnUnit[2] * cz
                assertTrue("Face normal points inward (dot=$outDot)", outDot > 0f)
                assertTrue("Face normal disagrees with n0", dot(fnUnit, n0) > minVertexDot)
                assertTrue("Face normal disagrees with n1", dot(fnUnit, n1) > minVertexDot)
                assertTrue("Face normal disagrees with n2", dot(fnUnit, n2) > minVertexDot)
            }
        }
    }

    private fun assertOutwardFromCapsuleAxis(mesh: MeshData, halfLength: Float) {
        forEachTriangle(mesh) { p0, p1, p2, n0, n1, n2 ->
            val fn = faceNormal(p0, p1, p2)
            val fnLen = length(fn)
            if (fnLen > 1e-9f) {
                val fnUnit = floatArrayOf(fn[0] / fnLen, fn[1] / fnLen, fn[2] / fnLen)
                val cx = (p0[0] + p1[0] + p2[0]) / 3f
                val cy = (p0[1] + p1[1] + p2[1]) / 3f
                val cz = (p0[2] + p1[2] + p2[2]) / 3f
                val axisY = cy.coerceIn(-halfLength, halfLength)
                val out = floatArrayOf(cx, cy - axisY, cz)
                assertTrue("Capsule face normal points inward", dot(fnUnit, out) > 0f)
                assertTrue(dot(fnUnit, n0) > 0.2f)
                assertTrue(dot(fnUnit, n1) > 0.2f)
                assertTrue(dot(fnUnit, n2) > 0.2f)
            }
        }
    }

    private fun assertFaceNormalsAgreeWithVertexNormals(mesh: MeshData, minDot: Float) {
        forEachTriangle(mesh) { p0, p1, p2, n0, n1, n2 ->
            val fn = faceNormal(p0, p1, p2)
            val fnLen = length(fn)
            if (fnLen > 1e-9f) {
                val fnUnit = floatArrayOf(fn[0] / fnLen, fn[1] / fnLen, fn[2] / fnLen)
                assertTrue("dot(fn, n0)=${dot(fnUnit, n0)} <= $minDot", dot(fnUnit, n0) > minDot)
                assertTrue("dot(fn, n1)=${dot(fnUnit, n1)} <= $minDot", dot(fnUnit, n1) > minDot)
                assertTrue("dot(fn, n2)=${dot(fnUnit, n2)} <= $minDot", dot(fnUnit, n2) > minDot)
            }
        }
    }

    private fun computeSignedVolume(mesh: MeshData): Double {
        var volume6 = 0.0
        forEachTriangle(mesh) { p0, p1, p2, _, _, _ ->
            val cx = p1[1].toDouble() * p2[2] - p1[2].toDouble() * p2[1]
            val cy = p1[2].toDouble() * p2[0] - p1[0].toDouble() * p2[2]
            val cz = p1[0].toDouble() * p2[1] - p1[1].toDouble() * p2[0]
            volume6 += p0[0] * cx + p0[1] * cy + p0[2] * cz
        }
        return volume6 / 6.0
    }

    private inline fun forEachTriangle(
        mesh: MeshData,
        block: (
            p0: FloatArray,
            p1: FloatArray,
            p2: FloatArray,
            n0: FloatArray,
            n1: FloatArray,
            n2: FloatArray
        ) -> Unit
    ) {
        val v = mesh.vertices
        val idx = mesh.indices
        var i = 0
        while (i + 2 < idx.size) {
            val i0 = (idx[i].toInt() and 0xFFFF) * 6
            val i1 = (idx[i + 1].toInt() and 0xFFFF) * 6
            val i2 = (idx[i + 2].toInt() and 0xFFFF) * 6
            block(
                floatArrayOf(v[i0], v[i0 + 1], v[i0 + 2]),
                floatArrayOf(v[i1], v[i1 + 1], v[i1 + 2]),
                floatArrayOf(v[i2], v[i2 + 1], v[i2 + 2]),
                floatArrayOf(v[i0 + 3], v[i0 + 4], v[i0 + 5]),
                floatArrayOf(v[i1 + 3], v[i1 + 4], v[i1 + 5]),
                floatArrayOf(v[i2 + 3], v[i2 + 4], v[i2 + 5])
            )
            i += 3
        }
    }

    private fun faceNormal(p0: FloatArray, p1: FloatArray, p2: FloatArray): FloatArray {
        val ux = p1[0] - p0[0]
        val uy = p1[1] - p0[1]
        val uz = p1[2] - p0[2]
        val vx = p2[0] - p0[0]
        val vy = p2[1] - p0[1]
        val vz = p2[2] - p0[2]
        return floatArrayOf(
            uy * vz - uz * vy,
            uz * vx - ux * vz,
            ux * vy - uy * vx
        )
    }

    private fun dot(a: FloatArray, b: FloatArray): Float =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun length(v: FloatArray): Float =
        sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
}

package com.shanchi.assistant.service.threed

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure CPU-side interleaved mesh data (`[x, y, z, nx, ny, nz]`) usable in JVM unit tests
 * without an OpenGL context.
 */
internal data class MeshData(
    val vertices: FloatArray,
    val indices: ShortArray
) {
    fun toGpuMesh(): GpuMesh = GpuMesh(vertices, indices)
}

/**
 * GPU-backed indexed triangle mesh uploaded once into GL VBO/IBO buffers.
 */
internal class GpuMesh(
    vertices: FloatArray,
    indices: ShortArray
) {
    val indexCount: Int = indices.size
    private val vboIds = IntArray(2)

    init {
        val vBuf: FloatBuffer = ByteBuffer
            .allocateDirect(vertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(vertices)
                position(0)
            }
        val iBuf: ShortBuffer = ByteBuffer
            .allocateDirect(indices.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply {
                put(indices)
                position(0)
            }

        GLES20.glGenBuffers(2, vboIds, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vboIds[0])
        GLES20.glBufferData(
            GLES20.GL_ARRAY_BUFFER,
            vertices.size * 4,
            vBuf,
            GLES20.GL_STATIC_DRAW
        )
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, vboIds[1])
        GLES20.glBufferData(
            GLES20.GL_ELEMENT_ARRAY_BUFFER,
            indices.size * 2,
            iBuf,
            GLES20.GL_STATIC_DRAW
        )
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun draw(posLoc: Int, normLoc: Int) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vboIds[0])
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, vboIds[1])

        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, STRIDE_BYTES, 0)

        if (normLoc >= 0) {
            GLES20.glEnableVertexAttribArray(normLoc)
            GLES20.glVertexAttribPointer(normLoc, 3, GLES20.GL_FLOAT, false, STRIDE_BYTES, 12)
        }

        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, 0)

        GLES20.glDisableVertexAttribArray(posLoc)
        if (normLoc >= 0) {
            GLES20.glDisableVertexAttribArray(normLoc)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun release() {
        GLES20.glDeleteBuffers(2, vboIds, 0)
    }

    companion object {
        private const val STRIDE_BYTES = 6 * 4
    }
}

/**
 * Procedural 3D mesh generators with outward GL_CCW winding and smooth accumulated vertex normals
 * for chibi/plush mascots.
 */
internal object MeshBuilder3D {

    fun ellipsoid(
        rx: Float,
        ry: Float,
        rz: Float,
        latSegs: Int = 18,
        lonSegs: Int = 26,
        topTaper: Float = 1f,
        flatBottom: Float = 0f
    ): GpuMesh = ellipsoidData(rx, ry, rz, latSegs, lonSegs, topTaper, flatBottom).toGpuMesh()

    fun ellipsoidData(
        rx: Float,
        ry: Float,
        rz: Float,
        latSegs: Int = 18,
        lonSegs: Int = 26,
        topTaper: Float = 1f,
        flatBottom: Float = 0f
    ): MeshData {
        val positions = ArrayList<Float>(((latSegs - 1) * (lonSegs + 1) + 2) * 3)
        val indices = ArrayList<Short>(latSegs * lonSegs * 6)

        fun computeY(cosT: Float): Float {
            var y = cosT * ry
            if (flatBottom > 0f && y < -ry * (1f - flatBottom)) {
                y = -ry * (1f - flatBottom)
            }
            return y
        }

        // Single north pole (lat = 0)
        val northIdx = 0.toShort()
        positions.add(0f); positions.add(computeY(1f)); positions.add(0f)

        for (lat in 1 until latSegs) {
            val v = lat.toFloat() / latSegs
            val theta = v * PI.toFloat()
            val sinT = sin(theta)
            val cosT = cos(theta)
            val taper = if (cosT > 0f) {
                1f - (1f - topTaper) * cosT
            } else {
                1f
            }
            val y = computeY(cosT)

            for (lon in 0..lonSegs) {
                val u = lon.toFloat() / lonSegs
                val phi = u * (2f * PI.toFloat())
                positions.add(sinT * cos(phi) * rx * taper)
                positions.add(y)
                positions.add(sinT * sin(phi) * rz * taper)
            }
        }

        // Single south pole (lat = latSegs)
        val southIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(computeY(-1f)); positions.add(0f)

        appendPolarLatLonIndices(indices, northIdx, southIdx, latSegs, lonSegs)
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Rounded ear/limb cone extending along +Y from origin 0 to [height], with optional Z curve.
     */
    fun taperedEar(
        rx: Float,
        rz: Float,
        height: Float,
        bendZ: Float = 0f,
        rings: Int = 14,
        segs: Int = 20
    ): GpuMesh = taperedEarData(rx, rz, height, bendZ, rings, segs).toGpuMesh()

    fun taperedEarData(
        rx: Float,
        rz: Float,
        height: Float,
        bendZ: Float = 0f,
        rings: Int = 14,
        segs: Int = 20
    ): MeshData {
        val positions = ArrayList<Float>((rings * (segs + 1) + 2) * 3)
        val indices = ArrayList<Short>(rings * segs * 6)

        for (r in 0 until rings) {
            val t = r.toFloat() / rings
            // Rounded profile smoothly closing to 0 at t = 1
            val radiusScale = sin((1f - t) * PI.toFloat() * 0.5f).coerceAtLeast(0f).pow(0.75f)
            val y = t * height
            val zOffset = bendZ * t * t
            for (s in 0..segs) {
                val phi = (s.toFloat() / segs) * (2f * PI.toFloat())
                positions.add(cos(phi) * rx * radiusScale)
                positions.add(y)
                positions.add(sin(phi) * rz * radiusScale + zOffset)
            }
        }

        // Bottom cap ring (separate vertex ring at y = 0 for crisp outward -Y cap normals)
        val bottomCapRingBase = positions.size / 3
        for (s in 0..segs) {
            positions.add(positions[s * 3])
            positions.add(positions[s * 3 + 1])
            positions.add(positions[s * 3 + 2])
        }

        val bottomCenterIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(0f); positions.add(0f)

        val tipApexIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(height); positions.add(bendZ)

        val stride = segs + 1
        // Bottom cap (outward -Y)
        for (s in 0 until segs) {
            val a = (bottomCapRingBase + s).toShort()
            val d = (bottomCapRingBase + s + 1).toShort()
            indices.add(a); indices.add(d); indices.add(bottomCenterIdx)
        }

        // Side rings (outward CCW with +Y increasing along r)
        for (r in 0 until rings - 1) {
            for (s in 0 until segs) {
                val a = (r * stride + s).toShort()
                val b = ((r + 1) * stride + s).toShort()
                val c = ((r + 1) * stride + s + 1).toShort()
                val d = (r * stride + s + 1).toShort()
                indices.add(a); indices.add(b); indices.add(d)
                indices.add(d); indices.add(b); indices.add(c)
            }
        }

        // Rounded tip apex cap
        val lastRingBase = (rings - 1) * stride
        for (s in 0 until segs) {
            val a = (lastRingBase + s).toShort()
            val d = (lastRingBase + s + 1).toShort()
            indices.add(a); indices.add(tipApexIdx); indices.add(d)
        }

        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Smooth downward-extending tapered limb / flipper / floppy lop ear starting at y = 0
     * and extending down to y = -[length] with optional X/Z curvature.
     */
    fun taperedLimb(
        rx: Float,
        rz: Float,
        length: Float,
        rootScale: Float = 0.90f,
        midBulge: Float = 0.45f,
        curveX: Float = 0f,
        curveZ: Float = 0f,
        rings: Int = 16,
        segs: Int = 20
    ): GpuMesh = taperedLimbData(
        rx, rz, length, rootScale, midBulge, curveX, curveZ, rings, segs
    ).toGpuMesh()

    fun taperedLimbData(
        rx: Float,
        rz: Float,
        length: Float,
        rootScale: Float = 0.90f,
        midBulge: Float = 0.45f,
        curveX: Float = 0f,
        curveZ: Float = 0f,
        rings: Int = 20,
        segs: Int = 20
    ): MeshData {
        val positions = ArrayList<Float>((rings * (segs + 1) + segs + 3) * 3)
        val indices = ArrayList<Short>((rings + 2) * segs * 6)

        for (r in 0 until rings) {
            val t = r.toFloat() / rings
            val envelope = sin((1f - t) * PI.toFloat() * 0.5f).coerceAtLeast(0f).pow(0.75f)
            val profile = rootScale + (midBulge - rootScale * 0.35f) * sin(t * PI.toFloat())
            val radiusScale = profile * envelope
            val y = -t * length
            // Smoothstep curve has zero derivative at t=1 so tip apex stays strictly inside final ring
            val curveT = t * t * (3f - 2f * t)
            val xOff = curveX * curveT
            val zOff = curveZ * curveT
            for (s in 0..segs) {
                val phi = (s.toFloat() / segs) * (2f * PI.toFloat())
                positions.add(cos(phi) * rx * radiusScale + xOff)
                positions.add(y)
                positions.add(sin(phi) * rz * radiusScale + zOff)
            }
        }

        // Separate top cap ring at y = 0 for crisp outward +Y normals
        val topCapRingBase = positions.size / 3
        for (s in 0..segs) {
            positions.add(positions[s * 3])
            positions.add(positions[s * 3 + 1])
            positions.add(positions[s * 3 + 2])
        }

        val topCenterIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(0f); positions.add(0f)

        val tipApexIdx = (positions.size / 3).toShort()
        positions.add(curveX); positions.add(-length); positions.add(curveZ)

        val stride = segs + 1
        for (s in 0 until segs) {
            val a = (topCapRingBase + s).toShort()
            val d = (topCapRingBase + s + 1).toShort()
            indices.add(a); indices.add(topCenterIdx); indices.add(d)
        }

        for (r in 0 until rings - 1) {
            for (s in 0 until segs) {
                val a = (r * stride + s).toShort()
                val b = ((r + 1) * stride + s).toShort()
                val c = ((r + 1) * stride + s + 1).toShort()
                val d = (r * stride + s + 1).toShort()
                indices.add(a); indices.add(d); indices.add(b)
                indices.add(d); indices.add(c); indices.add(b)
            }
        }

        val lastRingBase = (rings - 1) * stride
        for (s in 0 until segs) {
            val a = (lastRingBase + s).toShort()
            val d = (lastRingBase + s + 1).toShort()
            indices.add(a); indices.add(d); indices.add(tipApexIdx)
        }

        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Smooth capsule centered at origin along the Y axis.
     */
    fun capsule(
        radius: Float,
        halfLength: Float,
        latSegs: Int = 14,
        lonSegs: Int = 20
    ): GpuMesh = capsuleData(radius, halfLength, latSegs, lonSegs).toGpuMesh()

    fun capsuleData(
        radius: Float,
        halfLength: Float,
        latSegs: Int = 14,
        lonSegs: Int = 20
    ): MeshData {
        val positions = ArrayList<Float>(((latSegs - 1) * (lonSegs + 1) + 2) * 3)
        val indices = ArrayList<Short>(latSegs * lonSegs * 6)

        val northIdx = 0.toShort()
        positions.add(0f); positions.add(halfLength + radius); positions.add(0f)

        for (lat in 1 until latSegs) {
            val v = lat.toFloat() / latSegs
            val theta = v * PI.toFloat()
            val sinT = sin(theta)
            val cosT = cos(theta)
            val yOffset = if (cosT >= 0f) halfLength else -halfLength
            val y = yOffset + cosT * radius

            for (lon in 0..lonSegs) {
                val phi = (lon.toFloat() / lonSegs) * (2f * PI.toFloat())
                positions.add(sinT * cos(phi) * radius)
                positions.add(y)
                positions.add(sinT * sin(phi) * radius)
            }
        }

        val southIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(-halfLength - radius); positions.add(0f)

        appendPolarLatLonIndices(indices, northIdx, southIdx, latSegs, lonSegs)
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Rounded-edge diamond beak pointing along +Z for the Penguin mascot.
     */
    fun penguinBeak(width: Float = 0.14f, height: Float = 0.11f, length: Float = 0.18f): GpuMesh =
        penguinBeakData(width, height, length).toGpuMesh()

    fun penguinBeakData(width: Float = 0.14f, height: Float = 0.11f, length: Float = 0.18f): MeshData {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Short>()
        val rings = 8
        val segs = 16
        for (r in 0 until rings) {
            val t = r.toFloat() / rings
            val scale = (1f - t).coerceAtLeast(0f).pow(0.75f)
            val z = t * length
            for (s in 0..segs) {
                val phi = (s.toFloat() / segs) * (2f * PI.toFloat())
                val c = cos(phi)
                val sn = sin(phi)
                val sqCos = sign(c) * abs(c).pow(0.72f)
                val sqSin = sign(sn) * abs(sn).pow(0.72f)
                positions.add(sqCos * width * scale)
                positions.add(sqSin * height * scale - t * 0.02f)
                positions.add(z)
            }
        }

        // Back cap ring (separate vertex ring at z = 0 for crisp outward -Z cap normals)
        val backCapRingBase = positions.size / 3
        for (s in 0..segs) {
            positions.add(positions[s * 3])
            positions.add(positions[s * 3 + 1])
            positions.add(positions[s * 3 + 2])
        }

        val backCenterIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(0f); positions.add(0f)

        val tipApexIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(-0.02f); positions.add(length)

        val stride = segs + 1
        // Closed back base cap at z = 0 (outward -Z)
        for (s in 0 until segs) {
            val a = (backCapRingBase + s).toShort()
            val d = (backCapRingBase + s + 1).toShort()
            indices.add(a); indices.add(backCenterIdx); indices.add(d)
        }

        // Side rings (outward CCW with +Z increasing along r)
        for (r in 0 until rings - 1) {
            for (s in 0 until segs) {
                val a = (r * stride + s).toShort()
                val b = ((r + 1) * stride + s).toShort()
                val c = ((r + 1) * stride + s + 1).toShort()
                val d = (r * stride + s + 1).toShort()
                indices.add(a); indices.add(d); indices.add(b)
                indices.add(d); indices.add(c); indices.add(b)
            }
        }

        // Closed rounded pointed tip at z = length
        val lastRingBase = (rings - 1) * stride
        for (s in 0 until segs) {
            val a = (lastRingBase + s).toShort()
            val d = (lastRingBase + s + 1).toShort()
            indices.add(a); indices.add(d); indices.add(tipApexIdx)
        }

        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * 3-lobed wavy side gill frill extending toward +X for the Iguana/Axolotl mascot.
     */
    fun iguanaFrill(width: Float = 0.28f, height: Float = 0.36f, thickness: Float = 0.075f): GpuMesh =
        iguanaFrillData(width, height, thickness).toGpuMesh()

    fun iguanaFrillData(width: Float = 0.28f, height: Float = 0.36f, thickness: Float = 0.075f): MeshData {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Short>()
        val latSegs = 32
        val lonSegs = 24

        val northIdx = 0.toShort()
        positions.add(0f); positions.add(height); positions.add(0f)

        for (lat in 1 until latSegs) {
            val v = lat.toFloat() / latSegs
            val theta = v * PI.toFloat()
            val sinT = sin(theta)
            val cosT = cos(theta)
            // 3 plush rounded lobes along +X (top, larger middle, bottom) matching figma/iguana.png
            val topLobe = exp(-((cosT - 0.56f) / 0.23f).let { it * it })
            val midLobe = exp(-(cosT / 0.24f).let { it * it })
            val botLobe = exp(-((cosT + 0.56f) / 0.23f).let { it * it })
            val lobeWave = 0.50f + 0.52f * (0.88f * topLobe + 1.18f * midLobe + 0.88f * botLobe)
            val y = cosT * height
            for (lon in 0..lonSegs) {
                val phi = (lon.toFloat() / lonSegs) * (2f * PI.toFloat())
                val baseX = sinT * cos(phi)
                val x = if (baseX > 0f) baseX * width * lobeWave else baseX * width * 0.45f
                val z = sinT * sin(phi) * thickness
                positions.add(x)
                positions.add(y)
                positions.add(z)
            }
        }

        val southIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(-height); positions.add(0f)

        appendPolarLatLonIndices(indices, northIdx, southIdx, latSegs, lonSegs)
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Smooth continuous egg/capsule body for Penguin mascot resting cleanly on y = 0 up to y = [height],
     * with a slightly narrower head dome, subtle neck indentation at [neckYNorm], and front center seam.
     */
    fun penguinEggBody(
        rx: Float = 0.40f,
        height: Float = 0.94f,
        rz: Float = 0.36f,
        neckYNorm: Float = 0.62f,
        neckGrooveDepth: Float = 0.032f,
        seamDepth: Float = 0.008f,
        latSegs: Int = 34,
        lonSegs: Int = 32
    ): GpuMesh = penguinEggBodyData(
        rx, height, rz, neckYNorm, neckGrooveDepth, seamDepth, latSegs, lonSegs
    ).toGpuMesh()

    fun penguinEggBodyData(
        rx: Float = 0.40f,
        height: Float = 0.94f,
        rz: Float = 0.36f,
        neckYNorm: Float = 0.62f,
        neckGrooveDepth: Float = 0.032f,
        seamDepth: Float = 0.008f,
        latSegs: Int = 34,
        lonSegs: Int = 32
    ): MeshData {
        val positions = ArrayList<Float>(((latSegs - 1) * (lonSegs + 1) + 2) * 3)
        val indices = ArrayList<Short>(latSegs * lonSegs * 6)

        val northIdx = 0.toShort()
        positions.add(0f); positions.add(height); positions.add(0f)

        val flatCut = 0.035f
        for (lat in 1 until latSegs) {
            val v = lat.toFloat() / latSegs
            val theta = v * PI.toFloat()
            val sinT = sin(theta)
            val cosT = cos(theta)
            val baseYNorm = 0.5f * (1f + cosT)
            val yNorm = ((baseYNorm - flatCut) / (1f - flatCut)).coerceAtLeast(0f)
            val y = height * yNorm

            // Plump belly below, slightly narrower rounded head dome above
            val headTaper = 1f + 0.06f * (1f - yNorm) - 0.14f * ((yNorm - 0.45f) / 0.55f).coerceIn(0f, 1f)
            val neckDist = (yNorm - neckYNorm) / 0.045f
            val neckGroove = neckGrooveDepth * exp(-neckDist * neckDist)

            for (lon in 0..lonSegs) {
                val phi = (lon.toFloat() / lonSegs) * (2f * PI.toFloat())
                val cosPhi = cos(phi)
                val sinPhi = sin(phi)
                val seamIndent = if (sinPhi > 0f) {
                    val angleNorm = cosPhi / 0.22f
                    seamDepth * sinPhi * exp(-angleNorm * angleNorm)
                } else {
                    0f
                }
                val rScale = (headTaper - neckGroove - seamIndent).coerceAtLeast(0.45f)
                positions.add(sinT * cosPhi * rx * rScale)
                positions.add(y)
                positions.add(sinT * sinPhi * rz * rScale)
            }
        }

        val southIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(0f); positions.add(0f)

        appendPolarLatLonIndices(indices, northIdx, southIdx, latSegs, lonSegs)
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Closed, watertight 3-toed webbed foot pointing along +Z with heel at z = 0 and toes at -28°, 0°, +28°.
     */
    fun webbedFoot(width: Float = 0.14f, height: Float = 0.05f, length: Float = 0.18f): GpuMesh =
        webbedFootData(width, height, length).toGpuMesh()

    fun webbedFootData(width: Float = 0.14f, height: Float = 0.05f, length: Float = 0.18f): MeshData {
        val segs = 48
        val latSegs = 12
        val zPivot = 0.18f * length
        val toeAngle = 28f * PI.toFloat() / 180f

        val bx = FloatArray(segs + 1)
        val bz = FloatArray(segs + 1)
        for (s in 0..segs) {
            val u = (s.toFloat() / segs) * (2f * PI.toFloat())
            val cosU = cos(u)
            val sinU = sin(u)
            val fanMask = (0.5f + 0.5f * cosU).pow(1.1f)
            val d0 = wrapAngleRad(u) / 0.20f
            val dL = wrapAngleRad(u + toeAngle) / 0.20f
            val dR = wrapAngleRad(u - toeAngle) / 0.20f
            val toe0 = exp(-d0 * d0)
            val toeL = exp(-dL * dL)
            val toeR = exp(-dR * dR)

            val rNorm = 0.2195f + 0.4605f * fanMask + 0.32f * toe0 + 0.30f * (toeL + toeR)
            val xStretch = 0.45f + 1.25f * fanMask
            bx[s] = width * xStretch * rNorm * sinU
            bz[s] = zPivot + (length - zPivot) * rNorm * cosU
        }

        val positions = ArrayList<Float>(((latSegs - 1) * (segs + 1) + 2) * 3)
        val indices = ArrayList<Short>(latSegs * segs * 6)

        val northIdx = 0.toShort()
        positions.add(0f); positions.add(height); positions.add(zPivot)

        for (lat in 1 until latSegs) {
            val alpha = (lat.toFloat() / latSegs) * PI.toFloat()
            val rFrac = sin(alpha)
            val baseY = 0.5f * (1f + cos(alpha))
            val y = height * ((baseY - 0.12f) / 0.88f).coerceAtLeast(0f)
            for (s in 0..segs) {
                positions.add(bx[s] * rFrac)
                positions.add(y)
                positions.add(zPivot + (bz[s] - zPivot) * rFrac)
            }
        }

        val southIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(0f); positions.add(zPivot)

        val stride = segs + 1
        // Top cap around northIdx (u increases CCW around +Y)
        for (s in 0 until segs) {
            val b = (1 + s).toShort()
            val c = (1 + s + 1).toShort()
            indices.add(northIdx); indices.add(b); indices.add(c)
        }

        // Intermediate dome + cushioned sole rings
        for (lat in 1 until latSegs - 1) {
            val r0 = 1 + (lat - 1) * stride
            val r1 = 1 + lat * stride
            for (s in 0 until segs) {
                val a = (r0 + s).toShort()
                val b = (r1 + s).toShort()
                val c = (r1 + s + 1).toShort()
                val d = (r0 + s + 1).toShort()
                indices.add(a); indices.add(b); indices.add(d)
                indices.add(d); indices.add(b); indices.add(c)
            }
        }

        // Bottom cap around southIdx (outward -Y)
        val lastBase = 1 + (latSegs - 2) * stride
        for (s in 0 until segs) {
            val a = (lastBase + s).toShort()
            val d = (lastBase + s + 1).toShort()
            indices.add(a); indices.add(southIdx); indices.add(d)
        }

        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Closed 3D tube swept along an `ω` (`:3`) smile curve (or single U-curve when [wShape] is false)
     * in the XY plane with hemispherical end caps.
     */
    fun smileArc(
        halfWidth: Float = 0.12f,
        dropHeight: Float = 0.042f,
        tubeRadius: Float = 0.013f,
        wShape: Boolean = true
    ): GpuMesh = smileArcData(halfWidth, dropHeight, tubeRadius, wShape).toGpuMesh()

    fun smileArcData(
        halfWidth: Float = 0.12f,
        dropHeight: Float = 0.042f,
        tubeRadius: Float = 0.013f,
        wShape: Boolean = true
    ): MeshData {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Short>()
        if (wShape) {
            // Sweep left and right rounded U-lobes meeting at (0, 0, 0) to avoid cusp self-intersection
            val lobeSegs = 16
            for (side in intArrayOf(-1, 1)) {
                val lobePath = ArrayList<FloatArray>(lobeSegs + 1)
                val xStart = if (side < 0) -halfWidth else 0f
                val xEnd = if (side < 0) 0f else halfWidth
                for (i in 0..lobeSegs) {
                    val t = i.toFloat() / lobeSegs
                    val x = xStart + (xEnd - xStart) * t
                    val y = -dropHeight * sin(t * PI.toFloat())
                    lobePath.add(floatArrayOf(x, y, 0f))
                }
                appendXYPlaneSweptTube(positions, indices, lobePath, tubeRadius, radialSegs = 12, capRings = 4)
            }
        } else {
            val segs = 24
            val path = ArrayList<FloatArray>(segs + 1)
            for (i in 0..segs) {
                val t = i.toFloat() / segs
                val x = (2f * t - 1f) * halfWidth
                val y = -dropHeight * sin(t * PI.toFloat())
                path.add(floatArrayOf(x, y, 0f))
            }
            appendXYPlaneSweptTube(positions, indices, path, tubeRadius, radialSegs = 12, capRings = 4)
        }
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Closed 3D inverted-Y cleft line (`|` down from nose splitting into two gentle downward-outward curves).
     */
    fun yCleft(
        halfWidth: Float = 0.052f,
        stemHeight: Float = 0.045f,
        tubeRadius: Float = 0.009f
    ): GpuMesh = yCleftData(halfWidth, stemHeight, tubeRadius).toGpuMesh()

    fun yCleftData(
        halfWidth: Float = 0.052f,
        stemHeight: Float = 0.045f,
        tubeRadius: Float = 0.009f
    ): MeshData {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Short>()

        // Vertical stem from (0, 0, 0) down to junction (0, -stemHeight, 0)
        val stemSegs = 8
        val stemPath = ArrayList<FloatArray>(stemSegs + 1)
        for (i in 0..stemSegs) {
            val t = i.toFloat() / stemSegs
            stemPath.add(floatArrayOf(0f, -t * stemHeight, 0f))
        }
        appendXYPlaneSweptTube(positions, indices, stemPath, tubeRadius, radialSegs = 10, capRings = 3)

        // Left and right downward-outward quadratic Bezier curves
        val branchDrop = stemHeight * 0.55f
        val branchSegs = 12
        for (dir in intArrayOf(-1, 1)) {
            val branchPath = ArrayList<FloatArray>(branchSegs + 1)
            val p0x = 0f
            val p0y = -stemHeight
            val p1x = dir * halfWidth * 0.45f
            val p1y = -stemHeight - branchDrop * 0.85f
            val p2x = dir * halfWidth
            val p2y = -stemHeight - branchDrop
            for (i in 0..branchSegs) {
                val t = i.toFloat() / branchSegs
                val omt = 1f - t
                val x = omt * omt * p0x + 2f * omt * t * p1x + t * t * p2x
                val y = omt * omt * p0y + 2f * omt * t * p1y + t * t * p2y
                branchPath.add(floatArrayOf(x, y, 0f))
            }
            appendXYPlaneSweptTube(positions, indices, branchPath, tubeRadius, radialSegs = 10, capRings = 3)
        }

        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Closed 3D 4-point star sparkle in XY plane facing +Z (front apex, back apex, 8 perimeter vertices).
     */
    fun fourPointStar(
        outerRadius: Float = 0.030f,
        innerRadius: Float = 0.010f,
        thickness: Float = 0.008f
    ): GpuMesh = fourPointStarData(outerRadius, innerRadius, thickness).toGpuMesh()

    fun fourPointStarData(
        outerRadius: Float = 0.030f,
        innerRadius: Float = 0.010f,
        thickness: Float = 0.008f
    ): MeshData {
        val positions = ArrayList<Float>(10 * 3)
        val indices = ArrayList<Short>(16 * 3)

        // Vertex 0: front apex (+Z), Vertex 1: back apex (-Z)
        positions.add(0f); positions.add(0f); positions.add(thickness)
        positions.add(0f); positions.add(0f); positions.add(-thickness)

        // Vertices 2..9: 8 alternating outer/inner perimeter points CCW in XY plane
        for (i in 0 until 8) {
            val angle = i * (PI.toFloat() * 0.25f)
            val r = if (i % 2 == 0) outerRadius else innerRadius
            positions.add(r * cos(angle))
            positions.add(r * sin(angle))
            positions.add(0f)
        }

        for (i in 0 until 8) {
            val pA = (2 + i).toShort()
            val pB = (2 + (i + 1) % 8).toShort()
            // Front face (+Z outward CCW)
            indices.add(0.toShort()); indices.add(pA); indices.add(pB)
            // Back face (-Z outward CCW)
            indices.add(1.toShort()); indices.add(pB); indices.add(pA)
        }

        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Pillowed closed 3D heart in XY plane facing +Z for happy/affection reactions.
     */
    fun heart(
        size: Float = 0.046f,
        thickness: Float = 0.018f,
        latSegs: Int = 10,
        segs: Int = 32
    ): GpuMesh = heartData(size, thickness, latSegs, segs).toGpuMesh()

    fun heartData(
        size: Float = 0.046f,
        thickness: Float = 0.018f,
        latSegs: Int = 10,
        segs: Int = 32
    ): MeshData {
        val positions = ArrayList<Float>(((latSegs - 1) * (segs + 1) + 2) * 3)
        val indices = ArrayList<Short>(latSegs * segs * 6)
        val normScale = size * 0.95f

        val frontApexIdx = 0.toShort()
        positions.add(0f); positions.add(0f); positions.add(thickness)

        for (lat in 1 until latSegs) {
            val alpha = (lat.toFloat() / latSegs) * PI.toFloat()
            val rFrac = sin(alpha)
            val z = cos(alpha) * thickness
            for (s in 0..segs) {
                val phi = (s.toFloat() / segs) * (2f * PI.toFloat())
                val hx = sin(phi) * (1.0f - 0.12f * cos(phi))
                val hy = cos(phi) * 0.85f - 0.32f * cos(2f * phi) - 0.08f * cos(3f * phi) + 0.18f
                positions.add(hx * normScale * rFrac)
                positions.add(hy * normScale * rFrac)
                positions.add(z)
            }
        }

        val backApexIdx = (positions.size / 3).toShort()
        positions.add(0f); positions.add(0f); positions.add(-thickness)

        val stride = segs + 1
        val firstRingBase = 1
        for (s in 0 until segs) {
            val b = (firstRingBase + s).toShort()
            val c = (firstRingBase + s + 1).toShort()
            indices.add(frontApexIdx); indices.add(c); indices.add(b)
        }
        for (lat in 1 until latSegs - 1) {
            val r0 = firstRingBase + (lat - 1) * stride
            val r1 = firstRingBase + lat * stride
            for (s in 0 until segs) {
                val a = (r0 + s).toShort()
                val b = (r1 + s).toShort()
                val c = (r1 + s + 1).toShort()
                val d = (r0 + s + 1).toShort()
                indices.add(a); indices.add(d); indices.add(b)
                indices.add(d); indices.add(c); indices.add(b)
            }
        }
        val lastRingBase = firstRingBase + (latSegs - 2) * stride
        for (s in 0 until segs) {
            val a = (lastRingBase + s).toShort()
            val d = (lastRingBase + s + 1).toShort()
            indices.add(a); indices.add(d); indices.add(backApexIdx)
        }

        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Closed 3D question-mark hook tube in XY plane for [BubbleMode.AWAITING_CONFIRMATION].
     * Combine with a small sphere dot beneath it.
     */
    fun questionMarkHook(
        scale: Float = 0.085f,
        tubeRadius: Float = 0.014f
    ): GpuMesh = questionMarkHookData(scale, tubeRadius).toGpuMesh()

    fun questionMarkHookData(
        scale: Float = 0.085f,
        tubeRadius: Float = 0.014f
    ): MeshData {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Short>()
        val path = ArrayList<FloatArray>(22)
        // Top hook arc from left (-0.42, 0.55) up over (0, 0.95) to right (0.44, 0.56)
        for (i in 0..12) {
            val t = i / 12f
            val ang = PI.toFloat() * (0.92f - t * 1.15f)
            val x = cos(ang) * 0.44f * scale
            val y = (0.55f + sin(ang) * 0.42f) * scale
            path.add(floatArrayOf(x, y, 0f))
        }
        // Smooth S-bend down to center stem
        val stemPts = arrayOf(
            floatArrayOf(0.24f * scale, 0.24f * scale, 0f),
            floatArrayOf(0.05f * scale, 0.12f * scale, 0f),
            floatArrayOf(0f, -0.04f * scale, 0f),
            floatArrayOf(0f, -0.20f * scale, 0f)
        )
        for (p in stemPts) path.add(p)
        appendXYPlaneSweptTube(positions, indices, path, tubeRadius, radialSegs = 12, capRings = 4)
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Closed 3D "Z" glyph tube in XY plane for sleepy/nap indicators.
     */
    fun sleepZ(
        width: Float = 0.068f,
        height: Float = 0.084f,
        tubeRadius: Float = 0.012f
    ): GpuMesh = sleepZData(width, height, tubeRadius).toGpuMesh()

    fun sleepZData(
        width: Float = 0.068f,
        height: Float = 0.084f,
        tubeRadius: Float = 0.012f
    ): MeshData {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Short>()
        val hw = width * 0.5f
        val hh = height * 0.5f
        val topBar = listOf(
            floatArrayOf(-hw, hh, 0f),
            floatArrayOf(0f, hh, 0f),
            floatArrayOf(hw, hh, 0f)
        )
        val diagBar = listOf(
            floatArrayOf(hw, hh, 0f),
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(-hw, -hh, 0f)
        )
        val bottomBar = listOf(
            floatArrayOf(-hw, -hh, 0f),
            floatArrayOf(0f, -hh, 0f),
            floatArrayOf(hw, -hh, 0f)
        )
        appendXYPlaneSweptTube(positions, indices, topBar, tubeRadius, radialSegs = 10, capRings = 3)
        appendXYPlaneSweptTube(positions, indices, diagBar, tubeRadius, radialSegs = 10, capRings = 3)
        appendXYPlaneSweptTube(positions, indices, bottomBar, tubeRadius, radialSegs = 10, capRings = 3)
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Torus ring in XZ plane for the 3D Siri Orb energy halo.
     */
    fun torus(majorRadius: Float, minorRadius: Float, majorSegs: Int = 36, minorSegs: Int = 12): GpuMesh =
        torusData(majorRadius, minorRadius, majorSegs, minorSegs).toGpuMesh()

    fun torusData(majorRadius: Float, minorRadius: Float, majorSegs: Int = 36, minorSegs: Int = 12): MeshData {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Short>()
        for (i in 0..majorSegs) {
            val u = (i.toFloat() / majorSegs) * (2f * PI.toFloat())
            val cosU = cos(u)
            val sinU = sin(u)
            for (j in 0..minorSegs) {
                val v = (j.toFloat() / minorSegs) * (2f * PI.toFloat())
                val cosV = cos(v)
                val sinV = sin(v)
                val r = majorRadius + minorRadius * cosV
                positions.add(r * cosU)
                positions.add(minorRadius * sinV)
                positions.add(r * sinU)
            }
        }
        val stride = minorSegs + 1
        for (i in 0 until majorSegs) {
            for (j in 0 until minorSegs) {
                val a = (i * stride + j).toShort()
                val b = ((i + 1) * stride + j).toShort()
                val c = ((i + 1) * stride + j + 1).toShort()
                val d = (i * stride + j + 1).toShort()
                indices.add(a); indices.add(d); indices.add(b)
                indices.add(d); indices.add(c); indices.add(b)
            }
        }
        return buildWithSmoothNormals(positions, indices)
    }

    /**
     * Unit quad disc in XZ plane ([-1..1]) used for ground shadow and state rings.
     */
    fun unitXZQuad(): GpuMesh = unitXZQuadData().toGpuMesh()

    fun unitXZQuadData(): MeshData {
        val verts = floatArrayOf(
            -1f, 0f, -1f, 0f, 1f, 0f,
            -1f, 0f, 1f, 0f, 1f, 0f,
            1f, 0f, 1f, 0f, 1f, 0f,
            1f, 0f, -1f, 0f, 1f, 0f
        )
        val idx = shortArrayOf(0, 1, 2, 0, 2, 3)
        return MeshData(verts, idx)
    }

    /**
     * Appends strict outward GL_CCW triangles for a lat-lon sphere/capsule grid where
     * `northIdx` is at +Y (lat = 0), intermediate rings span `1 until latSegs` (width `lonSegs + 1`),
     * and `southIdx` is at -Y (lat = latSegs).
     */
    private fun appendPolarLatLonIndices(
        indices: MutableList<Short>,
        northIdx: Short,
        southIdx: Short,
        latSegs: Int,
        lonSegs: Int
    ) {
        val stride = lonSegs + 1
        val firstRingBase = 1

        // North cap: (northIdx, ring1[lon+1], ring1[lon])
        for (lon in 0 until lonSegs) {
            val b = (firstRingBase + lon).toShort()
            val c = (firstRingBase + lon + 1).toShort()
            indices.add(northIdx); indices.add(c); indices.add(b)
        }

        // Intermediate quad strips: (a, d, b) and (d, c, b)
        for (lat in 1 until latSegs - 1) {
            val r0 = firstRingBase + (lat - 1) * stride
            val r1 = firstRingBase + lat * stride
            for (lon in 0 until lonSegs) {
                val a = (r0 + lon).toShort()
                val b = (r1 + lon).toShort()
                val c = (r1 + lon + 1).toShort()
                val d = (r0 + lon + 1).toShort()
                indices.add(a); indices.add(d); indices.add(b)
                indices.add(d); indices.add(c); indices.add(b)
            }
        }

        // South cap: (ringLast[lon], ringLast[lon+1], southIdx)
        val lastRingBase = firstRingBase + (latSegs - 2) * stride
        for (lon in 0 until lonSegs) {
            val a = (lastRingBase + lon).toShort()
            val d = (lastRingBase + lon + 1).toShort()
            indices.add(a); indices.add(d); indices.add(southIdx)
        }
    }

    /**
     * Sweeps a closed tube with hemispherical end caps along a planar XY curve (`z = 0`),
     * appending positions and outward CCW triangle indices into [positions] / [indices].
     */
    private fun appendXYPlaneSweptTube(
        positions: MutableList<Float>,
        indices: MutableList<Short>,
        path: List<FloatArray>,
        radius: Float,
        radialSegs: Int,
        capRings: Int
    ) {
        val n = path.size
        if (n < 2) return

        val tangents = Array(n) { FloatArray(2) }
        for (i in 0 until n) {
            val prev = path[max(0, i - 1)]
            val next = path[min(n - 1, i + 1)]
            val dx = next[0] - prev[0]
            val dy = next[1] - prev[1]
            val len = max(1e-6f, sqrt(dx * dx + dy * dy))
            tangents[i][0] = dx / len
            tangents[i][1] = dy / len
        }

        val stride = radialSegs + 1
        val startVertexBase = positions.size / 3

        fun emitRing(cx: Float, cy: Float, cz: Float, nx: Float, ny: Float, ringRadius: Float) {
            for (s in 0..radialSegs) {
                val phi = (s.toFloat() / radialSegs) * (2f * PI.toFloat())
                val cosPhi = cos(phi)
                val sinPhi = sin(phi)
                positions.add(cx + ringRadius * cosPhi * nx)
                positions.add(cy + ringRadius * cosPhi * ny)
                positions.add(cz + ringRadius * sinPhi)
            }
        }

        // Start hemisphere apex
        val startApexIdx = startVertexBase.toShort()
        val t0x = tangents[0][0]
        val t0y = tangents[0][1]
        positions.add(path[0][0] - radius * t0x)
        positions.add(path[0][1] - radius * t0y)
        positions.add(path[0][2])

        // Start hemisphere intermediate rings (apex -> ring 0)
        for (k in capRings - 1 downTo 1) {
            val alpha = (k.toFloat() / capRings) * (PI.toFloat() * 0.5f)
            val offset = radius * sin(alpha)
            val r = radius * cos(alpha)
            emitRing(
                path[0][0] - offset * t0x,
                path[0][1] - offset * t0y,
                path[0][2],
                -t0y,
                t0x,
                r
            )
        }

        for (i in 0 until n) {
            val tx = tangents[i][0]
            val ty = tangents[i][1]
            emitRing(path[i][0], path[i][1], path[i][2], -ty, tx, radius)
        }

        // End hemisphere intermediate rings (ring n-1 -> end apex)
        val tLastX = tangents[n - 1][0]
        val tLastY = tangents[n - 1][1]
        for (k in 1 until capRings) {
            val alpha = (k.toFloat() / capRings) * (PI.toFloat() * 0.5f)
            val offset = radius * sin(alpha)
            val r = radius * cos(alpha)
            emitRing(
                path[n - 1][0] + offset * tLastX,
                path[n - 1][1] + offset * tLastY,
                path[n - 1][2],
                -tLastY,
                tLastX,
                r
            )
        }

        val endApexIdx = (positions.size / 3).toShort()
        positions.add(path[n - 1][0] + radius * tLastX)
        positions.add(path[n - 1][1] + radius * tLastY)
        positions.add(path[n - 1][2])

        val firstRingStart = startVertexBase + 1
        // Start cap fan around startApexIdx
        for (s in 0 until radialSegs) {
            val a = (firstRingStart + s).toShort()
            val d = (firstRingStart + s + 1).toShort()
            indices.add(startApexIdx); indices.add(d); indices.add(a)
        }

        // All rings from first start-cap ring through last end-cap ring share outward CCW (a, d, b) / (d, c, b)
        val totalRings = (capRings - 1) * 2 + n
        for (ring in 0 until totalRings - 1) {
            val r0 = firstRingStart + ring * stride
            val r1 = firstRingStart + (ring + 1) * stride
            for (s in 0 until radialSegs) {
                val a = (r0 + s).toShort()
                val b = (r1 + s).toShort()
                val c = (r1 + s + 1).toShort()
                val d = (r0 + s + 1).toShort()
                indices.add(a); indices.add(d); indices.add(b)
                indices.add(d); indices.add(c); indices.add(b)
            }
        }

        // End cap fan around endApexIdx
        val lastRingStart = firstRingStart + (totalRings - 1) * stride
        for (s in 0 until radialSegs) {
            val a = (lastRingStart + s).toShort()
            val d = (lastRingStart + s + 1).toShort()
            indices.add(a); indices.add(d); indices.add(endApexIdx)
        }
    }

    private fun wrapAngleRad(angle: Float): Float {
        var a = angle
        val twoPi = 2f * PI.toFloat()
        while (a > PI.toFloat()) a -= twoPi
        while (a < -PI.toFloat()) a += twoPi
        return a
    }

    private fun min(a: Int, b: Int): Int = if (a < b) a else b

    private fun buildWithSmoothNormals(
        positions: List<Float>,
        indices: List<Short>
    ): MeshData {
        val vertCount = positions.size / 3
        val normals = FloatArray(positions.size)

        var i = 0
        while (i + 2 < indices.size) {
            val i0 = indices[i].toInt() and 0xFFFF
            val i1 = indices[i + 1].toInt() and 0xFFFF
            val i2 = indices[i + 2].toInt() and 0xFFFF

            val p0x = positions[i0 * 3]
            val p0y = positions[i0 * 3 + 1]
            val p0z = positions[i0 * 3 + 2]

            val ux = positions[i1 * 3] - p0x
            val uy = positions[i1 * 3 + 1] - p0y
            val uz = positions[i1 * 3 + 2] - p0z

            val vx = positions[i2 * 3] - p0x
            val vy = positions[i2 * 3 + 1] - p0y
            val vz = positions[i2 * 3 + 2] - p0z

            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx

            normals[i0 * 3] += nx; normals[i0 * 3 + 1] += ny; normals[i0 * 3 + 2] += nz
            normals[i1 * 3] += nx; normals[i1 * 3 + 1] += ny; normals[i1 * 3 + 2] += nz
            normals[i2 * 3] += nx; normals[i2 * 3 + 1] += ny; normals[i2 * 3 + 2] += nz
            i += 3
        }

        val interleaved = FloatArray(vertCount * 6)
        for (v in 0 until vertCount) {
            val pIdx = v * 3
            val outIdx = v * 6
            interleaved[outIdx] = positions[pIdx]
            interleaved[outIdx + 1] = positions[pIdx + 1]
            interleaved[outIdx + 2] = positions[pIdx + 2]

            val nx = normals[pIdx]
            val ny = normals[pIdx + 1]
            val nz = normals[pIdx + 2]
            val len = max(1e-12f, sqrt(nx * nx + ny * ny + nz * nz))
            interleaved[outIdx + 3] = nx / len
            interleaved[outIdx + 4] = ny / len
            interleaved[outIdx + 5] = nz / len
        }

        return MeshData(interleaved, indices.toShortArray())
    }
}

package com.shanchi.assistant.service.threed

import android.opengl.Matrix
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.VertexBuffer
import com.google.android.filament.gltfio.MaterialProvider
import com.google.android.filament.gltfio.UbershaderProvider
import com.shanchi.assistant.core.model.BubbleStyle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Renders the soft ground shadow, reactive aura ring, and state accents
 * (thinking clouds, listening sound bars, speaking sparkles, `?` badge, hearts, `Zzz`)
 * inside a Filament [Scene].
 */
internal class FilamentStateAccents(
    private val engine: Engine,
    private val materialProvider: UbershaderProvider,
    private val scene: Scene
) {
    private data class AccentMesh(
        val vertexBuffer: VertexBuffer,
        val indexBuffer: IndexBuffer
    ) {
        fun destroy(engine: Engine) {
            engine.destroyVertexBuffer(vertexBuffer)
            engine.destroyIndexBuffer(indexBuffer)
        }
    }

    private class AccentNode(
        val entity: Int,
        val material: MaterialInstance?,
        var inScene: Boolean = false
    )

    private val uvMap = IntArray(8)
    private val mvpScratch = FloatArray(16)
    private val entitiesToDestroy = ArrayList<Int>()
    private val meshesToDestroy = ArrayList<AccentMesh>()
    private val materialsToDestroy = ArrayList<MaterialInstance>()

    private val shadowMesh = createSoftShadowMesh()
    private val sphereMesh = createAccentMesh(MeshBuilder3D.sphereData())
    private val capsuleMesh = createAccentMesh(MeshBuilder3D.capsuleData(0.32f, 0.55f))
    private val starMesh = createAccentMesh(MeshBuilder3D.fourPointStarData(0.034f, 0.012f, 0.009f))
    private val heartMesh = createAccentMesh(MeshBuilder3D.heartData(0.065f, 0.022f))
    private val questionHookMesh = createAccentMesh(MeshBuilder3D.questionMarkHookData(0.11f, 0.018f))
    private val sleepZMesh = createAccentMesh(MeshBuilder3D.sleepZData(0.080f, 0.098f, 0.015f))

    private val shadowNode = createNode(shadowMesh, hasVertexColors = true)
    private val auraRingNode = createNode(shadowMesh, hasVertexColors = true)
    private val thinkNodes = List(3) { createNode(sphereMesh) }
    private val listenBarNodes = List(2) { createNode(capsuleMesh) }
    private val speakStarNodes = List(2) { createNode(starMesh) }
    private val confirmHookNode = createNode(questionHookMesh)
    private val confirmDotNode = createNode(sphereMesh)
    private val happyHeartNode = createNode(heartMesh)
    private val happyStarNode = createNode(starMesh)
    private val napZNodes = List(2) { createNode(sleepZMesh) }

    fun update(anim: Mascot3DAnimState, style: BubbleStyle, hopOffset: Float, shakeX: Float) {
        val shadowScale = (0.52f + anim.sitWeight * 0.05f - hopOffset * 0.35f).coerceIn(0.28f, 0.60f)
        setNodeState(
            shadowNode,
            visible = true,
            tx = shakeX, ty = -0.50f, tz = 0f,
            rx = 0f, ry = 0f, rz = 0f,
            sx = shadowScale, sy = 1f, sz = shadowScale * 0.72f,
            r = 0.06f, g = 0.09f, b = 0.16f, a = 0.34f
        )

        val rippleEnergy = max(
            anim.listenWeight * (0.50f + anim.audioLevel * 0.50f),
            anim.speakWeight * (0.45f + anim.speakCadence * 0.55f)
        )
        val haloEnergy = max(anim.thinkWeight * 0.52f, max(anim.confirmWeight * 0.78f, anim.errorWeight * 0.80f))
        val auraEnergy = max(rippleEnergy, haloEnergy)
        val auraPulse = 0.76f + 0.10f * sin(anim.timeSec * 4.2f) + anim.audioLevel * 0.14f
        setNodeState(
            auraRingNode,
            visible = auraEnergy > 0.04f,
            tx = shakeX, ty = -0.495f, tz = 0f,
            rx = 0f, ry = 0f, rz = 0f,
            sx = auraPulse, sy = 1f, sz = auraPulse * 0.76f,
            r = anim.accentR, g = anim.accentG, b = anim.accentB, a = auraEnergy * 0.48f
        )

        val topAnchor = if (style == BubbleStyle.SIRI_ORB) 0.45f else 0.52f

        // 1. Thinking dots
        val dotColors = arrayOf(
            floatArrayOf(0.38f, 0.65f, 0.98f),
            floatArrayOf(0.51f, 0.55f, 0.97f),
            floatArrayOf(0.75f, 0.52f, 0.99f)
        )
        for (i in 0 until 3) {
            val bob = sin(anim.timeSec * 4.2f - i * 0.9f) * 0.032f
            val r = (0.044f + i * 0.015f) * anim.thinkWeight
            setNodeState(
                thinkNodes[i],
                visible = anim.thinkWeight > 0.05f,
                tx = shakeX + 0.30f + i * 0.11f,
                ty = (topAnchor - 0.14f) + i * 0.12f + bob,
                tz = 0.10f,
                rx = 0f, ry = 0f, rz = 0f,
                sx = r, sy = r, sz = r,
                r = dotColors[i][0], g = dotColors[i][1], b = dotColors[i][2],
                a = anim.thinkWeight * 0.95f
            )
        }

        // 2. Listening sound bars
        val pulse = 0.55f + anim.audioLevel * 0.95f + 0.18f * sin(anim.timeSec * 8f)
        for (i in 0 until 2) {
            val side = if (i == 0) -1f else 1f
            setNodeState(
                listenBarNodes[i],
                visible = anim.listenWeight > 0.05f,
                tx = shakeX + side * (0.50f + anim.audioLevel * 0.06f),
                ty = 0.19f,
                tz = 0.05f,
                rx = 0f, ry = 0f, rz = side * -12f,
                sx = 0.065f, sy = 0.11f * pulse * anim.listenWeight, sz = 0.065f,
                r = 0.16f, g = 0.85f, b = 0.96f, a = anim.listenWeight * 0.90f
            )
        }

        // 3. Speaking sparkles
        val s1 = anim.speakWeight * (0.65f + anim.speakCadence * 0.55f)
        val bob1 = sin(anim.timeSec * 5.2f) * 0.03f
        setNodeState(
            speakStarNodes[0],
            visible = anim.speakWeight > 0.08f,
            tx = shakeX - 0.46f, ty = 0.37f + bob1, tz = 0.14f,
            rx = 0f, ry = anim.timeSec * 40f, rz = 0f,
            sx = s1, sy = s1, sz = s1,
            r = 1.0f, g = 0.86f, b = 0.36f, a = anim.speakWeight * 0.92f
        )
        setNodeState(
            speakStarNodes[1],
            visible = anim.speakWeight > 0.08f,
            tx = shakeX + 0.48f, ty = 0.29f - bob1, tz = 0.14f,
            rx = 0f, ry = -anim.timeSec * 35f, rz = 0f,
            sx = s1 * 0.82f, sy = s1 * 0.82f, sz = s1 * 0.82f,
            r = 0.22f, g = 0.88f, b = 0.78f, a = anim.speakWeight * 0.88f
        )

        // 4. Confirmation `?` badge
        val confirmBob = sin(anim.timeSec * 4.0f) * 0.035f
        val confirmScale = anim.confirmWeight * 1.05f
        val bx = shakeX + 0.45f
        val by = topAnchor - 0.05f + confirmBob
        setNodeState(
            confirmHookNode,
            visible = anim.confirmWeight > 0.05f,
            tx = bx, ty = by + 0.025f, tz = 0.14f,
            rx = 0f, ry = 0f, rz = 0f,
            sx = confirmScale, sy = confirmScale, sz = confirmScale,
            r = 0.98f, g = 0.65f, b = 0.08f, a = anim.confirmWeight
        )
        setNodeState(
            confirmDotNode,
            visible = anim.confirmWeight > 0.05f,
            tx = bx, ty = by - 0.038f, tz = 0.14f,
            rx = 0f, ry = 0f, rz = 0f,
            sx = 0.022f * confirmScale, sy = 0.022f * confirmScale, sz = 0.022f * confirmScale,
            r = 0.98f, g = 0.65f, b = 0.08f, a = anim.confirmWeight
        )

        // 5. Happy heart & star
        val happyStrength = max(
            if (anim.happyTime > 0f) sin((1f - anim.happyTime / Mascot3DScene.HAPPY_DURATION_SEC) * PI.toFloat()) else 0f,
            anim.waveWeight * 0.78f
        )
        val rise = (1f - happyStrength) * 0.12f
        setNodeState(
            happyHeartNode,
            visible = happyStrength > 0.08f,
            tx = shakeX + 0.40f, ty = 0.39f + rise, tz = 0.16f,
            rx = 0f, ry = sin(anim.timeSec * 4f) * 18f, rz = -10f,
            sx = happyStrength, sy = happyStrength, sz = happyStrength,
            r = 0.99f, g = 0.42f, b = 0.58f, a = happyStrength
        )
        setNodeState(
            happyStarNode,
            visible = happyStrength > 0.08f,
            tx = shakeX - 0.42f, ty = 0.35f + rise * 0.8f, tz = 0.15f,
            rx = 0f, ry = anim.timeSec * 65f, rz = 0f,
            sx = happyStrength * 0.9f, sy = happyStrength * 0.9f, sz = happyStrength * 0.9f,
            r = 1.0f, g = 0.88f, b = 0.42f, a = happyStrength
        )

        // 6. Nap Zzz
        for (i in 0 until 2) {
            val p = (anim.timeSec * 0.48f + i * 0.5f) % 1f
            val alpha = anim.napWeight * sin(p * PI.toFloat()).coerceIn(0f, 1f) * 0.92f
            val zs = (0.62f + p * 0.38f) * anim.napWeight
            setNodeState(
                napZNodes[i],
                visible = anim.napWeight > 0.22f && alpha > 0.03f,
                tx = shakeX + 0.32f + p * 0.16f + i * 0.05f,
                ty = 0.33f + p * 0.26f,
                tz = 0.15f,
                rx = 0f, ry = 0f, rz = -8f + p * 12f,
                sx = zs, sy = zs, sz = zs,
                r = 0.52f, g = 0.78f, b = 1.0f, a = alpha
            )
        }
    }

    fun destroy() {
        val rm = engine.renderableManager
        val tm = engine.transformManager
        for (entity in entitiesToDestroy) {
            scene.removeEntity(entity)
            if (rm.hasComponent(entity)) rm.destroy(entity)
            if (tm.hasComponent(entity)) tm.destroy(entity)
            EntityManager.get().destroy(entity)
        }
        entitiesToDestroy.clear()
        for (mat in materialsToDestroy) {
            runCatching { engine.destroyMaterialInstance(mat) }
        }
        materialsToDestroy.clear()
        for (mesh in meshesToDestroy) {
            mesh.destroy(engine)
        }
        meshesToDestroy.clear()
    }

    private fun setNodeState(
        node: AccentNode,
        visible: Boolean,
        tx: Float, ty: Float, tz: Float,
        rx: Float, ry: Float, rz: Float,
        sx: Float, sy: Float, sz: Float,
        r: Float, g: Float, b: Float, a: Float
    ) {
        if (!visible) {
            if (node.inScene) {
                scene.removeEntity(node.entity)
                node.inScene = false
            }
            return
        }
        if (!node.inScene) {
            scene.addEntity(node.entity)
            node.inScene = true
        }
        node.material?.let { mi ->
            if (mi.material.hasParameter("baseColorFactor")) {
                mi.setParameter("baseColorFactor", r, g, b, a.coerceIn(0f, 1f))
            }
        }
        val tm = engine.transformManager
        if (tm.hasComponent(node.entity)) {
            Matrix.setIdentityM(mvpScratch, 0)
            Matrix.translateM(mvpScratch, 0, tx, ty, tz)
            if (ry != 0f) Matrix.rotateM(mvpScratch, 0, ry, 0f, 1f, 0f)
            if (rx != 0f) Matrix.rotateM(mvpScratch, 0, rx, 1f, 0f, 0f)
            if (rz != 0f) Matrix.rotateM(mvpScratch, 0, rz, 0f, 0f, 1f)
            Matrix.scaleM(mvpScratch, 0, sx, sy, sz)
            tm.setTransform(tm.getInstance(node.entity), mvpScratch)
        }
    }

    private fun createNode(mesh: AccentMesh, hasVertexColors: Boolean = false): AccentNode {
        val key = MaterialProvider.MaterialKey().apply {
            unlit = true
            doubleSided = true
            alphaMode = 2 // BLEND
            this.hasVertexColors = hasVertexColors
        }
        val mat = materialProvider.createMaterialInstance(key, uvMap, "accent", null)
        if (mat != null) {
            materialsToDestroy.add(mat)
        }
        val entity = EntityManager.get().create()
        entitiesToDestroy.add(entity)
        engine.transformManager.create(entity)
        val builder = RenderableManager.Builder(1)
            .boundingBox(Box(0f, 0f, 0f, 2f, 2f, 2f))
            .culling(false)
            .castShadows(false)
            .receiveShadows(false)
            .geometry(
                0,
                RenderableManager.PrimitiveType.TRIANGLES,
                mesh.vertexBuffer,
                mesh.indexBuffer
            )
        if (mat != null) {
            builder.material(0, mat)
        }
        builder.build(engine, entity)
        return AccentNode(entity, mat)
    }

    private fun createAccentMesh(data: MeshData): AccentMesh {
        val vertCount = data.vertices.size / 6
        val vBytes = ByteBuffer.allocateDirect(vertCount * 5 * 4).order(ByteOrder.nativeOrder())
        val vFloats = vBytes.asFloatBuffer()
        for (i in 0 until vertCount) {
            val base = i * 6
            vFloats.put(data.vertices[base])
            vFloats.put(data.vertices[base + 1])
            vFloats.put(data.vertices[base + 2])
            vFloats.put(0f)
            vFloats.put(0f)
        }
        vBytes.rewind()

        val iBytes = ByteBuffer.allocateDirect(data.indices.size * 2).order(ByteOrder.nativeOrder())
        iBytes.asShortBuffer().put(data.indices)
        iBytes.rewind()

        val vb = VertexBuffer.Builder()
            .vertexCount(vertCount)
            .bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 20)
            .attribute(VertexBuffer.VertexAttribute.UV0, 0, VertexBuffer.AttributeType.FLOAT2, 12, 20)
            .build(engine)
        vb.setBufferAt(engine, 0, vBytes)

        val ib = IndexBuffer.Builder()
            .indexCount(data.indices.size)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        ib.setBuffer(engine, iBytes)

        return AccentMesh(vb, ib).also { meshesToDestroy.add(it) }
    }

    private fun createSoftShadowMesh(): AccentMesh {
        val segs = 28
        val vertCount = 1 + 2 * (segs + 1)
        // [x, y, z, u, v, r, g, b, a] = 9 floats = 36 bytes per vertex
        val vBytes = ByteBuffer.allocateDirect(vertCount * 36).order(ByteOrder.nativeOrder())
        val vf = vBytes.asFloatBuffer()

        fun putVert(x: Float, z: Float, alpha: Float) {
            vf.put(x); vf.put(0f); vf.put(z)
            vf.put(0f); vf.put(0f)
            vf.put(1f); vf.put(1f); vf.put(1f); vf.put(alpha)
        }

        putVert(0f, 0f, 1.0f)
        for (ring in 0 until 2) {
            val radius = if (ring == 0) 0.55f else 1.0f
            val alpha = if (ring == 0) 0.48f else 0.0f
            for (s in 0..segs) {
                val phi = (s.toFloat() / segs) * (2f * PI.toFloat())
                putVert(cos(phi) * radius, sin(phi) * radius, alpha)
            }
        }
        vBytes.rewind()

        val indices = ArrayList<Short>(segs * 9)
        val stride = segs + 1
        for (s in 0 until segs) {
            indices.add(0.toShort())
            indices.add((1 + s + 1).toShort())
            indices.add((1 + s).toShort())
        }
        val r0 = 1
        val r1 = 1 + stride
        for (s in 0 until segs) {
            val a = (r0 + s).toShort()
            val b = (r1 + s).toShort()
            val c = (r1 + s + 1).toShort()
            val d = (r0 + s + 1).toShort()
            indices.add(a); indices.add(d); indices.add(b)
            indices.add(d); indices.add(c); indices.add(b)
        }

        val iBytes = ByteBuffer.allocateDirect(indices.size * 2).order(ByteOrder.nativeOrder())
        iBytes.asShortBuffer().put(indices.toShortArray())
        iBytes.rewind()

        val vb = VertexBuffer.Builder()
            .vertexCount(vertCount)
            .bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 36)
            .attribute(VertexBuffer.VertexAttribute.UV0, 0, VertexBuffer.AttributeType.FLOAT2, 12, 36)
            .attribute(VertexBuffer.VertexAttribute.COLOR, 0, VertexBuffer.AttributeType.FLOAT4, 20, 36)
            .build(engine)
        vb.setBufferAt(engine, 0, vBytes)

        val ib = IndexBuffer.Builder()
            .indexCount(indices.size)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        ib.setBuffer(engine, iBytes)

        return AccentMesh(vb, ib).also { meshesToDestroy.add(it) }
    }
}

private fun MeshBuilder3D.sphereData(): MeshData =
    ellipsoidData(1f, 1f, 1f, latSegs = 16, lonSegs = 22)

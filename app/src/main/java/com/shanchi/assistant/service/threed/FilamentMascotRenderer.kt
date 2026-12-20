package com.shanchi.assistant.service.threed

import android.content.Context
import android.view.Surface
import android.view.TextureView
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.shanchi.assistant.core.model.BubbleStyle
import java.nio.ByteBuffer

/**
 * Transparent Google Filament + `gltfio` renderer attached to a [TextureView] for
 * `.glb` mascot rendering in [com.shanchi.assistant.core.model.BubbleDisplayMode.LIVELY].
 *
 * All methods must run on the Android main/UI thread.
 */
internal class FilamentMascotRenderer(
    private val context: Context,
    private val textureView: TextureView
) {
    private val runtime = FilamentSharedRuntime.acquire()
    private val engine: Engine = runtime.engine

    private val renderer: Renderer = engine.createRenderer().apply {
        clearOptions = clearOptions.apply {
            clear = true
            clearColor = floatArrayOf(0f, 0f, 0f, 0f)
        }
    }
    private val scene: Scene = engine.createScene().apply {
        skybox = null
    }
    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity).apply {
        lookAt(
            0.0, 0.28, 2.84,
            0.0, 0.09, 0.0,
            0.0, 1.0, 0.0
        )
    }
    private val view: View = engine.createView().apply {
        this.scene = this@FilamentMascotRenderer.scene
        this.camera = this@FilamentMascotRenderer.camera
        blendMode = View.BlendMode.TRANSLUCENT
        multiSampleAntiAliasingOptions = multiSampleAntiAliasingOptions.apply {
            enabled = true
            sampleCount = 4
        }
    }

    private val indirectLight: IndirectLight
    private val keyLightEntity: Int
    private val rimLightEntity: Int

    private val assetLoader = AssetLoader(engine, runtime.materialProvider, EntityManager.get())
    private val resourceLoader = ResourceLoader(engine)
    private val accents = FilamentStateAccents(engine, runtime.materialProvider, scene)

    private var swapChain: SwapChain? = null
    private var currentStyle: BubbleStyle? = null
    private var currentAsset: FilamentAsset? = null
    private var rigAnimator: GlbRigAnimator? = null
    private var destroyed = false

    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply {
        isOpaque = false
        renderCallback = object : UiHelper.RendererCallback {
            override fun onNativeWindowChanged(surface: Surface) {
                swapChain?.let { old ->
                    engine.destroySwapChain(old)
                    swapChain = null
                }
                swapChain = engine.createSwapChain(surface, swapChainFlags)
            }

            override fun onDetachedFromSurface() {
                swapChain?.let { old ->
                    engine.destroySwapChain(old)
                    swapChain = null
                }
                engine.flushAndWait()
            }

            override fun onResized(width: Int, height: Int) {
                if (width <= 0 || height <= 0) return
                view.viewport = Viewport(0, 0, width, height)
                val aspect = width.toDouble() / height.toDouble()
                camera.setProjection(36.0, aspect, 0.5, 20.0, Camera.Fov.VERTICAL)
            }
        }
    }

    init {
        textureView.isOpaque = false

        // Warm studio 3-band irradiance keeps pastel shadows bright & clean (matching Figma)
        val studioSh = floatArrayOf(
            0.94f, 0.92f, 0.90f,
            0.14f, 0.14f, 0.15f,
            0.08f, 0.08f, 0.09f,
            0.03f, 0.02f, 0.01f,
            0f, 0f, 0f,
            0f, 0f, 0f,
            0f, 0f, 0f,
            0f, 0f, 0f,
            0f, 0f, 0f
        )
        indirectLight = IndirectLight.Builder()
            .irradiance(3, studioSh)
            .intensity(28_000f)
            .build(engine)
        scene.indirectLight = indirectLight

        keyLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1.0f, 0.97f, 0.93f)
            .intensity(88_000f)
            .direction(-0.36f, -0.78f, -0.52f)
            .castShadows(false)
            .build(engine, keyLightEntity)
        scene.addEntity(keyLightEntity)

        rimLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.84f, 0.91f, 1.0f)
            .intensity(36_000f)
            .direction(0.68f, -0.25f, -0.68f)
            .castShadows(false)
            .build(engine, rimLightEntity)
        scene.addEntity(rimLightEntity)

        if (textureView.width > 0 && textureView.height > 0) {
            uiHelper.setDesiredSize(textureView.width, textureView.height)
        }
        uiHelper.attachTo(textureView)
    }

    fun loadStyle(style: BubbleStyle): Boolean {
        if (destroyed) return false
        if (currentStyle == style && currentAsset != null) return true
        unloadCurrentAsset()

        val assetPath = GlbMascotSpec.assetPathFor(style) ?: return false
        val buffer = readAssetToDirectBuffer(assetPath) ?: return false
        val asset = assetLoader.createAsset(buffer) ?: return false
        runCatching {
            resourceLoader.loadResources(asset)
            asset.releaseSourceData()
        }.onFailure {
            assetLoader.destroyAsset(asset)
            return false
        }

        val animator = GlbRigAnimator(engine, asset, style)
        val lightSet = asset.lightEntities.toHashSet()
        val nonLightEntities = asset.entities.filter { it !in lightSet }.toIntArray()
        scene.addEntities(nonLightEntities)
        currentStyle = style
        currentAsset = asset
        rigAnimator = animator
        return true
    }

    fun renderFrame(
        frameTimeNanos: Long,
        style: BubbleStyle,
        anim: Mascot3DAnimState,
        hopOffset: Float,
        shakeX: Float
    ) {
        if (destroyed || !uiHelper.isReadyToRender) return
        val sc = swapChain ?: return

        rigAnimator?.apply(anim, hopOffset, shakeX)
        accents.update(anim, style, hopOffset, shakeX)

        if (renderer.beginFrame(sc, frameTimeNanos)) {
            renderer.render(view)
            renderer.endFrame()
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true

        uiHelper.detach()
        unloadCurrentAsset()
        accents.destroy()

        scene.removeEntity(keyLightEntity)
        scene.removeEntity(rimLightEntity)
        engine.lightManager.destroy(keyLightEntity)
        engine.lightManager.destroy(rimLightEntity)
        EntityManager.get().destroy(keyLightEntity)
        EntityManager.get().destroy(rimLightEntity)

        engine.destroyIndirectLight(indirectLight)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)

        swapChain?.let { engine.destroySwapChain(it) }
        swapChain = null

        resourceLoader.destroy()
        assetLoader.destroy()
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyRenderer(renderer)

        FilamentSharedRuntime.release()
    }

    private fun unloadCurrentAsset() {
        rigAnimator?.let { anim ->
            anim.destroy()
            rigAnimator = null
        }
        currentAsset?.let { asset ->
            scene.removeEntities(asset.entities)
            assetLoader.destroyAsset(asset)
            currentAsset = null
        }
        currentStyle = null
    }

    private fun readAssetToDirectBuffer(assetPath: String): ByteBuffer? =
        runCatching {
            context.assets.open(assetPath).use { input ->
                val bytes = input.readBytes()
                ByteBuffer.allocateDirect(bytes.size).apply {
                    put(bytes)
                    rewind()
                }
            }
        }.getOrNull()
}

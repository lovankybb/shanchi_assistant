package com.shanchi.assistant.service.threed

import com.google.android.filament.Engine
import com.google.android.filament.Filament
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils

/**
 * Reference-counted shared Google Filament [Engine] and [UbershaderProvider] for
 * [Mascot3DTextureView] instances (overlay + settings preview).
 *
 * All methods must be invoked on the Android main/UI thread.
 */
internal object FilamentSharedRuntime {

    data class Handle(
        val engine: Engine,
        val materialProvider: UbershaderProvider
    )

    private var initialized = false
    private var refCount = 0
    private var engine: Engine? = null
    private var materialProvider: UbershaderProvider? = null

    fun acquire(): Handle {
        ensureInitialized()
        val currentEngine = engine ?: Engine.create().also { engine = it }
        val currentProvider = materialProvider ?: UbershaderProvider(currentEngine).also {
            materialProvider = it
        }
        refCount += 1
        return Handle(currentEngine, currentProvider)
    }

    fun release() {
        if (refCount <= 0) return
        refCount -= 1
        if (refCount == 0) {
            materialProvider?.let { provider ->
                runCatching { provider.destroyMaterials() }
                runCatching { provider.destroy() }
            }
            materialProvider = null
            engine?.let { eng ->
                runCatching { eng.flushAndWait() }
                runCatching { eng.destroy() }
            }
            engine = null
        }
    }

    private fun ensureInitialized() {
        if (initialized) return
        Filament.init()
        Gltfio.init()
        Utils.init()
        initialized = true
    }
}

/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Graphics
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container
import java.awt.Window as AwtWindow
import javax.swing.SwingUtilities

internal object DesktopSkikoMemory {
    const val GPU_RESOURCE_CACHE_LIMIT_PROP = "skiko.gpu.resourceCacheLimit"
    const val GPU_RESOURCE_CACHE_LIMIT_PROP_VALUE = "48M"
    const val GPU_RESOURCE_CACHE_LIMIT_BYTES = 48L * 1024L * 1024L
    const val CPU_RESOURCE_CACHE_LIMIT_BYTES = 16 * 1024 * 1024
    const val FONT_CACHE_LIMIT_BYTES = 8 * 1024 * 1024

    fun configureProcessDefaults() {
        if (System.getProperty(GPU_RESOURCE_CACHE_LIMIT_PROP).isNullOrBlank()) {
            System.setProperty(GPU_RESOURCE_CACHE_LIMIT_PROP, GPU_RESOURCE_CACHE_LIMIT_PROP_VALUE)
        }
    }

    fun applyCpuCacheLimits() {
        runCatching {
            Graphics.resourceCacheTotalLimit = CPU_RESOURCE_CACHE_LIMIT_BYTES
            Graphics.fontCacheLimit = FONT_CACHE_LIMIT_BYTES
        }
    }

    fun applyWindowResourceCaps(
        window: AwtWindow?,
        gpuLimitBytes: Long = GPU_RESOURCE_CACHE_LIMIT_BYTES,
    ) {
        applyCpuCacheLimits()
        if (window == null) return
        runOnEdt {
            forEachDirectContext(window) { context ->
                context.resourceCacheLimit = gpuLimitBytes
            }
        }
    }

    fun trimForBackground(window: AwtWindow?) {
        runCatching { Graphics.purgeAllCaches() }
        if (window == null) return
        runOnEdt {
            forEachDirectContext(window) { context ->
                purgeDirectContext(context)
            }
        }
    }

    private fun purgeDirectContext(context: DirectContext) {
        // Newer Skiko builds may expose freeGpuResources(); setting limit 0 purges unlocked resources now.
        if (!invokeZeroArgIfPresent(context, "freeGpuResources")) {
            context.resourceCacheLimit = 0L
            context.flush()
            context.submit(false)
        }
    }

    private fun runOnEdt(action: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) {
            runCatching(action)
        } else {
            SwingUtilities.invokeLater { runCatching(action) }
        }
    }

    private fun forEachDirectContext(window: AwtWindow, action: (DirectContext) -> Unit) {
        for (layer in collectSkiaLayers(window)) {
            if (!isDirectContextSafeOnEdt(layer.renderApi)) continue
            if (readBooleanField(layer, "isDisposed") == true) continue
            val redrawerManager = readField(layer, "redrawerManager") ?: continue
            val redrawer = readField(redrawerManager, "redrawer") ?: continue
            val drawLock = readField(redrawer, "drawLock")
            val apply = {
                val contextHandler = readField(redrawer, "contextHandler")
                val context = contextHandler?.let { readField(it, "context") as? DirectContext }
                if (context != null && !context.isClosed) {
                    runCatching { action(context) }
                }
            }
            if (drawLock != null) {
                synchronized(drawLock) { apply() }
            } else {
                apply()
            }
        }
    }

    // OpenGL requires its context to be current on the calling thread; Skiko applies the system property cap there.
    internal fun isDirectContextSafeOnEdt(api: GraphicsApi): Boolean =
        api == GraphicsApi.DIRECT3D || api == GraphicsApi.METAL || api == GraphicsApi.VULKAN

    internal fun collectSkiaLayers(root: Component): List<SkiaLayer> {
        val layers = ArrayList<SkiaLayer>(2)
        val stack = ArrayDeque<Component>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current is SkiaLayer) {
                layers.add(current)
            }
            if (current is Container) {
                val count = current.componentCount
                for (i in 0 until count) {
                    stack.addLast(current.getComponent(i))
                }
            }
        }
        return layers
    }

    private fun readField(target: Any, fieldName: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null && cls != Any::class.java) {
            val field = runCatching { cls.getDeclaredField(fieldName) }.getOrNull()
            if (field != null) {
                return runCatching {
                    field.isAccessible = true
                    field.get(target)
                }.getOrNull()
            }
            cls = cls.superclass
        }
        return null
    }

    private fun readBooleanField(target: Any, fieldName: String): Boolean? =
        readField(target, fieldName) as? Boolean

    private fun invokeZeroArgIfPresent(target: Any, methodName: String): Boolean {
        val method = runCatching { target.javaClass.getMethod(methodName) }.getOrNull() ?: return false
        return runCatching {
            method.invoke(target)
            true
        }.getOrDefault(false)
    }
}

/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import app.revera.desktop.DesktopSkikoMemory
import org.jetbrains.skia.Graphics
import org.jetbrains.skiko.GraphicsApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopSkikoMemoryTest {

    @Test
    fun configureProcessDefaultsSetsGpuCacheLimitUnlessOverridden() {
        val prop = DesktopSkikoMemory.GPU_RESOURCE_CACHE_LIMIT_PROP
        val previous = System.getProperty(prop)
        try {
            System.clearProperty(prop)
            DesktopSkikoMemory.configureProcessDefaults()
            assertEquals("48M", System.getProperty(prop))

            System.setProperty(prop, "64M")
            DesktopSkikoMemory.configureProcessDefaults()
            assertEquals("64M", System.getProperty(prop))
        } finally {
            if (previous == null) System.clearProperty(prop)
            else System.setProperty(prop, previous)
        }
    }

    @Test
    fun cpuCacheCapsAndBackgroundTrimSucceedWithoutAttachedWindow() {
        DesktopSkikoMemory.applyWindowResourceCaps(null)
        assertEquals(DesktopSkikoMemory.CPU_RESOURCE_CACHE_LIMIT_BYTES, Graphics.resourceCacheTotalLimit)
        assertEquals(DesktopSkikoMemory.FONT_CACHE_LIMIT_BYTES, Graphics.fontCacheLimit)
        DesktopSkikoMemory.trimForBackground(null)
        assertEquals(16L * 1024L * 1024L, DesktopArtworkLoader.DEFAULT_MAX_MEMORY_BYTES)
    }

    @Test
    fun directContextEdtSafetyExcludesOpenGlAndSoftwareBackends() {
        assertTrue(DesktopSkikoMemory.isDirectContextSafeOnEdt(GraphicsApi.DIRECT3D))
        assertTrue(DesktopSkikoMemory.isDirectContextSafeOnEdt(GraphicsApi.METAL))
        assertTrue(DesktopSkikoMemory.isDirectContextSafeOnEdt(GraphicsApi.VULKAN))
        assertFalse(DesktopSkikoMemory.isDirectContextSafeOnEdt(GraphicsApi.OPENGL))
        assertFalse(DesktopSkikoMemory.isDirectContextSafeOnEdt(GraphicsApi.ANGLE))
        assertFalse(DesktopSkikoMemory.isDirectContextSafeOnEdt(GraphicsApi.SOFTWARE_FAST))
    }
}

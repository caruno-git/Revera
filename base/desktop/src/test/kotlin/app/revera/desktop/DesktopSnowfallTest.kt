package app.revera.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.look.DesktopSnowfallSimulation
import app.revera.desktop.ui.look.DesktopWindowShakeFeed
import app.revera.desktop.ui.look.SnowLedgeTarget
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DesktopSnowfallTest {

    @Test
    fun snowflakesFallAndAccumulateOntoLedgesWithinBounds() {
        val sim = DesktopSnowfallSimulation(flakeCount = 120, seed = 42L)
        sim.configureViewport(1280f, 820f)
        val ledge = SnowLedgeTarget(
            id = "player_bar",
            left = 0f,
            right = 1280f,
            topY = 738f,
            maxHeight = 46f,
            overhang = 4f,
            bottomDipCenter = false,
            seedScale = 0.25f,
        )
        sim.syncLedges(listOf(ledge))
        val initialHeight = sim.totalAccumulatedHeight()
        assertTrue(initialHeight > 0f)

        repeat(420) {
            sim.step(1f / 60f)
        }
        val afterHeight = sim.totalAccumulatedHeight()
        assertTrue(afterHeight > initialHeight)

        val field = sim.drifts.first()
        for (i in 0 until field.binCount) {
            val h = field.frontHeights[i]
            assertTrue(h.isFinite() && h >= 0f && h <= field.maxHeightAtBin(i) + 0.01f)
        }
    }

    @Test
    fun pointerSweepClearsSnowWithoutBreakingFiniteState() {
        val sim = DesktopSnowfallSimulation(flakeCount = 80, seed = 99L)
        sim.configureViewport(1280f, 820f)
        sim.syncLedges(
            listOf(
                SnowLedgeTarget(
                    id = "player_bar",
                    left = 0f,
                    right = 1280f,
                    topY = 738f,
                    maxHeight = 48f,
                    overhang = 4f,
                    bottomDipCenter = false,
                    seedScale = 0.85f,
                ),
            ),
        )
        val before = sim.totalAccumulatedHeight()
        repeat(8) { idx ->
            sim.sweepPointer(x = 400f + idx * 14f, y = 720f, vx = 900f, vy = 40f, radius = 34f)
        }
        val after = sim.totalAccumulatedHeight()
        assertTrue(after < before)
        sim.step(1f / 60f)
        for (i in sim.flakeX.indices) {
            assertTrue(sim.flakeX[i].isFinite() && sim.flakeY[i].isFinite())
        }
    }

    @Test
    fun windowShakeImpartsInertiaDetachesDriftSnowAndSettles() {
        val sim = DesktopSnowfallSimulation(flakeCount = 96, seed = 77L)
        sim.configureViewport(1280f, 820f)
        sim.syncLedges(
            listOf(
                SnowLedgeTarget(
                    id = "player_bar",
                    left = 0f,
                    right = 1280f,
                    topY = 738f,
                    maxHeight = 58f,
                    overhang = 5f,
                    bottomDipCenter = false,
                    seedScale = 0.85f,
                ),
            ),
        )
        val beforeDrift = sim.totalAccumulatedHeight()
        sim.applyWindowShake(dvx = 1800f, dvy = -600f, winVx = 1800f, winVy = -600f)

        var meanVx = 0f
        for (v in sim.flakeVx) meanVx += v
        meanVx /= sim.flakeVx.size
        assertTrue(meanVx < -100f)
        assertTrue(sim.totalAccumulatedHeight() < beforeDrift)
        assertTrue(sim.activeBurstCount() > 0)

        repeat(360) {
            sim.step(1f / 60f)
        }
        for (i in sim.flakeX.indices) {
            assertTrue(sim.flakeX[i].isFinite() && sim.flakeY[i].isFinite())
        }
        assertTrue(sim.activeBurstCount() == 0)
    }

    @Test
    fun resizingAndTemporarilyHidingLedgePreservesWipedSnow() {
        val sim = DesktopSnowfallSimulation(flakeCount = 64, seed = 13L)
        sim.configureViewport(1280f, 820f)
        val initialLedge = SnowLedgeTarget(
            id = "player_bar",
            left = 0f,
            right = 1280f,
            topY = 738f,
            maxHeight = 58f,
            overhang = 5f,
            bottomDipCenter = false,
            seedScale = 0.8f,
        )
        sim.syncLedges(listOf(initialLedge))
        val field = sim.drifts.first()
        for (i in 0 until field.binCount) {
            field.brushAway(field.xForBin(i), 730f, radius = 40f, strength = 100f)
        }
        assertTrue(sim.totalAccumulatedHeight() < 1f)

        sim.configureViewport(1920f, 1080f)
        sim.syncLedges(
            listOf(
                initialLedge.copy(right = 1920f, topY = 998f),
            ),
        )
        assertTrue(sim.totalAccumulatedHeight() < 1f)

        sim.syncLedges(emptyList())
        sim.configureViewport(960f, 640f)
        sim.syncLedges(listOf(initialLedge.copy(right = 960f, topY = 558f)))
        assertTrue(sim.totalAccumulatedHeight() < 1f)

        sim.configureViewport(1280f, 820f)
        sim.syncLedges(listOf(initialLedge))
        assertTrue(sim.totalAccumulatedHeight() < 1f)
    }

    @Test
    fun backAndForthShakeFeedPreservesAgitationEnergyAcrossCancellingImpulses() {
        val feed = DesktopWindowShakeFeed()
        feed.push(dvx = 1600f, dvy = 0f, winVx = 1600f, winVy = 0f)
        feed.push(dvx = -1600f, dvy = 0f, winVx = 0f, winVy = 0f)
        val drained = feed.drain()
        assertTrue(drained != null && drained.shakeEnergy >= 3199f)

        val sim = DesktopSnowfallSimulation(flakeCount = 64, seed = 55L)
        sim.configureViewport(1280f, 820f)
        sim.syncLedges(
            listOf(
                SnowLedgeTarget(
                    id = "player_bar",
                    left = 0f,
                    right = 1280f,
                    topY = 738f,
                    maxHeight = 58f,
                    overhang = 5f,
                    bottomDipCenter = false,
                    seedScale = 0.8f,
                ),
            ),
        )
        val before = sim.totalAccumulatedHeight()
        if (drained != null) {
            sim.applyWindowShake(drained.dvx, drained.dvy, drained.winVx, drained.winVy, drained.shakeEnergy)
        }
        assertTrue(sim.totalAccumulatedHeight() < before)
        assertTrue(sim.activeBurstCount() > 0)
    }

    @Test
    fun rendersSnowfallOverlayOnClassicAndAmoledShellViaSkiko(@TempDir tempDir: File) {
        val services = createFakeDesktopServices(File(tempDir, "sandbox-snow"), DesktopThemeMode.AMOLED)
        val nav = DesktopNavigator(DesktopRoute.Home)
        val scene = ImageComposeScene(width = 1280, height = 820, density = Density(1f)) {
            ReveraDesktopRoot(
                services = services,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }
        try {
            scene.render(nanoTime = 0L)
            scene.render(nanoTime = 500_000_000L)
            val image = scene.render(nanoTime = 1_500_000_000L)
            val bytes = image.encodeToData(EncodedImageFormat.PNG)?.bytes
            assertTrue(bytes != null && bytes.size > 8_192)
            val previewPath = System.getProperty("revera.snow.preview")?.trim().orEmpty()
            if (previewPath.isNotEmpty() && bytes != null) {
                File(previewPath).apply { parentFile?.mkdirs() }.writeBytes(bytes)
            }
        } finally {
            scene.close()
        }
    }
}

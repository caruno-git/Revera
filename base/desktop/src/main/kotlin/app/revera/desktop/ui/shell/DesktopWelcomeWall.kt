/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.look.DesktopShimmerBox
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val CoverTileShape = RoundedCornerShape(10.dp)
private const val COVERS_PER_COLUMN = 6
private const val SEAMLESS_CYCLES = 2

// Curated album artwork 1:1 from mobile WelcomeLayout.kt (Apple Music CDN + Spotify CDN).
// Cached on disk by DesktopArtworkLoader; clean dark shimmer shows smoothly while loading.
internal val CuratedWelcomeCoverUrls: List<String> = listOf(
    "Music122/v4/67/b5/01/67b501d5-362e-797e-7dbd-942b9e273084/22UM1IM24801.rgb.jpg",
    "Music125/v4/2b/b9/fe/2bb9fef5-d7f3-8345-25a9-db0e79fde4e4/20UMGIM11048.rgb.jpg",
    "Music211/v4/92/9f/69/929f69f1-9977-3a44-d674-11f70c852d1b/24UMGIM36186.rgb.jpg",
    "Music221/v4/54/28/14/54281424-eece-0935-299d-fdd2ab403f92/24UM1IM28978.rgb.jpg",
    "Music122/v4/62/93/13/6293132e-20ff-67ab-3d1f-96bb6797a6ba/196589564955.jpg",
    "Music126/v4/2a/19/fb/2a19fb85-2f70-9e44-f2a9-82abe679b88e/886449990061.jpg",
    "Music116/v4/9e/0d/17/9e0d17e0-c068-fbd9-fd85-610cc87c86aa/23UMGIM71511.rgb.jpg",
    "Music126/v4/7d/4f/94/7d4f9468-56e1-3a2d-7186-c8088170ef58/196871341899.jpg",
    "Music221/v4/a1/1c/ca/a11ccab6-7d4c-e041-d028-998bcebeb709/24UMGIM61704.rgb.jpg",
    "Music112/v4/2e/88/88/2e8888ad-a0cf-eece-70a7-1ff81377a3ab/24UMGIM00198.rgb.jpg",
    "Music221/v4/b6/ef/ee/b6efeefa-fc99-37d1-ad21-0d769b2a4958/196872796971.jpg",
    "Music211/v4/69/9c/b5/699cb5d6-115c-ff73-9d26-e57ea4350d72/887828031795.png",
    "Music115/v4/e8/43/5f/e8435ffa-b6b9-b171-40ab-4ff3959ab661/886443919266.jpg",
    "Music126/v4/9c/da/90/9cda90c9-df1a-078b-319c-bdf2801e8d1f/16UMGIM03373.rgb.jpg",
    "Music128/v4/39/25/2d/39252d65-2d50-b991-0962-f7a98a761271/00602517483507.rgb.jpg",
    "Music112/v4/fe/ba/43/feba43be-99e8-ad8c-9fad-1bfdea7a4e98/196589344267.jpg",
    "Music126/v4/42/a0/c5/42a0c5e6-6b98-f1f9-7d6b-6d6c61aba562/23UMGIM84225.rgb.jpg",
    "Music211/v4/59/10/66/591066ea-3c85-3dfe-ef82-ffdbbcdfc8b9/12UMGIM00033.rgb.jpg",
    "Music116/v4/4f/4b/ee/4f4bee71-d197-67ab-2a42-913dc416df0d/886449138869.jpg",
    "Music115/v4/95/f5/87/95f587f7-21c3-d5f9-d81a-4350f9caa020/16UMGIM27643.rgb.jpg",
    "Music115/v4/6c/13/27/6c13279a-399b-2631-3cb2-6233a91d7a53/19UMGIM78325.rgb.jpg",
    "Music125/v4/e3/47/a0/e347a0cc-87ce-5d05-d560-176c7d48f66e/075679904119.jpg",
    "Music128/v4/ea/ac/03/eaac03e5-8e9d-847e-d5b9-af7dee6a970b/00606949063221.rgb.jpg",
    "Music115/v4/5d/4d/f9/5d4df96a-e95e-2fe9-404a-5d570513762d/20UMGIM15390.rgb.jpg",
    "Music113/v4/7b/73/1f/7b731f7c-6d49-7368-50f4-3e907bdf89ea/0.jpg",
).map { "https://is1-ssl.mzstatic.com/image/thumb/$it/300x300bb.jpg" } +
    "https://image-cdn-ak.spotifycdn.com/image/ab67616d00001e027eb2f4f27d2ccb4f950d7a19"

internal fun computeDriftTranslationY(
    seconds: Float,
    speedPx: Float,
    cyclePx: Float,
    moveUp: Boolean,
): Float {
    if (cyclePx <= 0f || speedPx <= 0f) return 0f
    val raw = (seconds * speedPx) % cyclePx
    val shift = if (raw < 0f) raw + cyclePx else raw
    val halfCycle = cyclePx * 0.5f
    return if (moveUp) halfCycle - shift else shift - halfCycle
}

/**
 * Slanted wall of real Apple Music / Spotify album covers drifting in alternating columns,
 * ported 1:1 from mobile WelcomeScreen.kt with clean shimmer placeholders and gradient fade.
 */
@Composable
internal fun DesktopWelcomeCoverWall(
    liteGpuMode: Boolean,
    pageColor: Color,
    modifier: Modifier = Modifier,
    services: DesktopAppServices? = null,
) {
    val windowVisible = LocalDesktopWindowVisible.current
    val animate = !liteGpuMode && windowVisible
    var elapsedSeconds by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(services) {
        val svc = services ?: return@LaunchedEffect
        CuratedWelcomeCoverUrls.forEach { url ->
            launch { DesktopArtworkLoader.load(coverUrl = url, localPath = null, services = svc) }
        }
    }

    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (lastFrameNanos != 0L) {
                    elapsedSeconds += (now - lastFrameNanos) / 1_000_000_000f
                }
                lastFrameNanos = now
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .background(pageColor)
            .clipToBounds(),
    ) {
        val density = LocalDensity.current
        val columns = if (liteGpuMode) 3 else 4
        val gap = 10.dp
        val span = if (maxWidth > maxHeight * 0.62f) maxWidth else maxHeight * 0.62f
        val tileSize = (span * 1.44f / columns - gap).coerceAtLeast(92.dp)
        val stepPx = with(density) { (tileSize + gap).toPx() }
        val cyclePx = stepPx * COVERS_PER_COLUMN
        val tilesPerColumn = COVERS_PER_COLUMN * SEAMLESS_CYCLES

        Row(
            horizontalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier
                .align(Alignment.Center)
                .requiredWidth(tileSize * columns + gap * (columns - 1))
                .graphicsLayer { rotationZ = -12f },
        ) {
            repeat(columns) { col ->
                val speedPx = with(density) { (12 + col * 5).dp.toPx() }
                val moveUp = col % 2 == 0
                Column(
                    verticalArrangement = Arrangement.spacedBy(gap),
                    modifier = Modifier
                        .wrapContentHeight(unbounded = true)
                        .graphicsLayer {
                            // Layer-only translation keeps drift off the recomposition path.
                            translationY = computeDriftTranslationY(
                                seconds = elapsedSeconds,
                                speedPx = speedPx,
                                cyclePx = cyclePx,
                                moveUp = moveUp,
                            )
                        },
                ) {
                    repeat(tilesPerColumn) { rowIndex ->
                        val slot = (rowIndex + col * 3) % COVERS_PER_COLUMN
                        val coverIndex = col * COVERS_PER_COLUMN + slot
                        val coverUrl = CuratedWelcomeCoverUrls[coverIndex % CuratedWelcomeCoverUrls.size]
                        WelcomeAlbumArtworkTile(
                            coverUrl = coverUrl,
                            services = services,
                            liteGpuMode = liteGpuMode,
                            modifier = Modifier
                                .size(tileSize)
                                .clip(CoverTileShape),
                        )
                    }
                }
            }
        }

        val edgeFade = remember(pageColor) {
            Brush.horizontalGradient(
                0.0f to pageColor.copy(alpha = 0.24f),
                0.56f to pageColor.copy(alpha = 0.48f),
                0.86f to pageColor.copy(alpha = 0.88f),
                1.0f to pageColor,
            )
        }
        val verticalVignette = remember(pageColor) {
            Brush.verticalGradient(
                0.0f to pageColor.copy(alpha = 0.62f),
                0.18f to Color.Transparent,
                0.82f to Color.Transparent,
                1.0f to pageColor.copy(alpha = 0.72f),
            )
        }
        Box(Modifier.fillMaxSize().background(edgeFade))
        Box(Modifier.fillMaxSize().background(verticalVignette))
    }
}

@Composable
private fun WelcomeAlbumArtworkTile(
    coverUrl: String,
    services: DesktopAppServices?,
    liteGpuMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val bitmap = if (services != null) {
        rememberDesktopArtwork(coverUrl = coverUrl, services = services)
    } else {
        null
    }
    val artAlpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = if (liteGpuMode) 0 else 360, easing = ReveraEaseOut),
        label = "welcomeCoverFade",
    )
    Box(modifier = modifier.background(Color(0xFF14141C))) {
        if (bitmap == null) {
            DesktopShimmerBox(modifier = Modifier.fillMaxSize(), shape = CoverTileShape)
        } else {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = artAlpha },
            )
        }
    }
}

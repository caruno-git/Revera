/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.runtime.DesktopPlaylistCoverEncoder
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.io.File

private val PLAYLIST_COVER_EXTENSIONS = listOf("png", "jpg", "jpeg", "webp", "bmp", "gif")

internal fun shareDesktopUri(uri: String, navigator: DesktopNavigator, strings: ReveraStrings) {
    val shareUrl = buildDesktopShareUrl(uri) ?: return
    val copied = copyToDesktopClipboard(shareUrl)
    navigator.showStatus(if (copied) strings.t("hero.link_copied") else shareUrl)
}

@Composable
internal fun DesktopHeroEditableCover(
    imageUrl: String?,
    localPath: String?,
    localCoverOverride: ImageBitmap?,
    services: DesktopAppServices,
    title: String,
    shape: Shape,
    kind: MediaKind,
    canEditCover: Boolean,
    onPickCover: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalReveraStrings.current
    val coverHover = remember { MutableInteractionSource() }
    val hovered by coverHover.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val changeCoverLabel = strings.t("hero.change_cover")
    Box(
        modifier = modifier
            .then(if (canEditCover) Modifier.onFocusChanged { focused = it.isFocused } else Modifier)
            .clip(shape)
            .then(
                if (canEditCover && showFocus) {
                    Modifier.border(1.5.dp, Color.White.copy(alpha = 0.55f), shape)
                } else {
                    Modifier
                },
            )
            .then(
                if (canEditCover) {
                    Modifier
                        .hoverable(coverHover)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(role = Role.Button, onClick = onPickCover)
                        .semantics { contentDescription = changeCoverLabel }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (localCoverOverride != null) {
            Image(localCoverOverride, title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            DesktopArtworkBox(imageUrl, localPath, services, title, Modifier.fillMaxSize(), shape, kind, maxDimensionPx = 384)
        }
        if (canEditCover && (hovered || showFocus)) {
            Column(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.PhotoCamera, null, tint = Color.White, modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(8.dp))
                Text(changeCoverLabel, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
    }
}

internal sealed interface PlaylistCoverEdit {
    data object Keep : PlaylistCoverEdit
    data object Remove : PlaylistCoverEdit
    class Replace(val jpeg: ByteArray, val preview: ImageBitmap) : PlaylistCoverEdit
}

internal suspend fun pickAndEncodePlaylistCover(
    services: DesktopAppServices,
    pickerTitle: String,
): Pair<ByteArray, ImageBitmap>? = withContext(Dispatchers.IO) {
    val file = services.os.pickFile(pickerTitle, PLAYLIST_COVER_EXTENSIONS) ?: return@withContext null
    encodePlaylistCoverForUi(file)
}

internal fun encodePlaylistCoverForUi(file: File): Pair<ByteArray, ImageBitmap>? {
    if (!file.isFile || file.length() <= 0L) return null
    val jvmJpeg = DesktopPlaylistCoverEncoder.encodeFile(file)
    if (jvmJpeg != null) {
        val preview = runCatching { SkiaImage.makeFromEncoded(jvmJpeg).toComposeImageBitmap() }.getOrNull()
        if (preview != null) return jvmJpeg to preview
    }
    return encodePlaylistCoverViaSkia(file)
}

private fun encodePlaylistCoverViaSkia(file: File): Pair<ByteArray, ImageBitmap>? = runCatching {
    val decoded = SkiaImage.makeFromEncoded(file.readBytes())
    val size = DesktopPlaylistCoverEncoder.TARGET_SIZE_PX
    val side = minOf(decoded.width, decoded.height).toFloat()
    val cropX = (decoded.width - side) / 2f
    val cropY = (decoded.height - side) / 2f
    val surface = Surface.makeRasterN32Premul(size, size)
    try {
        val canvas = surface.canvas
        canvas.clear(0xFF121212.toInt())
        val paint = Paint().apply { isAntiAlias = true }
        try {
            canvas.drawImageRect(
                decoded,
                Rect.makeXYWH(cropX, cropY, side, side),
                Rect.makeWH(size.toFloat(), size.toFloat()),
                SamplingMode.MITCHELL,
                paint,
                true,
            )
        } finally {
            paint.close()
        }
        val snapshot = surface.makeImageSnapshot()
        try {
            var quality = 90
            var bytes = snapshot.encodeToData(EncodedImageFormat.JPEG, quality)?.bytes ?: return null
            while (bytes.size > DesktopPlaylistCoverEncoder.MAX_JPEG_BYTES && quality > 30) {
                quality -= 10
                bytes = snapshot.encodeToData(EncodedImageFormat.JPEG, quality)?.bytes ?: break
            }
            bytes to snapshot.toComposeImageBitmap()
        } finally {
            snapshot.close()
        }
    } finally {
        surface.close()
        decoded.close()
    }
}.getOrNull()

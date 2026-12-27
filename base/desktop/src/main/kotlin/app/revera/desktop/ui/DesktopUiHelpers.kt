/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

fun desktopScrollbarStyle(palette: DesktopUiPalette): ScrollbarStyle = ScrollbarStyle(
    minimalHeight = 36.dp,
    thickness = 6.dp,
    shape = CircleShape,
    hoverDurationMillis = 150,
    unhoverColor = Color.White.copy(alpha = 0.14f),
    hoverColor = palette.textSecondary.copy(alpha = 0.58f),
)

fun copyToDesktopClipboard(text: String): Boolean {
    if (text.isEmpty()) return false
    return try {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        true
    } catch (_: Exception) {
        false
    }
}

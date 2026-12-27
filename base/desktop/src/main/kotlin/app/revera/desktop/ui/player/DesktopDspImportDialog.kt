/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.revera.desktop.audio.AutoEqCatalogLoader
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun DesktopGraphicEqImportDialog(
    services: DesktopAppServices,
    onDismiss: () -> Unit,
    onImport: (DesktopAutoEqProfile) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var rawText by remember { mutableStateOf("") }
    var fileError by remember { mutableStateOf<String?>(null) }

    val parsed = remember(name, rawText) {
        if (rawText.isBlank()) null else AutoEqCatalogLoader.parseGraphicEq(name, rawText)
    }

    Dialog(onDismissRequest = onDismiss) {
        val dialogShape = RoundedCornerShape(6.dp)
        Surface(
            color = palette.surface,
            shape = dialogShape,
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier.widthIn(min = 380.dp, max = 520.dp),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Import AutoEQ GraphicEQ",
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    DesktopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close dialog",
                        onClick = onDismiss,
                        size = 28.dp,
                        iconSize = 18.dp,
                    )
                }

                Text(
                    text = "Paste an AutoEQ GraphicEQ export or load a .txt file. Frequencies are interpolated onto the 10-band equalizer.",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DesktopTextInputBox(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = "Profile name (optional)",
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        color = palette.surfaceRaised,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(role = Role.Button) {
                                scope.launch {
                                    fileError = null
                                    try {
                                        val picked = withContext(Dispatchers.IO) {
                                            services.os.pickFile("Select GraphicEQ file", listOf("txt"))
                                        }
                                        if (picked != null && picked.isFile) {
                                            val content = withContext(Dispatchers.IO) {
                                                picked.readText(Charsets.UTF_8)
                                            }
                                            rawText = content
                                            if (name.isBlank()) {
                                                name = picked.nameWithoutExtension
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        fileError = e.message ?: "Failed to read file."
                                    }
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text("Load File", color = palette.textPrimary, fontSize = 12.sp)
                        }
                    }
                }

                DesktopTextInputBox(
                    value = rawText,
                    onValueChange = {
                        rawText = it
                        fileError = null
                    },
                    placeholder = "Preamp: -4.2 dB\nGraphicEQ: 25 2.1; 40 1.8; 63 1.0; ...",
                    singleLine = false,
                    minHeightDp = 120,
                )

                val activeFileError = fileError
                if (activeFileError != null) {
                    Text(activeFileError, color = palette.destructive, fontSize = 12.sp)
                } else if (rawText.isNotBlank() && parsed == null) {
                    Text(
                        text = "Invalid GraphicEQ format. Expected a 'GraphicEQ: freq dB; ...' line with at least 2 distinct positive frequencies.",
                        color = palette.destructive,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                } else if (parsed != null) {
                    val bandsSummary = parsed.gainsDb.joinToString("  ") {
                        String.format(Locale.ROOT, "%+.1f", it)
                    }
                    Surface(
                        color = palette.surfaceRaised,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = String.format(
                                    Locale.ROOT,
                                    "Ready: %s (Preamp %+.1f dB)",
                                    parsed.name,
                                    parsed.preampDb,
                                ),
                                color = palette.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "10-band dB: $bandsSummary",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DesktopDspActionButton(label = "Cancel", onClick = onDismiss)
                    Spacer(Modifier.width(8.dp))
                    if (parsed != null) {
                        DesktopDspActionButton(
                            label = "Apply Profile",
                            emphasized = true,
                            onClick = {
                                onImport(parsed)
                                onDismiss()
                            },
                        )
                    } else {
                        Surface(
                            color = palette.surfaceRaised,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, palette.border.copy(alpha = 0.5f)),
                        ) {
                            Text(
                                text = "Apply Profile",
                                color = palette.textMuted.copy(alpha = 0.55f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.revera.desktop.audio.AutoEqCatalogLoader
import app.revera.desktop.audio.DesktopEqBands
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val ImportModalShape = RoundedCornerShape(14.dp)

@Composable
internal fun DesktopGraphicEqImportDialog(
    services: DesktopAppServices,
    onDismiss: () -> Unit,
    onImport: (DesktopAutoEqProfile) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var rawText by remember { mutableStateOf("") }
    var fileError by remember { mutableStateOf<String?>(null) }

    val parsed = remember(name, rawText) {
        if (rawText.isBlank()) null else AutoEqCatalogLoader.parseGraphicEq(name, rawText)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = palette.surface,
            shape = ImportModalShape,
            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.10f)),
            shadowElevation = if (palette.liteGpuMode) 0.dp else 16.dp,
            modifier = Modifier
                .widthIn(min = 380.dp, max = 500.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                        onDismiss()
                        true
                    } else {
                        false
                    }
                },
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
                        text = if (s.isRussian) "\u0418\u043C\u043F\u043E\u0440\u0442 \u043F\u0440\u043E\u0444\u0438\u043B\u044F GraphicEQ" else "Import GraphicEQ",
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    DesktopIconButton(
                        icon = DesktopReveraIcons.Close,
                        contentDescription = s.t("common.close"),
                        onClick = onDismiss,
                        size = 34.dp,
                        iconSize = 18.dp,
                    )
                }

                Text(
                    text = if (s.isRussian) {
                        "\u0412\u0441\u0442\u0430\u0432\u044C\u0442\u0435 \u0442\u0435\u043A\u0441\u0442 AutoEQ GraphicEQ \u0438\u043B\u0438 \u0432\u044B\u0431\u0435\u0440\u0438\u0442\u0435 .txt \u0444\u0430\u0439\u043B. \u0427\u0430\u0441\u0442\u043E\u0442\u044B \u0431\u0443\u0434\u0443\u0442 \u043F\u0435\u0440\u0435\u043D\u0435\u0441\u0435\u043D\u044B \u043D\u0430 10-\u043F\u043E\u043B\u043E\u0441\u043D\u044B\u0439 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440."
                    } else {
                        "Paste an AutoEQ GraphicEQ export or load a .txt file. Frequencies interpolate onto the 10-band equalizer."
                    },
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
                        placeholder = if (s.isRussian) "\u041D\u0430\u0437\u0432\u0430\u043D\u0438\u0435 \u043F\u0440\u043E\u0444\u0438\u043B\u044F (\u043D\u0435\u043E\u0431\u044F\u0437\u0430\u0442\u0435\u043B\u044C\u043D\u043E)" else "Profile name (optional)",
                        modifier = Modifier.weight(1f),
                    )
                    ImportFilePickerButton(
                        label = if (s.isRussian) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u0444\u0430\u0439\u043B" else "Load File",
                        onClick = {
                            scope.launch {
                                fileError = null
                                try {
                                    val picked = withContext(Dispatchers.IO) {
                                        services.os.pickFile(
                                            if (s.isRussian) "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u0444\u0430\u0439\u043B GraphicEQ" else "Select GraphicEQ file",
                                            listOf("txt"),
                                        )
                                    }
                                    if (picked != null && picked.isFile) {
                                        val content = withContext(Dispatchers.IO) { picked.readText(Charsets.UTF_8) }
                                        rawText = content
                                        if (name.isBlank()) name = picked.nameWithoutExtension
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    services.logger.warn("GraphicEqImport", "Failed to read file: ${e.message}")
                                    fileError = if (s.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u0440\u043E\u0447\u0438\u0442\u0430\u0442\u044C \u0444\u0430\u0439\u043B." else "Could not read the selected file."
                                }
                            }
                        },
                    )
                }

                DesktopTextInputBox(
                    value = rawText,
                    onValueChange = {
                        rawText = it
                        fileError = null
                    },
                    placeholder = "Preamp: -4.2 dB\nGraphicEQ: 25 2.1; 40 1.8; 63 1.0; ...",
                    singleLine = false,
                    minHeightDp = 112,
                )

                val activeFileError = fileError
                if (activeFileError != null) {
                    ImportErrorNotice(message = activeFileError)
                } else if (rawText.isNotBlank() && parsed == null) {
                    ImportErrorNotice(
                        message = if (s.isRussian) {
                            "\u041D\u0435\u0432\u0435\u0440\u043D\u044B\u0439 \u0444\u043E\u0440\u043C\u0430\u0442 GraphicEQ. \u041E\u0436\u0438\u0434\u0430\u0435\u0442\u0441\u044F \u0441\u0442\u0440\u043E\u043A\u0430 'GraphicEQ: freq dB; ...' \u043C\u0438\u043D\u0438\u043C\u0443\u043C \u0441 2 \u0447\u0430\u0441\u0442\u043E\u0442\u0430\u043C\u0438."
                        } else {
                            "Invalid GraphicEQ format. Expected a 'GraphicEQ: freq dB; ...' line with at least 2 distinct positive frequencies."
                        },
                    )
                } else if (parsed != null) {
                    val bandsSummary = parsed.gainsDb.joinToString("  ") { String.format(Locale.ROOT, "%+.1f", it) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(DspBayShape)
                            .background(dspBayFill(palette))
                            .border(0.5.dp, palette.border, DspBayShape)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = parsed.name,
                                color = palette.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            Text(
                                text = String.format(Locale.ROOT, "Preamp %+.1f dB", parsed.preampDb),
                                color = palette.accent,
                                style = TextStyle(
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = DesktopTabularNumsFeature,
                                ),
                            )
                        }
                        DesktopMiniEqCurvePreview(gainsDb = parsed.gainsDb)
                        Text(
                            text = bandsSummary,
                            color = palette.textMuted,
                            style = TextStyle(fontSize = 10.5.sp, fontFeatureSettings = DesktopTabularNumsFeature),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DesktopDspActionButton(label = s.t("common.cancel"), onClick = onDismiss)
                    Spacer(Modifier.width(8.dp))
                    DesktopDspActionButton(
                        label = if (s.isRussian) "\u041F\u0440\u0438\u043C\u0435\u043D\u0438\u0442\u044C \u043F\u0440\u043E\u0444\u0438\u043B\u044C" else "Apply Profile",
                        emphasized = parsed != null,
                        enabled = parsed != null,
                        onClick = {
                            if (parsed != null) {
                                onImport(parsed)
                                onDismiss()
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportFilePickerButton(label: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(DspControlShape)
            .background(if (hovered) dspTonalHoverFill(palette) else dspTonalFill(palette))
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(interactionSource = interactionSource)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.FolderOpen,
            contentDescription = null,
            tint = if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(15.dp),
        )
        Text(label, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ImportErrorNotice(message: String) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = palette.destructive,
            modifier = Modifier.padding(top = 1.dp).size(15.dp),
        )
        Text(text = message, color = palette.destructive, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun DesktopMiniEqCurvePreview(gainsDb: List<Float>, modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val minDb = DesktopEqBands.MIN_DB
    val maxDb = DesktopEqBands.MAX_DB

    Canvas(modifier = modifier.fillMaxWidth().height(54.dp)) {
        val canvasWidth = size.width
        val canvasHeight = size.height
        if (canvasWidth <= 1f || canvasHeight <= 1f) return@Canvas

        val insetPx = 6.dp.toPx()
        val plotTop = insetPx
        val plotBottom = (canvasHeight - insetPx).coerceAtLeast(plotTop + 1f)
        val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)
        val zeroY = plotTop + plotHeight * 0.5f
        val span = (maxDb - minDb).takeIf { it > 0f } ?: 24f
        val colWidth = canvasWidth / DesktopEqBands.COUNT

        drawLine(
            color = Color.White.copy(alpha = 0.12f),
            start = Offset(0f, zeroY),
            end = Offset(canvasWidth, zeroY),
            strokeWidth = 0.5.dp.toPx(),
        )

        val xs = FloatArray(DesktopEqBands.COUNT) { i -> colWidth * (i + 0.5f) }
        val ys = FloatArray(DesktopEqBands.COUNT) { i ->
            val g = gainsDb.getOrElse(i) { 0f }.coerceIn(minDb, maxDb)
            plotBottom - ((g - minDb) / span).coerceIn(0f, 1f) * plotHeight
        }

        drawEqSplineCurve(
            xs = xs,
            ys = ys,
            canvasWidth = canvasWidth,
            plotTop = plotTop,
            plotBottom = plotBottom,
            zeroY = zeroY,
            curveColor = palette.accent,
            fillAlpha = 0.18f,
            strokeWidthPx = 1.75.dp.toPx(),
        )
    }
}

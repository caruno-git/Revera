/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.lyrics.DesktopLyricsAiPreset
import app.revera.desktop.lyrics.DesktopLyricsAiTestResult
import app.revera.desktop.lyrics.DesktopLyricsAiTranslator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val PresetChipShape = RoundedCornerShape(10.dp)
private val InputFieldShape = RoundedCornerShape(10.dp)
private val PreviewBlockShape = RoundedCornerShape(12.dp)

internal data class AiTranslatorTestSnapshot(
    val ok: Boolean,
    val targetLanguage: String,
    val modelName: String,
    val sourceSnippet: String,
    val translatedOutput: String?,
    val errorMessage: String?,
    val latencyMs: Long,
)

internal fun buildAiTestSnapshot(
    result: DesktopLyricsAiTestResult,
    targetLang: String,
    modelName: String,
    latencyMs: Long,
): AiTranslatorTestSnapshot {
    val rawPreview = result.preview.orEmpty().trim()
    val splitPair = splitPreviewSourceAndTranslation(rawPreview)
    val fallbackSource = "Slang sample (${targetLang.uppercase(Locale.ROOT)})"
    return AiTranslatorTestSnapshot(
        ok = result.ok,
        targetLanguage = targetLang.uppercase(Locale.ROOT),
        modelName = modelName.ifBlank { "default" },
        sourceSnippet = splitPair?.first ?: fallbackSource,
        translatedOutput = (splitPair?.second ?: rawPreview).takeIf { it.isNotBlank() },
        errorMessage = result.error?.trim()?.takeIf { it.isNotBlank() },
        latencyMs = latencyMs.coerceAtLeast(1L),
    )
}

private val PreviewSplitRegex = Regex("""\s*(?:-\u003E|=>|\u2192)\s*""")

private fun splitPreviewSourceAndTranslation(raw: String): Pair<String, String>? {
    if (raw.isEmpty()) return null
    val match = PreviewSplitRegex.find(raw) ?: return null
    val left = raw.substring(0, match.range.first).trim()
    val right = raw.substring(match.range.last + 1).trim()
    return if (left.isNotEmpty() && right.isNotEmpty()) left to right else null
}

internal fun applyAiPreset(
    preset: DesktopLyricsAiPreset,
    isRussian: Boolean,
    onFieldsUpdated: (String, String) -> Unit,
    onOllamaModelsDetected: (List<String>) -> Unit,
    setProbing: (Boolean) -> Unit,
    savePreset: suspend (String, String) -> Unit,
    onStatus: (String) -> Unit,
    scope: CoroutineScope,
) {
    if (preset.id != "ollama") {
        onOllamaModelsDetected(emptyList())
        onFieldsUpdated(preset.baseUrl, preset.defaultModel)
        scope.launch {
            savePreset(preset.baseUrl, preset.defaultModel)
            onStatus(if (isRussian) "\u0412\u044B\u0431\u0440\u0430\u043D \u043F\u0440\u0435\u0441\u0435\u0442 ${preset.label}" else "${preset.label} preset selected")
        }
        return
    }
    scope.launch {
        setProbing(true)
        val installed = try {
            withContext(Dispatchers.IO) {
                DesktopLyricsAiTranslator.probeLocalOllamaModels(preset.baseUrl)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val pickedModel = installed.firstOrNull() ?: preset.defaultModel
        onOllamaModelsDetected(installed)
        onFieldsUpdated(preset.baseUrl, pickedModel)
        savePreset(preset.baseUrl, pickedModel)
        setProbing(false)
        if (installed.isNotEmpty()) {
            onStatus(if (isRussian) "\u041D\u0430\u0439\u0434\u0435\u043D\u0430 Ollama: $pickedModel" else "Ollama detected: $pickedModel")
        } else {
            onStatus(
                if (isRussian) "\u0412\u044B\u0431\u0440\u0430\u043D\u0430 Ollama (\u0437\u0430\u043F\u0443\u0441\u0442\u0438\u0442\u0435 \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u043E)" else "Ollama preset applied (start Ollama locally)",
            )
        }
    }
}

@Composable
internal fun AiPresetChipButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val showFocus = isKeyboardFocusVisible(focused)
    val duration = if (palette.liteGpuMode) 0 else 130
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceRaised.copy(alpha = 0.45f)
            selected -> palette.accent.copy(alpha = 0.16f)
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        animationSpec = tween(duration, easing = ReveraEaseOut),
        label = "aiPresetBg",
    )
    val fg = when {
        !enabled -> palette.textMuted
        selected -> palette.accent
        else -> palette.textPrimary
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(36.dp)
            .clip(PresetChipShape)
            .background(bg)
            .then(
                when {
                    showFocus -> Modifier.border(2.dp, palette.accent, PresetChipShape)
                    !selected && palette.isAmoled -> Modifier.border(1.dp, palette.border, PresetChipShape)
                    else -> Modifier
                },
            )
            .hoverable(interaction, enabled = enabled)
            .focusable(enabled = enabled, interactionSource = interaction)
            .semantics {
                this.selected = selected
                contentDescription = label
            }
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun AiTranslatorInputField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    secret: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    var focused by remember { mutableStateOf(false) }
    val trackFocus = rememberDesktopTextInputFocusCallback { focused = it }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = label,
            color = palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(InputFieldShape)
                .background(if (focused) palette.surfaceHover else palette.page)
                .then(
                    when {
                        focused -> Modifier.border(2.dp, palette.accent, InputFieldShape)
                        palette.isAmoled -> Modifier.border(1.dp, palette.border, InputFieldShape)
                        else -> Modifier
                    },
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = label }
                        .onFocusChanged { trackFocus(it.isFocused) },
                )
            }
            if (trailing != null) {
                trailing()
            }
        }
    }
}

@Composable
internal fun AiKeyVisibilityButton(
    visible: Boolean,
    onToggle: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val showFocus = isKeyboardFocusVisible(focused)
    val label = if (visible) {
        if (ru) "\u0421\u043A\u0440\u044B\u0442\u044C API-\u043A\u043B\u044E\u0447" else "Hide API key"
    } else {
        if (ru) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C API-\u043A\u043B\u044E\u0447" else "Show API key"
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(PresetChipShape)
            .background(if (hovered) palette.surfaceRaised else Color.Transparent)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, PresetChipShape) else Modifier)
            .hoverable(interaction)
            .focusable(interactionSource = interaction)
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onToggle,
            ),
    ) {
        Icon(
            imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
            contentDescription = null,
            tint = if (hovered || showFocus) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
internal fun AiSlangPreviewBlock(
    testing: Boolean,
    modelName: String,
    snapshot: AiTranslatorTestSnapshot?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(PreviewBlockShape)
            .background(palette.page)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            testing -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (ru) "\u041F\u0440\u043E\u0432\u0435\u0440\u043A\u0430 \u043F\u0435\u0440\u0435\u0432\u043E\u0434\u0430" else "Translation test",
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (ru) "\u041F\u0440\u043E\u0432\u0435\u0440\u043A\u0430\u2026" else "Testing\u2026",
                        color = palette.textMuted,
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                }
                Text(
                    text = if (modelName.isNotBlank()) {
                        if (ru) "\u041E\u0442\u043F\u0440\u0430\u0432\u043A\u0430 \u0442\u0435\u0441\u0442\u043E\u0432\u043E\u0439 \u0441\u0442\u0440\u043E\u043A\u0438 \u0432 $modelName\u2026" else "Sending a sample line to $modelName\u2026"
                    } else {
                        if (ru) "\u041E\u0442\u043F\u0440\u0430\u0432\u043A\u0430 \u0442\u0435\u0441\u0442\u043E\u0432\u043E\u0439 \u0441\u0442\u0440\u043E\u043A\u0438\u2026" else "Sending a sample line\u2026"
                    },
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }

            snapshot == null -> {
                Text(
                    text = if (ru) {
                        "\u041D\u0430\u0436\u043C\u0438\u0442\u0435 «\u041F\u0440\u043E\u0432\u0435\u0440\u0438\u0442\u044C \u0441\u043B\u0435\u043D\u0433», \u0447\u0442\u043E\u0431\u044B \u043F\u0440\u043E\u0432\u0435\u0440\u0438\u0442\u044C \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435 \u0438 \u043A\u0430\u0447\u0435\u0441\u0442\u0432\u043E \u043F\u0435\u0440\u0435\u0432\u043E\u0434\u0430."
                    } else {
                        "Run Test Slang to check your AI connection and translation quality."
                    },
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }

            snapshot.ok -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (ru) {
                            "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u043E \u00B7 ${snapshot.targetLanguage} \u00B7 ${snapshot.modelName}"
                        } else {
                            "Connected \u00B7 ${snapshot.targetLanguage} \u00B7 ${snapshot.modelName}"
                        },
                        color = palette.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (ru) "${snapshot.latencyMs} \u043C\u0441" else "${snapshot.latencyMs} ms",
                        color = palette.textSecondary,
                        style = TextStyle(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = DesktopTabularNumsFeature,
                        ),
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = palette.separator)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (ru) "\u041E\u0440\u0438\u0433\u0438\u043D\u0430\u043B" else "Source",
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = snapshot.sourceSnippet,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (ru) "\u041F\u0435\u0440\u0435\u0432\u043E\u0434" else "Translation",
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = snapshot.translatedOutput ?: if (ru) "\u0421\u0435\u0440\u0432\u0435\u0440 \u0432\u0435\u0440\u043D\u0443\u043B \u043F\u0443\u0441\u0442\u043E\u0439 \u043E\u0442\u0432\u0435\u0442." else "Empty response returned.",
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            }

            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (ru) "\u041F\u0440\u043E\u0432\u0435\u0440\u043A\u0430 \u043D\u0435 \u0443\u0434\u0430\u043B\u0430\u0441\u044C" else "Test failed",
                        color = palette.destructive,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (ru) "${snapshot.latencyMs} \u043C\u0441" else "${snapshot.latencyMs} ms",
                        color = palette.textMuted,
                        style = TextStyle(
                            fontSize = 11.sp,
                            fontFeatureSettings = DesktopTabularNumsFeature,
                        ),
                    )
                }
                Text(
                    text = snapshot.errorMessage ?: if (ru) {
                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u043E\u043B\u0443\u0447\u0438\u0442\u044C \u043F\u0435\u0440\u0435\u0432\u043E\u0434 \u043E\u0442 \u0432\u044B\u0431\u0440\u0430\u043D\u043D\u043E\u0433\u043E \u0441\u0435\u0440\u0432\u0438\u0441\u0430."
                    } else {
                        "Could not get a valid translation from this service."
                    },
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Text(
                    text = if (ru) {
                        "\u041F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u0430\u0434\u0440\u0435\u0441, \u0438\u043C\u044F \u043C\u043E\u0434\u0435\u043B\u0438 \u0438 API-\u043A\u043B\u044E\u0447, \u0437\u0430\u0442\u0435\u043C \u043F\u043E\u0432\u0442\u043E\u0440\u0438\u0442\u0435 \u043F\u0440\u043E\u0432\u0435\u0440\u043A\u0443."
                    } else {
                        "Verify the address, model name, and API key, then try again."
                    },
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }
    }
}

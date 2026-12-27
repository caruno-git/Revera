/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.lyrics.DesktopLyricTranslate
import app.revera.desktop.lyrics.DesktopLyricsAiPreset
import app.revera.desktop.lyrics.DesktopLyricsAiTestResult
import app.revera.desktop.lyrics.DesktopLyricsAiTranslator
import app.revera.desktop.lyrics.DesktopLyricsTranslateConfig
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LyricsTranslatorSettingsRows(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    var baseUrl by remember { mutableStateOf(settings.lyricsAiBaseUrl) }
    var model by remember { mutableStateOf(settings.lyricsAiModel) }
    var apiKey by remember { mutableStateOf(settings.lyricsAiApiKey) }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var probingOllama by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<DesktopLyricsAiTestResult?>(null) }

    LaunchedEffect(settings.lyricsAiBaseUrl, settings.lyricsAiModel, settings.lyricsAiApiKey) {
        baseUrl = settings.lyricsAiBaseUrl
        model = settings.lyricsAiModel
        apiKey = settings.lyricsAiApiKey
    }

    val isDirty = baseUrl.trim() != settings.lyricsAiBaseUrl.trim() ||
        model.trim() != settings.lyricsAiModel.trim() ||
        apiKey.trim() != settings.lyricsAiApiKey.trim()
    val hasAiConfig = baseUrl.isNotBlank() || model.isNotBlank() || apiKey.isNotBlank()
    val showAiPanel = settings.lyricsTranslateProvider == DesktopLyricsTranslateProvider.AI ||
        (settings.lyricsTranslateProvider == DesktopLyricsTranslateProvider.AUTO && hasAiConfig)

    SettingsControlBlock(
        title = "Translation Engine",
        description = "Auto uses AI when configured, otherwise Bing Neural with Yandex & Google fallbacks.",
        icon = Icons.Rounded.Translate,
        iconTint = Color(0xFF10B981),
    ) {
        SettingsSegmentedPills(
            options = DesktopLyricsTranslateProvider.entries,
            selected = settings.lyricsTranslateProvider,
            labelOf = ::translateProviderLabel,
            onSelect = { provider ->
                scope.launch {
                    services.settings.update { it.copy(lyricsTranslateProvider = provider) }
                }
            },
        )
    }

    AnimatedVisibility(
        visible = showAiPanel,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsRowDivider()
            SettingsToggleRow(
                title = "Uncensored Slang & Profanity (AI)",
                description = "Keep raw rap slang, metaphors, and explicit swearing intact without censoring.",
                icon = Icons.Rounded.Whatshot,
                iconTint = Color(0xFFF97316),
                checked = settings.lyricsAllowUncensoredSlang,
                onCheckedChange = { enabled ->
                    scope.launch {
                        services.settings.update { it.copy(lyricsAllowUncensoredSlang = enabled) }
                    }
                },
            )

            SettingsRowDivider()
            SettingsControlBlock(
                title = "AI Slang Translator Setup",
                description = "Pick a preset (local Ollama needs no key, or paste a free Groq / OpenRouter key).",
                icon = Icons.Rounded.AutoAwesome,
                iconTint = palette.accent,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DesktopLyricsAiTranslator.PRESETS.forEach { preset ->
                        DesktopSecondaryButton(
                            label = if (preset.id == "ollama" && probingOllama) "Scanning Ollama..." else preset.label,
                            enabled = !probingOllama,
                            onClick = {
                                applyAiPreset(
                                    preset = preset,
                                    onFieldsUpdated = { nextUrl, nextModel ->
                                        baseUrl = nextUrl
                                        model = nextModel
                                        testResult = null
                                    },
                                    setProbing = { probingOllama = it },
                                    savePreset = { nextUrl, nextModel ->
                                        services.settings.update {
                                            it.copy(
                                                lyricsTranslateProvider = DesktopLyricsTranslateProvider.AI,
                                                lyricsAiBaseUrl = nextUrl,
                                                lyricsAiModel = nextModel,
                                            )
                                        }
                                    },
                                    onStatus = navigator::showStatus,
                                    scope = scope,
                                )
                            },
                        )
                    }
                }

                CompactSettingsInputField(
                    label = "Endpoint URL",
                    value = baseUrl,
                    placeholder = "https://api.groq.com/openai/v1",
                    onValueChange = {
                        baseUrl = it
                        testResult = null
                    },
                )

                CompactSettingsInputField(
                    label = "Model",
                    value = model,
                    placeholder = "llama-3.3-70b-versatile",
                    onValueChange = {
                        model = it
                        testResult = null
                    },
                )

                val isLoopback = remember(baseUrl) { DesktopLyricsAiTranslator.isLoopbackUrl(baseUrl) }
                CompactSettingsInputField(
                    label = "API Key",
                    value = apiKey,
                    placeholder = if (isLoopback) "Not needed for local Ollama" else "Paste API key...",
                    secret = !showKey,
                    onValueChange = {
                        apiKey = it
                        testResult = null
                    },
                    trailing = {
                        DesktopIconButton(
                            icon = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showKey) "Hide API key" else "Show API key",
                            onClick = { showKey = !showKey },
                            size = 26.dp,
                            iconSize = 15.dp,
                        )
                    },
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DesktopPrimaryButton(
                        label = "Save",
                        icon = Icons.Rounded.Check,
                        enabled = isDirty,
                        onClick = {
                            scope.launch {
                                services.settings.update {
                                    it.copy(
                                        lyricsAiBaseUrl = baseUrl.trim(),
                                        lyricsAiModel = model.trim(),
                                        lyricsAiApiKey = apiKey.trim(),
                                    )
                                }
                                navigator.showStatus("AI translator settings saved")
                            }
                        },
                    )

                    DesktopSecondaryButton(
                        label = if (testing) "Testing..." else "Test Slang",
                        icon = Icons.Rounded.PlayArrow,
                        enabled = !testing && baseUrl.isNotBlank() && model.isNotBlank(),
                        onClick = {
                            scope.launch {
                                testing = true
                                testResult = null
                                val trimmedUrl = baseUrl.trim()
                                val trimmedModel = model.trim()
                                val trimmedKey = apiKey.trim()
                                services.settings.update {
                                    it.copy(
                                        lyricsAiBaseUrl = trimmedUrl,
                                        lyricsAiModel = trimmedModel,
                                        lyricsAiApiKey = trimmedKey,
                                    )
                                }
                                val targetLang = DesktopLyricTranslate.resolveTargetLanguage(
                                    lyricsTranslateLanguage = settings.lyricsTranslateLanguage,
                                    appLanguage = settings.language,
                                )
                                val cfg = DesktopLyricsTranslateConfig(
                                    provider = DesktopLyricsTranslateProvider.AI,
                                    aiBaseUrl = trimmedUrl,
                                    aiModel = trimmedModel,
                                    aiApiKey = trimmedKey,
                                    uncensoredSlang = settings.lyricsAllowUncensoredSlang,
                                )
                                val result = try {
                                    withContext(Dispatchers.IO) {
                                        DesktopLyricsAiTranslator.testConnection(cfg, targetLang)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    DesktopLyricsAiTestResult(ok = false, error = e.message ?: "Test failed")
                                }
                                testResult = result
                                testing = false
                            }
                        },
                    )

                    if (hasAiConfig) {
                        DesktopSecondaryButton(
                            label = "Clear",
                            icon = Icons.Rounded.DeleteOutline,
                            onClick = {
                                baseUrl = ""
                                model = ""
                                apiKey = ""
                                testResult = null
                                scope.launch {
                                    services.settings.update {
                                        it.copy(
                                            lyricsTranslateProvider = DesktopLyricsTranslateProvider.AUTO,
                                            lyricsAiBaseUrl = "",
                                            lyricsAiModel = "",
                                            lyricsAiApiKey = "",
                                        )
                                    }
                                    navigator.showStatus("AI translator cleared")
                                }
                            },
                        )
                    }
                }

                testResult?.let { res ->
                    val bg = if (res.ok) Color(0xFF10B981).copy(alpha = 0.14f) else palette.destructive.copy(alpha = 0.14f)
                    val fg = if (res.ok) Color(0xFF34D399) else palette.destructive
                    Text(
                        text = if (res.ok) "Preview: ${res.preview.orEmpty()}" else "Error: ${res.error.orEmpty()}",
                        color = fg,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(bg)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

private fun applyAiPreset(
    preset: DesktopLyricsAiPreset,
    onFieldsUpdated: (String, String) -> Unit,
    setProbing: (Boolean) -> Unit,
    savePreset: suspend (String, String) -> Unit,
    onStatus: (String) -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    if (preset.id != "ollama") {
        onFieldsUpdated(preset.baseUrl, preset.defaultModel)
        scope.launch {
            savePreset(preset.baseUrl, preset.defaultModel)
            onStatus("${preset.label} preset selected")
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
        onFieldsUpdated(preset.baseUrl, pickedModel)
        savePreset(preset.baseUrl, pickedModel)
        setProbing(false)
        if (installed.isNotEmpty()) {
            onStatus("Ollama detected: $pickedModel")
        } else {
            onStatus("Ollama preset applied (start Ollama locally to use)")
        }
    }
}

@Composable
private fun CompactSettingsInputField(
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
    val shape = RoundedCornerShape(6.dp)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            color = palette.textMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(shape)
                .background(if (focused) palette.surfaceHover else palette.surfaceRaised)
                .border(
                    width = if (focused) 1.5.dp else 1.dp,
                    color = if (focused) palette.accent.copy(alpha = 0.85f) else palette.border,
                    shape = shape,
                )
                .padding(horizontal = 10.dp),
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
                    modifier = Modifier.fillMaxWidth().onFocusChanged { trackFocus(it.isFocused) },
                )
            }
            if (trailing != null) {
                trailing()
            }
        }
    }
}

private fun translateProviderLabel(provider: DesktopLyricsTranslateProvider): String = when (provider) {
    DesktopLyricsTranslateProvider.AUTO -> "Auto"
    DesktopLyricsTranslateProvider.AI -> "AI (LLM)"
    DesktopLyricsTranslateProvider.BING -> "Bing"
    DesktopLyricsTranslateProvider.YANDEX -> "Yandex"
    DesktopLyricsTranslateProvider.GOOGLE -> "Google"
}

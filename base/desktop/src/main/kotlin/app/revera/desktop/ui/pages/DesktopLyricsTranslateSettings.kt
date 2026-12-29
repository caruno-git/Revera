/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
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
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val scope = rememberCoroutineScope()

    var baseUrl by remember { mutableStateOf(settings.lyricsAiBaseUrl) }
    var model by remember { mutableStateOf(settings.lyricsAiModel) }
    var apiKey by remember { mutableStateOf(settings.lyricsAiApiKey) }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var probingOllama by remember { mutableStateOf(false) }
    var detectedOllamaModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var testSnapshot by remember { mutableStateOf<AiTranslatorTestSnapshot?>(null) }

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
    val isLoopback = remember(baseUrl) { DesktopLyricsAiTranslator.isLoopbackUrl(baseUrl) }
    val activePresetId = remember(baseUrl) { resolveActivePresetId(baseUrl, DesktopLyricsAiTranslator.PRESETS) }
    val animMs = if (palette.liteGpuMode) 0 else 170

    SettingsControlBlock(
        title = if (ru) "\u0421\u0435\u0440\u0432\u0438\u0441 \u043F\u0435\u0440\u0435\u0432\u043E\u0434\u0430" else "Translation Engine",
        description = if (ru) {
            "\u0410\u0432\u0442\u043E \u0438\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u0435\u0442 \u0418\u0418 \u043F\u0440\u0438 \u043D\u0430\u043B\u0438\u0447\u0438\u0438 \u043D\u0430\u0441\u0442\u0440\u043E\u0435\u043A, \u0438\u043D\u0430\u0447\u0435 Bing \u0441 \u0440\u0435\u0437\u0435\u0440\u0432\u043D\u044B\u043C\u0438 Yandex \u0438 Google."
        } else {
            "Auto uses AI when configured, otherwise Bing with Yandex and Google fallbacks."
        },
        icon = Icons.Rounded.Translate,
        iconTint = palette.textSecondary,
    ) {
        SettingsSegmentedPills(
            options = DesktopLyricsTranslateProvider.entries,
            selected = settings.lyricsTranslateProvider,
            labelOf = { translateProviderLabel(it, ru) },
            onSelect = { provider ->
                scope.launch {
                    services.settings.update { it.copy(lyricsTranslateProvider = provider) }
                }
            },
        )
    }

    AnimatedVisibility(
        visible = showAiPanel,
        enter = if (palette.liteGpuMode) {
            EnterTransition.None
        } else {
            expandVertically(tween(animMs, easing = ReveraEaseOut)) + fadeIn(tween(140, easing = ReveraEaseOut))
        },
        exit = if (palette.liteGpuMode) {
            ExitTransition.None
        } else {
            shrinkVertically(tween(130, easing = ReveraStandardEasing)) + fadeOut(tween(100, easing = ReveraStandardEasing))
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (ru) "\u0421\u043B\u0435\u043D\u0433 \u0438 \u043B\u0435\u043A\u0441\u0438\u043A\u0430 \u0431\u0435\u0437 \u0446\u0435\u043D\u0437\u0443\u0440\u044B (\u0418\u0418)" else "Uncensored Slang & Profanity (AI)",
                description = if (ru) {
                    "\u0421\u043E\u0445\u0440\u0430\u043D\u044F\u0442\u044C \u0441\u043B\u0435\u043D\u0433, \u0438\u0434\u0438\u043E\u043C\u044B \u0438 \u043F\u0440\u044F\u043C\u044B\u0435 \u0444\u043E\u0440\u043C\u0443\u043B\u0438\u0440\u043E\u0432\u043A\u0438 \u043F\u0440\u0438 \u043F\u0435\u0440\u0435\u0432\u043E\u0434\u0435."
                } else {
                    "Keep rap slang, idioms, and explicit wording intact without censoring."
                },
                icon = Icons.Rounded.Whatshot,
                iconTint = palette.textSecondary,
                checked = settings.lyricsAllowUncensoredSlang,
                onCheckedChange = { enabled ->
                    scope.launch {
                        services.settings.update { it.copy(lyricsAllowUncensoredSlang = enabled) }
                    }
                },
            )

            SettingsRowDivider()
            SettingsControlBlock(
                title = if (ru) "\u041D\u0430\u0441\u0442\u0440\u043E\u0439\u043A\u0430 \u0418\u0418-\u043F\u0435\u0440\u0435\u0432\u043E\u0434\u0447\u0438\u043A\u0430" else "AI Translator Setup",
                description = if (ru) {
                    "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u043F\u0440\u043E\u0432\u0430\u0439\u0434\u0435\u0440\u0430 \u0438\u043B\u0438 \u0443\u043A\u0430\u0436\u0438\u0442\u0435 OpenAI-\u0441\u043E\u0432\u043C\u0435\u0441\u0442\u0438\u043C\u044B\u0439 \u0430\u0434\u0440\u0435\u0441. \u0414\u043B\u044F \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u043E\u0439 Ollama \u043A\u043B\u044E\u0447 \u043D\u0435 \u043D\u0443\u0436\u0435\u043D."
                } else {
                    "Pick a preset or enter an OpenAI-compatible address. Local Ollama needs no API key."
                },
                icon = Icons.Rounded.Tune,
                iconTint = palette.textSecondary,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DesktopLyricsAiTranslator.PRESETS.forEach { preset ->
                        val chipLabel = if (preset.id == "ollama" && probingOllama) {
                            if (ru) "\u041F\u043E\u0438\u0441\u043A Ollama\u2026" else "Scanning Ollama\u2026"
                        } else {
                            preset.label
                        }
                        AiPresetChipButton(
                            label = chipLabel,
                            selected = activePresetId == preset.id,
                            enabled = !probingOllama,
                            onClick = {
                                applyAiPreset(
                                    preset = preset,
                                    isRussian = ru,
                                    onFieldsUpdated = { nextUrl, nextModel ->
                                        baseUrl = nextUrl
                                        model = nextModel
                                        testSnapshot = null
                                    },
                                    onOllamaModelsDetected = { detectedOllamaModels = it },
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

                if (isLoopback && detectedOllamaModels.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = if (ru) {
                                "\u041D\u0430\u0439\u0434\u0435\u043D\u043D\u044B\u0435 \u043C\u043E\u0434\u0435\u043B\u0438 Ollama (${detectedOllamaModels.size})"
                            } else {
                                "Detected local Ollama models (${detectedOllamaModels.size})"
                            },
                            color = palette.textMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            detectedOllamaModels.take(8).forEach { localModel ->
                                AiPresetChipButton(
                                    label = localModel,
                                    selected = model.trim() == localModel,
                                    enabled = !probingOllama,
                                    onClick = {
                                        model = localModel
                                        testSnapshot = null
                                        scope.launch {
                                            services.settings.update { it.copy(lyricsAiModel = localModel) }
                                            navigator.showStatus(
                                                if (ru) "\u0412\u044B\u0431\u0440\u0430\u043D\u0430 \u043C\u043E\u0434\u0435\u043B\u044C: $localModel" else "Selected local model: $localModel",
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                AiTranslatorInputField(
                    label = if (ru) "\u0410\u0434\u0440\u0435\u0441 \u0441\u0435\u0440\u0432\u0435\u0440\u0430" else "Endpoint URL",
                    value = baseUrl,
                    placeholder = "https://api.groq.com/openai/v1",
                    onValueChange = {
                        baseUrl = it
                        testSnapshot = null
                    },
                )

                AiTranslatorInputField(
                    label = if (ru) "\u041C\u043E\u0434\u0435\u043B\u044C" else "Model",
                    value = model,
                    placeholder = "llama-3.3-70b-versatile",
                    onValueChange = {
                        model = it
                        testSnapshot = null
                    },
                )

                AiTranslatorInputField(
                    label = if (ru) "API-\u043A\u043B\u044E\u0447" else "API Key",
                    value = apiKey,
                    placeholder = if (isLoopback) {
                        if (ru) "\u041D\u0435 \u0442\u0440\u0435\u0431\u0443\u0435\u0442\u0441\u044F \u0434\u043B\u044F \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u043E\u0439 Ollama" else "Not needed for local Ollama"
                    } else {
                        if (ru) "\u0412\u0441\u0442\u0430\u0432\u044C\u0442\u0435 API-\u043A\u043B\u044E\u0447\u2026" else "Paste API key\u2026"
                    },
                    secret = !showKey,
                    onValueChange = {
                        apiKey = it
                        testSnapshot = null
                    },
                    trailing = {
                        AiKeyVisibilityButton(
                            visible = showKey,
                            onToggle = { showKey = !showKey },
                        )
                    },
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DesktopPrimaryButton(
                        label = if (ru) "\u0421\u043E\u0445\u0440\u0430\u043D\u0438\u0442\u044C" else "Save",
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
                                navigator.showStatus(if (ru) "\u041D\u0430\u0441\u0442\u0440\u043E\u0439\u043A\u0438 \u0418\u0418-\u043F\u0435\u0440\u0435\u0432\u043E\u0434\u0447\u0438\u043A\u0430 \u0441\u043E\u0445\u0440\u0430\u043D\u0435\u043D\u044B" else "AI translator settings saved")
                            }
                        },
                    )

                    DesktopSecondaryButton(
                        label = if (testing) {
                            if (ru) "\u041F\u0440\u043E\u0432\u0435\u0440\u043A\u0430\u2026" else "Testing\u2026"
                        } else {
                            if (ru) "\u041F\u0440\u043E\u0432\u0435\u0440\u0438\u0442\u044C \u0441\u043B\u0435\u043D\u0433" else "Test Slang"
                        },
                        icon = Icons.Rounded.PlayArrow,
                        enabled = !testing && baseUrl.isNotBlank() && model.isNotBlank(),
                        onClick = {
                            scope.launch {
                                testing = true
                                testSnapshot = null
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
                                val startedNs = System.nanoTime()
                                val result = try {
                                    withContext(Dispatchers.IO) {
                                        DesktopLyricsAiTranslator.testConnection(cfg, targetLang)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    DesktopLyricsAiTestResult(ok = false, error = null)
                                }
                                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
                                testSnapshot = buildAiTestSnapshot(
                                    result = result,
                                    targetLang = targetLang,
                                    modelName = trimmedModel,
                                    latencyMs = elapsedMs,
                                )
                                testing = false
                            }
                        },
                    )

                    if (hasAiConfig) {
                        DesktopSecondaryButton(
                            label = if (ru) "\u041E\u0447\u0438\u0441\u0442\u0438\u0442\u044C" else "Clear",
                            icon = Icons.Rounded.DeleteOutline,
                            onClick = {
                                baseUrl = ""
                                model = ""
                                apiKey = ""
                                detectedOllamaModels = emptyList()
                                testSnapshot = null
                                scope.launch {
                                    services.settings.update {
                                        it.copy(
                                            lyricsTranslateProvider = DesktopLyricsTranslateProvider.AUTO,
                                            lyricsAiBaseUrl = "",
                                            lyricsAiModel = "",
                                            lyricsAiApiKey = "",
                                        )
                                    }
                                    navigator.showStatus(if (ru) "\u041D\u0430\u0441\u0442\u0440\u043E\u0439\u043A\u0438 \u0418\u0418-\u043F\u0435\u0440\u0435\u0432\u043E\u0434\u0447\u0438\u043A\u0430 \u043E\u0447\u0438\u0449\u0435\u043D\u044B" else "AI translator cleared")
                                }
                            },
                        )
                    }
                }

                AiSlangPreviewBlock(
                    testing = testing,
                    modelName = model.trim(),
                    snapshot = testSnapshot,
                )
            }
        }
    }
}

private fun resolveActivePresetId(
    rawBaseUrl: String,
    presets: List<DesktopLyricsAiPreset>,
): String? {
    val trimmed = rawBaseUrl.trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    val exact = presets.firstOrNull { preset ->
        preset.baseUrl.isNotBlank() && preset.baseUrl.trimEnd('/').equals(trimmed, ignoreCase = true)
    }
    if (exact != null) return exact.id
    return presets.firstOrNull { it.baseUrl.isBlank() }?.id
}

private fun translateProviderLabel(provider: DesktopLyricsTranslateProvider, ru: Boolean): String = when (provider) {
    DesktopLyricsTranslateProvider.AUTO -> if (ru) "\u0410\u0432\u0442\u043E" else "Auto"
    DesktopLyricsTranslateProvider.AI -> if (ru) "\u0418\u0418 (LLM)" else "AI (LLM)"
    DesktopLyricsTranslateProvider.BING -> "Bing"
    DesktopLyricsTranslateProvider.YANDEX -> if (ru) "\u042F\u043D\u0434\u0435\u043A\u0441" else "Yandex"
    DesktopLyricsTranslateProvider.GOOGLE -> "Google"
}

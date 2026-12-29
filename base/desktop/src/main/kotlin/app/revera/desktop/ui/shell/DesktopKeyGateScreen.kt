/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopKeyActivationResult
import app.revera.desktop.contracts.DesktopKeyLockReason
import app.revera.desktop.host.DesktopBrowserSessionHelper
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor

private val KeyGateInputShape = RoundedCornerShape(12.dp)
private val KeyGateButtonShape = RoundedCornerShape(12.dp)
private val KeyGatePillShape = RoundedCornerShape(10.dp)

@Composable
fun DesktopKeyGateScreen(
    services: DesktopAppServices,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val keyState by services.accessKey.state.collectAsState()
    val config = services.accessKey.config

    var keyInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var openingGetKey by remember { mutableStateOf(false) }
    var feedbackError by remember { mutableStateOf<String?>(null) }
    var inputFocused by remember { mutableStateOf(false) }
    val trackFocus = rememberDesktopTextInputFocusCallback { inputFocused = it }

    val lockedState = keyState as? DesktopAccessKeyState.Locked
    val stateReasonMessage = lockedState
        ?.takeIf { it.reason != DesktopKeyLockReason.NO_KEY }
        ?.let { localizedLockReason(strings, it.reason) }
    val activeError = feedbackError ?: stateReasonMessage

    fun submitActivation() {
        val trimmed = keyInput.trim()
        if (trimmed.isEmpty() || busy) return
        busy = true
        feedbackError = null
        scope.launch {
            try {
                when (val result = services.accessKey.activate(trimmed)) {
                    is DesktopKeyActivationResult.Activated -> {
                        keyInput = ""
                        feedbackError = null
                    }
                    is DesktopKeyActivationResult.Failed -> {
                        feedbackError = localizedLockReason(strings, result.reason)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopKeyGate", "Key activation failed: ${e.message}", e)
                feedbackError = strings.t("keys.error_network")
            } finally {
                busy = false
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page),
    ) {
        val showCoverWall = maxWidth >= 840.dp
        val horizontalPadding = if (showCoverWall) 48.dp else 24.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (showCoverWall) {
                DesktopWelcomeCoverWall(
                    liteGpuMode = palette.liteGpuMode,
                    pageColor = palette.page,
                    services = services,
                    modifier = Modifier.weight(0.5f).fillMaxHeight(),
                )
            }

            Box(
                modifier = Modifier
                    .weight(if (showCoverWall) 0.5f else 1f)
                    .fillMaxHeight()
                    .background(palette.page),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = horizontalPadding, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        DesktopReveraBrandLogo(
                            accent = palette.accent,
                            modifier = Modifier.size(56.dp),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = strings.t("keys.gate_title"),
                            color = palette.textPrimary,
                            fontSize = 26.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = strings.t("keys.gate_subtitle"),
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            textAlign = TextAlign.Center,
                        )

                        if (!activeError.isNullOrBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(KeyGateInputShape)
                                    .background(palette.destructive.copy(alpha = 0.14f))
                                    .border(1.dp, palette.destructive.copy(alpha = 0.45f), KeyGateInputShape)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = palette.destructive,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = activeError,
                                    color = palette.textPrimary,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(KeyGateInputShape)
                                .background(palette.surface)
                                .then(
                                    if (inputFocused) Modifier.border(2.dp, palette.accent, KeyGateInputShape)
                                    else Modifier.border(1.dp, palette.border, KeyGateInputShape),
                                )
                                .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = if (inputFocused) palette.accent else palette.textMuted,
                                modifier = Modifier.size(18.dp),
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (keyInput.isEmpty()) {
                                    Text(
                                        text = strings.t("keys.input_placeholder"),
                                        color = palette.textMuted,
                                        fontSize = 14.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                BasicTextField(
                                    value = keyInput,
                                    onValueChange = { next ->
                                        keyInput = next.replace("\r", "").replace("\n", "").take(190)
                                        if (feedbackError != null) feedbackError = null
                                    },
                                    singleLine = true,
                                    enabled = !busy,
                                    textStyle = TextStyle(
                                        color = palette.textPrimary,
                                        fontSize = 14.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    cursorBrush = SolidColor(palette.accent),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { trackFocus(it.isFocused) }
                                        .onPreviewKeyEvent { keyEvent ->
                                            if (keyEvent.type == KeyEventType.KeyDown &&
                                                (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)
                                            ) {
                                                submitActivation()
                                                true
                                            } else {
                                                false
                                            }
                                        },
                                )
                            }
                            KeyGateIconPill(
                                label = strings.t("keys.paste_btn"),
                                icon = Icons.Rounded.ContentPaste,
                                enabled = !busy,
                                onClick = {
                                    val pasted = readTextFromDesktopClipboard()?.trim().orEmpty()
                                    if (pasted.isNotEmpty()) {
                                        keyInput = pasted.replace("\r", "").replace("\n", "").take(190)
                                        feedbackError = null
                                    }
                                },
                            )
                        }

                        KeyGateActionButton(
                            label = if (busy) strings.t("keys.activating") else strings.t("keys.activate_btn"),
                            icon = Icons.Rounded.Key,
                            primary = true,
                            busy = busy,
                            enabled = !busy && keyInput.trim().isNotEmpty(),
                            onClick = ::submitActivation,
                        )

                        if (config.hasGetKeyDestination()) {
                            KeyGateActionButton(
                                label = strings.t("keys.get_key_btn"),
                                icon = DesktopReveraIcons.External,
                                primary = false,
                                busy = openingGetKey,
                                enabled = !busy && !openingGetKey,
                                onClick = {
                                    if (openingGetKey || busy) return@KeyGateActionButton
                                    openingGetKey = true
                                    scope.launch {
                                        try {
                                            val targetUrl = services.accessKey.resolveGetKeyUrl()
                                            if (!targetUrl.isNullOrBlank()) {
                                                withContext(Dispatchers.IO) {
                                                    DesktopBrowserSessionHelper.openSystemBrowser(targetUrl, services.logger)
                                                }
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            services.logger.warn("DesktopKeyGate", "Open get-key URL failed: ${e.message}", e)
                                            feedbackError = strings.t("keys.error_network")
                                        } finally {
                                            openingGetKey = false
                                        }
                                    }
                                },
                            )
                        }

                        Text(
                            text = strings.tf("keys.device_id_label", services.accessKey.deviceId.take(18)),
                            style = LocalTextStyle.current.copy(fontFeatureSettings = DesktopTabularNumsFeature),
                            color = palette.textMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

internal fun localizedLockReason(strings: ReveraStrings, reason: DesktopKeyLockReason): String = when (reason) {
    DesktopKeyLockReason.NO_KEY -> strings.t("keys.error_no_key")
    DesktopKeyLockReason.INVALID_KEY -> strings.t("keys.error_invalid")
    DesktopKeyLockReason.EXPIRED -> strings.t("keys.error_expired")
    DesktopKeyLockReason.REVOKED -> strings.t("keys.error_revoked")
    DesktopKeyLockReason.BOUND_OTHER_DEVICE -> strings.t("keys.error_other_device")
    DesktopKeyLockReason.TAMPERED -> strings.t("keys.error_tampered")
    DesktopKeyLockReason.RATE_LIMITED -> strings.t("keys.error_rate_limited")
    DesktopKeyLockReason.NETWORK_ERROR -> strings.t("keys.error_network")
    DesktopKeyLockReason.SERVER_UNCONFIGURED -> strings.t("keys.error_unconfigured")
}

@Composable
private fun KeyGateActionButton(
    label: String,
    icon: ImageVector,
    primary: Boolean,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = app.revera.desktop.ui.look.isKeyboardFocusVisible(focused)

    val alpha = if (enabled) 1f else 0.52f
    val bg = when {
        primary && hovered && enabled -> palette.accent.copy(alpha = 0.88f)
        primary -> palette.accent.copy(alpha = alpha)
        hovered && enabled -> palette.surfaceHover
        else -> palette.surface
    }
    val fg = if (primary) palette.onAccent else palette.textPrimary.copy(alpha = alpha)
    val borderMod = when {
        showFocus && enabled -> Modifier.border(2.dp, if (primary) Color.White else palette.accent, KeyGateButtonShape)
        !primary -> Modifier.border(1.dp, palette.border, KeyGateButtonShape)
        else -> Modifier
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(KeyGateButtonShape)
            .background(bg)
            .then(borderMod)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .reveraPressable(
                pressedScale = 0.98f,
                liteGpuMode = palette.liteGpuMode,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = fg)
        } else {
            Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        }
        Text(text = label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun KeyGateIconPill(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = app.revera.desktop.ui.look.isKeyboardFocusVisible(focused)

    Row(
        modifier = Modifier
            .clip(KeyGatePillShape)
            .background(if (hovered && enabled) palette.surfaceHover else palette.surfaceRaised)
            .then(if (showFocus && enabled) Modifier.border(2.dp, palette.accent, KeyGatePillShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
        Text(text = label, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

private fun readTextFromDesktopClipboard(): String? = runCatching {
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
        clipboard.getData(DataFlavor.stringFlavor) as? String
    } else {
        null
    }
}.getOrNull()

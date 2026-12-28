/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.VerticalScrollbar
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.audio.AutoEqCatalogLoader
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private const val MAX_VISIBLE_PROFILES = 60

@Composable
internal fun AutoEqBrowserSection(
    services: DesktopAppServices,
    activeProfileName: String?,
    onSelectProfile: (DesktopAutoEqProfile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var profiles by remember { mutableStateOf<List<DesktopAutoEqProfile>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var reloadNonce by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(reloadNonce) {
        loading = true
        loadError = null
        try {
            profiles = withContext(Dispatchers.IO) { services.autoEqCatalog() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("AutoEqBrowser", "Could not load AutoEQ catalog: ${e.message}")
            loadError = if (s.isRussian) {
                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u043A\u0430\u0442\u0430\u043B\u043E\u0433 \u043D\u0430\u0443\u0448\u043D\u0438\u043A\u043E\u0432."
            } else {
                "Could not load headphone catalog."
            }
        } finally {
            loading = false
        }
    }

    val filtered = remember(profiles, query) { AutoEqCatalogLoader.search(profiles, query) }
    val visible = remember(filtered) {
        if (filtered.size > MAX_VISIBLE_PROFILES) filtered.subList(0, MAX_VISIBLE_PROFILES) else filtered
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(DspBayShape)
            .background(dspBayFill(palette))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DesktopTextInputBox(
            value = query,
            onValueChange = { query = it },
            placeholder = if (s.isRussian) {
                "\u041F\u043E\u0438\u0441\u043A \u043C\u043E\u0434\u0435\u043B\u0438 \u043D\u0430\u0443\u0448\u043D\u0438\u043A\u043E\u0432…"
            } else {
                "Search headphone model or source…"
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(15.dp),
                )
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.Close,
                        contentDescription = s.t("common.clear_filter"),
                        onClick = { query = "" },
                        size = 28.dp,
                        iconSize = 14.dp,
                    )
                }
            } else {
                null
            },
        )

        val currentError = loadError
        when {
            loading -> {
                DesktopListSkeleton(
                    rowCount = 4,
                    showLeadingArtwork = false,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }

            currentError != null -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = palette.destructive,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(currentError, color = palette.destructive, fontSize = 12.sp)
                    }
                    DesktopDspActionButton(label = s.t("common.retry"), onClick = { reloadNonce += 1 })
                }
            }

            filtered.isEmpty() -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (profiles.isEmpty()) {
                            if (s.isRussian) {
                                "\u0412\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0435 \u043F\u0440\u043E\u0444\u0438\u043B\u0438 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B. \u0417\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u0435 \u0441\u0432\u043E\u0439 \u0444\u0430\u0439\u043B \u0447\u0435\u0440\u0435\u0437 «\u0418\u043C\u043F\u043E\u0440\u0442 .txt»."
                            } else {
                                "No bundled headphone profiles available. Use Import .txt to load a custom file."
                            }
                        } else if (s.isRussian) {
                            "\u041D\u0435\u0442 \u043F\u0440\u043E\u0444\u0438\u043B\u0435\u0439 \u043F\u043E \u0437\u0430\u043F\u0440\u043E\u0441\u0443 «$query»."
                        } else {
                            "No headphone profiles match \"$query\"."
                        },
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    if (query.isNotEmpty()) {
                        DesktopDspActionButton(label = s.t("common.clear_filter"), onClick = { query = "" })
                    }
                }
            }

            else -> {
                Text(
                    text = if (filtered.size > MAX_VISIBLE_PROFILES) {
                        if (s.isRussian) {
                            "\u041F\u043E\u043A\u0430\u0437\u0430\u043D\u043E $MAX_VISIBLE_PROFILES \u0438\u0437 ${filtered.size}. \u0423\u0442\u043E\u0447\u043D\u0438\u0442\u0435 \u043F\u043E\u0438\u0441\u043A."
                        } else {
                            "Showing $MAX_VISIBLE_PROFILES of ${filtered.size} profiles. Narrow your search."
                        }
                    } else if (s.isRussian) {
                        "\u041F\u0440\u043E\u0444\u0438\u043B\u0435\u0439: ${filtered.size}"
                    } else {
                        "${filtered.size} profiles"
                    },
                    color = palette.textMuted,
                    style = TextStyle(fontSize = 11.sp, fontFeatureSettings = DesktopTabularNumsFeature),
                )
                Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize().padding(end = 8.dp),
                    ) {
                        items(
                            count = visible.size,
                            key = { idx -> "${visible[idx].name}|${visible[idx].source}|$idx" },
                        ) { idx ->
                            val profile = visible[idx]
                            AutoEqProfileRow(
                                profile = profile,
                                selected = profile.name.equals(activeProfileName, ignoreCase = true),
                                onClick = { onSelectProfile(profile) },
                            )
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(listState),
                        style = desktopScrollbarStyle(palette),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoEqProfileRow(
    profile: DesktopAutoEqProfile,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DspControlShape)
            .background(
                when {
                    selected -> dspActiveSegmentFill(palette)
                    hovered -> dspTonalHoverFill(palette)
                    else -> Color.Transparent
                },
            )
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(interactionSource = interactionSource)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile.name,
                color = if (selected) Color.White else palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = String.format(
                    Locale.ROOT,
                    "%s · %s %+.1f dB",
                    profile.source,
                    if (s.isRussian) "Preamp" else "Preamp",
                    profile.preampDb,
                ),
                color = palette.textMuted,
                style = TextStyle(fontSize = 11.sp, fontFeatureSettings = DesktopTabularNumsFeature),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u043D\u044B\u0439 \u043F\u0440\u043E\u0444\u0438\u043B\u044C" else "Active profile",
                tint = palette.accent,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
internal fun DesktopTextInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minHeightDp: Int = 36,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    var focused by remember { mutableStateOf(false) }
    val trackFocus = rememberDesktopTextInputFocusCallback { focused = it }
    val borderColor = if (focused) palette.accent else palette.border
    val borderWidth = if (focused) 2.dp else 0.5.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(minHeightDp.dp)
            .clip(DspInputShape)
            .background(dspTonalFill(palette))
            .border(borderWidth, borderColor, DspInputShape)
            .padding(horizontal = 10.dp, vertical = if (singleLine) 0.dp else 8.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingIcon != null) leadingIcon()
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    maxLines = if (singleLine) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier.fillMaxWidth().onFocusChanged { trackFocus(it.isFocused) },
            )
        }
        if (trailingIcon != null) trailingIcon()
    }
}

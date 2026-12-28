/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopListSkeleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Locale

private const val COPY_FEEDBACK_DURATION_MS = 2_000L

@Composable
internal fun DesktopTrackCreditsContent(
    track: DesktopAudioTrack?,
    services: DesktopAppServices,
    modifier: Modifier = Modifier,
    navigator: DesktopNavigator? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var loading by remember(track?.uri) { mutableStateOf(false) }
    var credits by remember(track?.uri) { mutableStateOf<DesktopTrackCredits?>(null) }
    var error by remember(track?.uri) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(track?.uri) { mutableIntStateOf(0) }
    var copiedFeedback by remember(track?.uri) { mutableStateOf<String?>(null) }
    var copiedAll by remember(track?.uri) { mutableStateOf(false) }

    LaunchedEffect(track?.uri, reloadNonce) {
        if (track == null) {
            credits = null
            error = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            credits = services.library.loadTrackCredits(track.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("TrackCreditsPanel", "Could not load track credits: ${e.message}")
            error = if (s.isRussian) {
                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u0441\u0432\u0435\u0434\u0435\u043D\u0438\u044F \u043E\u0431 \u0430\u0432\u0442\u043E\u0440\u0430\u0445."
            } else {
                "Could not load track credits."
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback != null) {
            delay(COPY_FEEDBACK_DURATION_MS)
            copiedFeedback = null
        }
    }

    LaunchedEffect(copiedAll) {
        if (copiedAll) {
            delay(COPY_FEEDBACK_DURATION_MS)
            copiedAll = false
        }
    }

    val resolved = credits
    val groupedRoles = remember(resolved, s.isRussian) { groupCreditRoles(resolved?.roles.orEmpty(), s.isRussian) }
    val sourceText = resolved?.source?.trim()?.takeIf { it.isNotEmpty() }
    val hasCopyableContent = groupedRoles.isNotEmpty() || sourceText != null
    val displayTitle = track?.title?.trim()?.takeIf { it.isNotEmpty() && !isUnresolvedQueueTrack(track) }
    val headerSubtitle = copiedFeedback ?: displayTitle
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        SidePanelHeader(
            title = s.t("now_playing.credits"),
            subtitle = headerSubtitle,
            showCloseButton = false,
            actions = {
                if (hasCopyableContent && track != null) {
                    SidePanelGhostTextButton(
                        label = when {
                            copiedAll && s.isRussian -> "\u0421\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u043D\u043E"
                            copiedAll -> "Copied"
                            s.isRussian -> "\u041A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u0442\u044C"
                            else -> "Copy"
                        },
                        onClick = {
                            val payload = formatCreditsClipboardText(track.title, groupedRoles, sourceText, s.isRussian)
                            if (copyToDesktopClipboard(payload)) {
                                copiedAll = true
                                navigator?.showStatus(
                                    if (s.isRussian) "\u0421\u0432\u0435\u0434\u0435\u043D\u0438\u044F \u043E \u0442\u0440\u0435\u043A\u0435 \u0441\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u043D\u044B" else "Copied track credits",
                                )
                            } else {
                                copiedFeedback = if (s.isRussian) "\u0411\u0443\u0444\u0435\u0440 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D" else "Clipboard unavailable"
                                navigator?.showStatus(
                                    if (s.isRussian) "\u0411\u0443\u0444\u0435\u0440 \u043E\u0431\u043C\u0435\u043D\u0430 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D" else "Clipboard is unavailable",
                                )
                            }
                        },
                    )
                }
            },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                track == null -> SidePanelEmptyState(
                    title = if (s.isRussian) "\u041D\u0435\u0442 \u0430\u043A\u0442\u0438\u0432\u043D\u043E\u0433\u043E \u0442\u0440\u0435\u043A\u0430" else "No active track",
                    body = if (s.isRussian) {
                        "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0442\u0440\u0435\u043A, \u0447\u0442\u043E\u0431\u044B \u043F\u043E\u0441\u043C\u043E\u0442\u0440\u0435\u0442\u044C \u0438\u0441\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u0435\u0439, \u0430\u0432\u0442\u043E\u0440\u043E\u0432 \u0438 \u043F\u0440\u043E\u0434\u044E\u0441\u0435\u0440\u043E\u0432."
                    } else {
                        "Play a track to inspect performer, writer, and production credits."
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                loading -> DesktopListSkeleton(
                    rowCount = 5,
                    showLeadingArtwork = false,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp),
                )

                error != null -> SidePanelEmptyState(
                    title = if (s.isRussian) "\u0421\u0432\u0435\u0434\u0435\u043D\u0438\u044F \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B" else "Credits unavailable",
                    body = error.orEmpty(),
                    actionLabel = s.t("common.retry"),
                    onAction = { reloadNonce += 1 },
                    modifier = Modifier.fillMaxSize(),
                )

                !hasCopyableContent -> SidePanelEmptyState(
                    title = if (s.isRussian) "\u041D\u0435\u0442 \u0441\u0432\u0435\u0434\u0435\u043D\u0438\u0439 \u043E\u0431 \u0430\u0432\u0442\u043E\u0440\u0430\u0445" else "No credits available",
                    body = if (s.isRussian) {
                        "\u0414\u043B\u044F \u044D\u0442\u043E\u0433\u043E \u0442\u0440\u0435\u043A\u0430 \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D\u044B \u0434\u0430\u043D\u043D\u044B\u0435 \u043E\u0431 \u0430\u0432\u0442\u043E\u0440\u0430\u0445 \u0438 \u043F\u0440\u043E\u0434\u044E\u0441\u0435\u0440\u0430\u0445."
                    } else {
                        "Songwriter and production credits were not returned for this track."
                    },
                    actionLabel = s.t("common.retry"),
                    onAction = { reloadNonce += 1 },
                    modifier = Modifier.fillMaxSize(),
                )

                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        groupedRoles.forEachIndexed { index, (groupLabel, contributors) ->
                            if (index > 0) {
                                SidePanelHairline()
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SidePanelSectionHeader(label = groupLabel)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    contributors.forEach { person ->
                                        CreditContributorTag(
                                            name = person,
                                            onClick = {
                                                if (navigator != null) {
                                                    navigator.setImmersiveFullscreen(false)
                                                    navigator.navigate(DesktopRoute.Search(initialQuery = person))
                                                } else if (copyToDesktopClipboard(person)) {
                                                    copiedFeedback = if (s.isRussian) "\u0421\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u043D\u043E: $person" else "Copied $person"
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (sourceText != null) {
                            if (groupedRoles.isNotEmpty()) {
                                SidePanelHairline()
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                SidePanelSectionHeader(label = if (s.isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A" else "Source")
                                Text(
                                    text = sourceText,
                                    color = palette.textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(scrollState),
                        style = desktopScrollbarStyle(palette),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(vertical = 8.dp, horizontal = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CreditContributorTag(
    name: String,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }

    val bgColor = when {
        pressed -> sidePanelPressedFill()
        hovered || focused -> sidePanelTonalHoverFill(palette)
        else -> sidePanelTonalFill(palette)
    }

    Box(
        modifier = Modifier
            .clip(SidePanelButtonShape)
            .background(bgColor)
            .sidePanelFocusRing(focused, SidePanelButtonShape, palette.accent)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = name,
            color = palette.textPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun groupCreditRoles(
    roles: List<Pair<String, List<String>>>,
    isRussian: Boolean,
): List<Pair<String, List<String>>> {
    val performers = LinkedHashSet<String>()
    val writers = LinkedHashSet<String>()
    val producers = LinkedHashSet<String>()
    val extraGroups = LinkedHashMap<String, LinkedHashSet<String>>()

    for ((rawRole, names) in roles) {
        val cleanNames = names.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanNames.isEmpty()) continue
        val normalized = rawRole.trim().lowercase(Locale.ROOT)
        when {
            normalized.contains("perform") ||
                normalized.contains("artist") ||
                normalized.contains("vocal") ||
                normalized.contains("feat") -> performers.addAll(cleanNames)

            normalized.contains("writ") ||
                normalized.contains("compos") ||
                normalized.contains("lyric") -> writers.addAll(cleanNames)

            normalized.contains("produc") -> producers.addAll(cleanNames)

            else -> {
                val label = rawRole.trim().ifEmpty { if (isRussian) "\u0423\u0447\u0430\u0441\u0442\u043D\u0438\u043A\u0438" else "Contributors" }
                extraGroups.getOrPut(label) { LinkedHashSet() }.addAll(cleanNames)
            }
        }
    }

    return buildList {
        if (performers.isNotEmpty()) add((if (isRussian) "\u0418\u0441\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u0438" else "Performers") to performers.toList())
        if (writers.isNotEmpty()) add((if (isRussian) "\u0410\u0432\u0442\u043E\u0440\u044B" else "Writers") to writers.toList())
        if (producers.isNotEmpty()) add((if (isRussian) "\u041F\u0440\u043E\u0434\u044E\u0441\u0435\u0440\u044B" else "Producers") to producers.toList())
        extraGroups.forEach { (label, people) ->
            if (people.isNotEmpty()) add(label to people.toList())
        }
    }
}

private fun formatCreditsClipboardText(
    trackTitle: String,
    groupedRoles: List<Pair<String, List<String>>>,
    sourceText: String?,
    isRussian: Boolean,
): String = buildString {
    if (trackTitle.isNotBlank()) {
        appendLine(trackTitle.trim())
    }
    groupedRoles.forEach { (group, people) ->
        append(group)
        append(": ")
        appendLine(people.joinToString(", "))
    }
    if (!sourceText.isNullOrBlank()) {
        append(if (isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A: " else "Source: ")
        append(sourceText)
    }
}.trim()

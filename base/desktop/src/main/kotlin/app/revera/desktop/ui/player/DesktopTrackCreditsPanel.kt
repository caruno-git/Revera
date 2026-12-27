/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import kotlinx.coroutines.CancellationException

@Composable
internal fun DesktopTrackCreditsContent(
    track: DesktopAudioTrack?,
    services: DesktopAppServices,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var loading by remember(track?.uri) { mutableStateOf(false) }
    var credits by remember(track?.uri) { mutableStateOf<DesktopTrackCredits?>(null) }
    var error by remember(track?.uri) { mutableStateOf<String?>(null) }

    LaunchedEffect(track?.uri) {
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
            error = e.message ?: "Could not load track credits."
        } finally {
            loading = false
        }
    }

    val scrollState = rememberScrollState()
    Column(modifier = modifier.fillMaxSize()) {
        DesktopDrawerHeader(title = s.t("now_playing.credits"), subtitle = track?.title, showCloseButton = false)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val resolved = credits
            when {
                track == null -> CreditsEmptyMessage("No active track", "Start playing a track to view song credits.")
                loading -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = palette.accent,
                        strokeWidth = 2.5.dp,
                        trackColor = Color.White.copy(alpha = 0.16f),
                        gapSize = 0.dp,
                    )
                }

                error != null -> CreditsEmptyMessage("Credits unavailable", error.orEmpty())
                resolved == null || resolved.roles.isEmpty() -> CreditsEmptyMessage(
                    "No credits available",
                    "Songwriter and production credits were not returned for this track.",
                )

                else -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        resolved.roles.forEach { (roleName, contributors) ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(roleName, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    contributors.forEach { person ->
                                        Surface(
                                            color = Color.White.copy(alpha = 0.10f),
                                            shape = RoundedCornerShape(4.dp),
                                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                                        ) {
                                            Text(person, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                                        }
                                    }
                                }
                            }
                        }
                        val sourceText = resolved.source?.takeIf { it.isNotBlank() }
                        if (sourceText != null) {
                            Spacer(Modifier.height(4.dp))
                            Text("Source: $sourceText", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(scrollState),
                        style = desktopScrollbarStyle(palette),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CreditsEmptyMessage(title: String, body: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(body, color = Color.White.copy(alpha = 0.68f), fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 19.sp)
    }
}

@file:OptIn(ExperimentalHorologistApi::class)

package app.myspoti.wear

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.dynamicColorScheme
import com.google.android.horologist.annotations.ExperimentalHorologistApi
import com.google.android.horologist.audio.ui.VolumeUiState
import com.google.android.horologist.images.base.paintable.Paintable
import com.google.android.horologist.images.coil.CoilPaintable
import kotlinx.coroutines.flow.Flow

/**
 * The watch's screens, drawn from plain state (the singletons are read in [WatchApp]): a player
 * page (Horologist's media UI on Wear Material 3) and, a swipe to the left, the library page.
 */

/** What plays, from the extensions ([source] set) or from the account. [atElapsedMs]: [positionMs]'s time on SystemClock.elapsedRealtime. */
internal data class WatchPlaying(
    val name: String,
    val artists: String,
    val playing: Boolean,
    val source: String?,
    val cover: String?,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val atElapsedMs: Long = 0L,
    val buffering: Boolean = false,
)

/** The watch's Material 3 theme: the system's dynamic colours where the watch has them. */
@Composable
internal fun WatchTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = remember(context) { runCatching { dynamicColorScheme(context) }.getOrNull() ?: ColorScheme() }
    MaterialTheme(colorScheme = colors, content = content)
}

/** The volume as the player shows it: its level, the moments the level indicator shows, and its changes. */
@Stable
internal class WatchVolumeUi(
    val state: () -> VolumeUiState,
    val shown: Flow<Unit>?,
    val set: (Int) -> Unit,
    val open: () -> Unit,
)

@Composable
internal fun WatchPager(
    playing: WatchPlaying?,
    error: String?,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    volume: WatchVolumeUi,
    lists: Result<List<WatchList>>?,
    onPlay: (WatchList) -> Unit,
    onRetry: () -> Unit,
    extensionsNote: String,
    onSyncExtensions: () -> Unit,
    initialPage: Int = 0,
    artwork: Paintable? = playing?.cover?.let { remember(it) { CoilPaintable(it) } },
) {
    val pager = rememberPagerState(initialPage = initialPage) { 2 }
    AppScaffold {
        HorizontalPagerScaffold(pagerState = pager) {
            HorizontalPager(state = pager) { page ->
                if (page == 0) {
                    WatchPlayer(playing, error, artwork, onPrevious, onToggle, onNext, volume, active = pager.currentPage == 0)
                } else {
                    WatchLibrary(lists, onPlay, onRetry, extensionsNote, onSyncExtensions)
                }
            }
        }
    }
}

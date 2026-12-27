package app.myspoti.wear

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight

@Composable
internal fun WatchLibrary(
    lists: Result<List<WatchList>>?,
    onPlay: (WatchList) -> Unit,
    onRetry: () -> Unit,
    extensionsNote: String,
    onSyncExtensions: () -> Unit,
) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.wear_library))
                }
            }
            when {
                lists == null -> item {
                    Text(
                        stringResource(R.string.wear_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                lists.isFailure -> {
                    item {
                        Text(
                            stringResource(R.string.wear_no_phone),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        )
                    }
                    item {
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.filledTonalButtonColors(),
                            icon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec),
                        ) { Text(stringResource(R.string.wear_retry)) }
                    }
                }

                else -> items(lists.getOrThrow(), key = { it.uri }) { list ->
                    Button(
                        onClick = { onPlay(list) },
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        icon = { Icon(WatchIcons.QueueMusic, contentDescription = null) },
                        secondaryLabel = list.subtitle.takeIf { it.isNotBlank() }?.let { s ->
                            { Text(s, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                    ) { Text(list.name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            }
            // The phone's extensions, copied to run here (an audio source plays lists with no phone).
            item {
                Button(
                    onClick = onSyncExtensions,
                    colors = ButtonDefaults.filledVariantButtonColors(),
                    icon = { Icon(WatchIcons.Extension, contentDescription = null) },
                    secondaryLabel = { Text(extensionsNote, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(stringResource(R.string.wear_extensions_sync), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

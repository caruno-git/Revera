package com.music.spotui.ui.components

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.myspoti.api.Track
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmQueueRecommendations
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.di.YtmWebPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RecProvider(val key: String, val labelRes: Int) {
    SPOTIFY("spotify", R.string.rec_provider_spotify),
    YTMUSIC("ytmusic", R.string.rec_provider_ytmusic),
    BOTH("both", R.string.rec_provider_both);

    companion object {
        fun of(key: String?): RecProvider = entries.firstOrNull { it.key == key } ?: SPOTIFY
    }
}

object RecProviderPrefs {
    private const val PREF = "rec_provider_prefs"
    private const val KEY_QUEUE = "queue_provider"
    private const val KEY_PLAYLIST = "playlist_provider"

    fun queue(context: Context): RecProvider =
        if (YtmRuntime.chosen) RecProvider.YTMUSIC
        else RecProvider.of(context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_QUEUE, null))

    fun setQueue(context: Context, provider: RecProvider) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_QUEUE, provider.key).apply()
    }

    fun playlist(context: Context): RecProvider =
        if (YtmRuntime.chosen) RecProvider.YTMUSIC
        else RecProvider.of(context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_PLAYLIST, null))

    fun setPlaylist(context: Context, provider: RecProvider) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_PLAYLIST, provider.key).apply()
    }
}

enum class QueueMood(val labelRes: Int, val query: String) {
    SIMILAR(R.string.queue_mood_similar, "similar mix"),
    FAMILIAR(R.string.queue_mood_familiar, "greatest hits essentials"),
    CHILL(R.string.queue_mood_chill, "chill ambient lofi"),
    WORKOUT(R.string.queue_mood_workout, "workout gym energy"),
    FOCUS(R.string.queue_mood_focus, "deep focus instrumental"),
    PARTY(R.string.queue_mood_party, "dance party hits"),
    LATE_NIGHT(R.string.queue_mood_late_night, "late night r&b vibes"),
    DISCOVER(R.string.queue_mood_discover, "indie electronic discovery"),
}

internal object QueueDiscovery {
    fun selectFreshUris(
        candidates: List<String>,
        existingUris: Set<String>,
        limit: Int = 8,
    ): List<String> =
        candidates
            .map { it.trim() }
            .filter { it.startsWith("spotify:track:") && it !in existingUris }
            .distinct()
            .take(limit)

    fun dominantArtists(singers: List<String>, limit: Int = 2): List<String> {
        val counts = LinkedHashMap<String, Int>()
        val display = LinkedHashMap<String, String>()
        for (raw in singers) {
            for (part in raw.split(',')) {
                val clean = part.trim()
                if (clean.isBlank()) continue
                val key = clean.lowercase()
                counts[key] = (counts[key] ?: 0) + 1
                display.putIfAbsent(key, clean)
            }
        }
        return counts.entries
            .sortedByDescending { it.value }
            .take(limit)
            .mapNotNull { display[it.key] }
    }

    fun buildQuery(mood: QueueMood, seedArtists: List<String>): String {
        val primary = seedArtists.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val secondary = seedArtists.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        return when {
            primary != null && (mood == QueueMood.DISCOVER || mood == QueueMood.SIMILAR) ->
                if (secondary != null) "$primary $secondary mix" else "$primary mix"
            primary != null && mood == QueueMood.FAMILIAR -> "$primary essentials"
            else -> mood.query
        }
    }

    fun buildQuery(mood: QueueMood, seedArtist: String?): String =
        buildQuery(mood, listOfNotNull(seedArtist?.trim()?.substringBefore(',')?.takeIf { it.isNotBlank() }))

    fun buildSaveTrackIds(
        currentId: String?,
        queuedIds: List<String>,
        nextUpIds: List<String>,
        includeCurrent: Boolean,
        includeNextUp: Boolean,
    ): List<String> = buildList {
        if (includeCurrent && !currentId.isNullOrBlank()) add(currentId)
        addAll(queuedIds)
        if (includeNextUp) addAll(nextUpIds)
    }.map { it.trim() }.filter { it.isNotBlank() }.distinct()

    private fun collectQueueSingers(q: SongPlayer.EngineQueue, nextUpLimit: Int): List<String> = buildList {
        Graph.currentSongState.singer.value.takeIf { it.isNotBlank() }?.let(::add)
        q.queued.forEach { add(it.song.singer) }
        q.nextUp.take(nextUpLimit).forEach { add(it.song.singer) }
    }

    private suspend fun searchSpotifyTracks(query: String, limit: Int): List<Track> = try {
        withContext(Dispatchers.IO) { MyspotiRuntime.api.search.tracks(query, limit = limit).items }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun searchYtmAsSpotifyTracks(query: String, limit: Int): List<Track> = try {
        withContext(Dispatchers.IO) {
            val ytmTracks: List<Track> = YtmRuntime.account.metadata.tracks(query, limit = limit).items
            ytmTracks.take(8).mapNotNull { yt ->
                val artist = yt.artists.firstOrNull()?.name.orEmpty()
                val q = listOf(yt.name, artist).filter { it.isNotBlank() }.joinToString(" ")
                if (q.isBlank()) null
                else try {
                    MyspotiRuntime.api.search.tracks(q, limit = 1).items.firstOrNull()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    suspend fun recommendTracks(
        query: String,
        provider: RecProvider,
        limit: Int = 20,
    ): List<Track> = coroutineScope {
        if (YtmRuntime.chosen) {
            return@coroutineScope try {
                withContext(Dispatchers.IO) { YtmRuntime.account.metadata.tracks(query, limit = limit).items }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        when (provider) {
            RecProvider.SPOTIFY -> searchSpotifyTracks(query, limit)
            RecProvider.YTMUSIC -> searchYtmAsSpotifyTracks(query, limit).ifEmpty { searchSpotifyTracks(query, limit) }
            RecProvider.BOTH -> {
                val spDef = async { searchSpotifyTracks(query, limit) }
                val ytDef = async { searchYtmAsSpotifyTracks(query, limit) }
                val sp = spDef.await()
                val yt = ytDef.await()
                buildList {
                    val max = maxOf(sp.size, yt.size)
                    for (i in 0 until max) {
                        sp.getOrNull(i)?.let(::add)
                        yt.getOrNull(i)?.let(::add)
                    }
                }.distinctBy { it.uri }
            }
        }
    }

    suspend fun reshapeQueue(
        context: Context,
        mood: QueueMood,
        provider: RecProvider = RecProviderPrefs.queue(context),
    ): Int {
        val q = SongPlayer.engineQueue.value
        val existing = buildSet {
            q.current?.spotifyTrackId?.takeIf { it.isNotBlank() }?.let { add("spotify:track:$it") }
            q.queued.forEach { add(it.uri) }
            q.nextUp.forEach { add(it.uri) }
        }
        val query = buildQuery(mood, dominantArtists(collectQueueSingers(q, nextUpLimit = 15)))
        val tracks = recommendTracks(query, provider, limit = 20)
        if (YtmRuntime.chosen) {
            val seen = existing + q.current?.url.orEmpty().removePrefix("catalog:")
            val fresh = tracks.filter { it.uri.startsWith("ytmusic:track:") && it.uri !in seen }.distinctBy { it.uri }.take(8)
            return withContext(Dispatchers.Main) { YtmWebPlayback.enqueue(fresh.map(Graph.api::songOf), false) }
        }
        val fresh = selectFreshUris(tracks.map { it.uri }, existing, limit = 8)
        if (fresh.isEmpty()) return 0
        return try {
            withContext(Dispatchers.IO) { MyspotiRuntime.api.player.addToQueue(fresh) }
            fresh.size
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0
        }
    }

    suspend fun surpriseMe(
        context: Context,
        provider: RecProvider = RecProviderPrefs.queue(context),
    ): Boolean {
        if (YtmRuntime.chosen) {
            return try {
                val seed = SongPlayer.nowPlaying.value.uri
                val api = YtmQueueRecommendations(YtmRuntime.account.api)
                val all = api.load(seed)
                val filter = all.filters.filterNot { it.selected }.randomOrNull()
                val page = if (filter != null) api.load(seed, filter) else all
                if (SongPlayer.nowPlaying.value.uri != seed) return false
                val songs = page.tracks.filter { it.uri != seed }.shuffled().map(Graph.api::songOf)
                if (songs.isEmpty()) return false
                withContext(Dispatchers.Main) {
                    YtmWebPlayback.start(songs.first().url, songs, contextName = filter?.title.orEmpty())
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { Toast.makeText(context, R.string.ytm_queue_filters_error, Toast.LENGTH_SHORT).show() }
                false
            }
        }
        val mood = QueueMood.entries.random()
        val query = buildQuery(mood, dominantArtists(collectQueueSingers(SongPlayer.engineQueue.value, nextUpLimit = 10)))
        val tracks = recommendTracks(query, provider, limit = 20).shuffled()
        val first = tracks.firstOrNull { it.uri.startsWith("spotify:track:") } ?: return false
        val rest = tracks.drop(1).map { it.uri }.filter { it.startsWith("spotify:track:") }.distinct().take(10)
        val played = try {
            withContext(Dispatchers.IO) {
                MyspotiRuntime.api.player.play(first.uri)
                if (rest.isNotEmpty()) MyspotiRuntime.api.player.addToQueue(rest)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (played) {
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    context.getString(R.string.queue_surprise_started, context.getString(mood.labelRes)),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        return played
    }
}

@Composable
fun RecProviderChipRow(
    selected: RecProvider,
    immersive: Boolean = true,
    onSelect: (RecProvider) -> Unit,
    modifier: Modifier = Modifier,
) = RecProviderChipRowContent(selected, immersive, onSelect, modifier)

@Composable
fun QueueMoodChipStrip(
    activeMood: QueueMood?,
    busy: Boolean,
    immersive: Boolean,
    onSelect: (QueueMood) -> Unit,
    modifier: Modifier = Modifier,
) = QueueMoodChipStripContent(activeMood, busy, immersive, onSelect, modifier)

@Composable
fun SaveQueueDialog(
    initialName: String,
    currentId: String?,
    queuedIds: List<String>,
    nextUpIds: List<String>,
    onDismiss: () -> Unit,
    onSave: (name: String, trackIds: List<String>) -> Unit,
) = SaveQueueDialogContent(initialName, currentId, queuedIds, nextUpIds, onDismiss, onSave)

/** A queue item keeps its account identity when saving the queue as a playlist. */
internal fun queueSaveKey(song: SongsModel): String =
    if (isYtmTrackUrl(song.url)) song.url.removePrefix("catalog:") else song.spotifyTrackId

internal fun saveQueuePlaylist(context: Context, name: String, ids: List<String>) {
    if (YtmRuntime.chosen) {
        MyspotiRuntime.scope.launch {
            val ok = try {
                YtmRuntime.account.actions.createPlaylist(name, ids)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(context, context.getString(if (ok) R.string.save_queue_saved else R.string.save_queue_failed, name), Toast.LENGTH_SHORT).show()
            }
        }
    } else {
        SpotifySync.createPlaylistWithTracks(context, name, ids) { ok ->
            Toast.makeText(context, context.getString(if (ok) R.string.save_queue_saved else R.string.save_queue_failed, name), Toast.LENGTH_SHORT).show()
        }
    }
}

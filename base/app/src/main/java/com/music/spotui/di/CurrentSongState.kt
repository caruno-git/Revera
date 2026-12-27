package com.music.spotui.di

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import com.music.spotui.data.entity.SongsModel

class CurrentSongState {
    private val _title: MutableState<String> = mutableStateOf("")
    val title: State<String> get() = _title

    private val _album: MutableState<String> = mutableStateOf("")
    val album: State<String> get() = _album

    private val _singer: MutableState<String> = mutableStateOf("")
    val singer: State<String> get() = _singer

    private val _coverUri: MutableState<String> = mutableStateOf("")
    val coverUri: State<String> get() = _coverUri

    private val _playingState: MutableState<Boolean> = mutableStateOf(false)
    val playingState: State<Boolean> get() = _playingState

    private val _songIndex: MutableState<Int> = mutableStateOf(0)
    val songIndex: State<Int> get() = _songIndex

    private val _songId: MutableState<Int> = mutableStateOf(0)
    val songId: State<Int> get() = _songId

    // The actual list the user is playing (album tracks, search results, liked
    // songs...). Next/previous operate on THIS, not on a re-derived global feed.
    private val _queue: MutableState<List<SongsModel>> = mutableStateOf(emptyList())
    val queue: State<List<SongsModel>> get() = _queue

    fun updateQueue(queue: List<SongsModel>) {
        // Playback finds the current track by id, and the queue screen keys rows by
        // id, so a track listed twice (e.g. in a playlist) is queued once.
        _queue.value = if (queue.isEmpty()) emptyList() else queue.distinctBy { it.id }
    }

    val shuffle = mutableStateOf(false)
    val repeat = mutableStateOf(false)
    val likeState = mutableStateOf(false)

    /**
     * Starts shuffled playback of a full list (the shuffle button on playlist/album/liked
     * screens): the queue becomes that list and shuffle turns on.
     */
    fun startShuffled(songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        shuffle.value = true
        updateQueue(songs)
        SongPlayer.shufflePlay(songs)
    }

    fun updateRepeatState(newRepeatState: Boolean) {
        repeat.value = newRepeatState
    }

    /** Sync play/pause state back into the UI without touching metadata. */
    fun updatePlayingState(playing: Boolean) {
        _playingState.value = playing
    }

    fun updateLikeState(newLikeState: Boolean) {
        likeState.value = newLikeState
    }

    fun updateSongState(
        coverUri: String,
        title: String,
        singer: String,
        playingState: Boolean,
        songId: Int,
        songIndex: Int,
        album: String,
    ) {
        Snapshot.withMutableSnapshot {
            _coverUri.value = coverUri
            _title.value = title
            _album.value = album
            _singer.value = singer
            _playingState.value = playingState
            _songIndex.value = songIndex
            _songId.value = songId
        }
    }

    internal fun seedStateForTest(
        title: String = _title.value,
        singer: String = _singer.value,
        album: String = _album.value,
        playingState: Boolean = _playingState.value,
        coverUri: String = _coverUri.value,
        songId: Int = _songId.value,
        songIndex: Int = _songIndex.value,
    ) {
        _title.value = title
        _singer.value = singer
        _album.value = album
        _playingState.value = playingState
        _coverUri.value = coverUri
        _songId.value = songId
        _songIndex.value = songIndex
    }
}

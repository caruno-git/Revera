package com.music.spotui.ui.screens

import android.widget.Toast
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The list [pages] (a page flow, or a page's state) once read in full. A long playlist comes in
 * 100-song steps: its first step alone leaves the rest of the list out. A list on storage comes
 * whole at once and is taken as it is. Null: the list could not be read.
 */
internal suspend fun wholeList(pages: Flow<Response<ContextPageModel>>): ContextPageModel? =
    (pages.firstOrNull { it is Response.Error || (it is Response.Success && it.data.complete) } as? Response.Success)?.data

/** How long a song picked in a sorted list waits for the rest of it. */
private const val WHOLE_LIST_WAIT_MS = 15_000L
/** A wait longer than this is told. */
private const val WAIT_TOLD_MS = 700L

/** [p] in full, from the [pages] it is being read by; as far as it came when that takes over [waitMs] or fails. */
internal suspend fun fullerList(p: ContextPageModel, pages: Flow<Response<ContextPageModel>>, waitMs: Long = WHOLE_LIST_WAIT_MS): ContextPageModel {
    if (p.complete) return p
    return withTimeoutOrNull(waitMs) { wholeList(pages) }?.takeIf { it.uri == p.uri } ?: p
}

/** Songs picked in the lists so far, on any page: of two picks waiting for their lists the last one plays. */
internal var listPicks = 0

/** What the user asked for last. Playing from the phone's files does not count as an act of [SongPlayer]. */
private fun lastAsked(): Any = listOf(listPicks, SongPlayer.userActedAt, LocalPlayer.active.value, LocalPlayer.listUri)

/** [fullerList], or null when something else was [asked] for while it was read. */
internal suspend fun fullerListIfStillAsked(p: ContextPageModel, pages: Flow<Response<ContextPageModel>>, asked: () -> Any): ContextPageModel? {
    val before = asked()
    return fullerList(p, pages).takeIf { asked() == before }
}

/**
 * [play]s the list [p] once it is read in full. A list sorted by the user is sent to Spotify as that
 * order: sent while it was still loading, it held the first songs read only, sorted among
 * themselves, and the rest never came.
 */
internal fun withWholeList(p: ContextPageModel, pages: Flow<Response<ContextPageModel>>, play: (ContextPageModel) -> Unit) {
    // Not the page's own scope: leaving the page must not lose the song picked on it.
    MyspotiRuntime.scope.launch(Dispatchers.Main) {
        val told = launch {
            delay(WAIT_TOLD_MS)
            Toast.makeText(Graph.app, R.string.add_collection_reading, Toast.LENGTH_SHORT).show()
        }
        val whole = fullerListIfStillAsked(p, pages, ::lastAsked)
        told.cancel()
        whole?.let(play)
    }
}

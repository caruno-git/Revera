/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import java.util.concurrent.ConcurrentHashMap

/** A single account's home browsing and menu actions, independent of Spotify and the playback engine. */
class YtmHome(private val api: InnerTube) {
    private val commands = ConcurrentHashMap<Uri, YtmHomeParse.Actions>()
    private val filters = ConcurrentHashMap<String, YtmHomeParse.Browse>()
    private val writes = Mutex()
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version

    suspend fun page(filter: String = "", continuation: String? = null, browse: YtmHomeParse.Browse? = null): YtmHomeParse.Page {
        val link = browse ?: if (filter.isBlank()) YtmHomeParse.Browse("FEmusic_home") else
            filters[filter] ?: throw IllegalArgumentException("YouTube Music filter expired; refresh Home")
        val answer = if (continuation == null) api.browse(link.id, link.params) else api.browseMore(continuation)
        return remember(answer)
    }

    fun remember(answer: JsonElement): YtmHomeParse.Page = YtmHomeParse.page(answer).also { page ->
        commands.putAll(page.actions)
        page.chips.forEach { filters[it.browse.key] = it.browse }
    }

    fun cachedActions(uri: Uri): YtmHomeParse.Actions? = commands[uri]

    suspend fun actions(uri: Uri): YtmHomeParse.Actions {
        commands[uri]?.let { return it }
        if (uri.startsWith("ytmusic:track:")) {
            val id = YtmLibrary.idOf(uri, "track")
            val answer = api.next(id)
            val renderer = YtmParse.deepFirst(answer, "playlistPanelVideoRenderer") { it.str("videoId") == id }
            return renderer?.let(YtmHomeParse::actions)?.also { commands[uri] = it } ?: YtmHomeParse.Actions()
        }
        val browse = when {
            uri.startsWith("ytmusic:playlist:") -> "VL" + uri.removePrefix("ytmusic:playlist:")
            uri.startsWith("ytmusic:album:") -> uri.removePrefix("ytmusic:album:")
            uri.startsWith("ytmusic:artist:") -> uri.removePrefix("ytmusic:artist:")
            else -> return YtmHomeParse.Actions()
        }
        val answer = api.browse(browse)
        val header = YtmParse.deepFirst(answer, "musicDetailHeaderRenderer")
            ?: YtmParse.deepFirst(answer, "musicResponsiveHeaderRenderer")
        return header?.let(YtmHomeParse::actions)?.also { commands[uri] = it } ?: YtmHomeParse.Actions()
    }

    enum class Action { PIN, UNPIN, SAVE, UNSAVE, LIKE, UNLIKE, HIDE }

    suspend fun act(uri: Uri, action: Action) = writes.withLock {
        val state = actions(uri)
        val command = when (action) {
            Action.PIN -> state.pin
            Action.UNPIN -> state.unpin
            Action.SAVE -> state.save
            Action.UNSAVE -> state.unsave
            Action.LIKE -> state.like
            Action.UNLIKE -> state.unlike
            Action.HIDE -> state.hide
        } ?: throw IllegalStateException("YouTube Music did not offer this action")
        api.execute(command)
        commands[uri] = when (action) {
            Action.PIN -> state.copy(pinned = true)
            Action.UNPIN -> state.copy(pinned = false)
            Action.SAVE -> state.copy(saved = true)
            Action.UNSAVE -> state.copy(saved = false)
            Action.LIKE -> state.copy(liked = true)
            Action.UNLIKE -> state.copy(liked = false)
            Action.HIDE -> state
        }
        _version.value++
    }

    fun changed() {
        _version.value++
    }

    fun clear() {
        commands.clear()
        filters.clear()
        _version.value++
    }
}

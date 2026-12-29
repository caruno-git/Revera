// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal fun targetTrackFields(uri: String, uid: String?): JsonObject = buildJsonObject {
    putJsonObject("track") {
        put("uri", uri)
        if (!uid.isNullOrBlank()) put("uid", uid)
    }
}

internal fun StateMachine.stateFor(stateIndex: Int, stateId: String): SmState? =
    states.getOrNull(stateIndex)?.takeIf { it.id == stateId }
        ?: states.firstOrNull { it.id == stateId }

internal fun StateMachine?.resolveTransition(ref: StateIndexRef?): Triple<StateIndexRef, SmState, SmTrack>? {
    if (this == null || ref == null) return null
    val st = ref.stateIndex?.let { states.getOrNull(it) } ?: return null
    val tr = tracks.getOrNull(st.track) ?: return null
    return Triple(ref, st, tr)
}

internal fun StateMachine?.nextAfter(state: SmState?, currentTrack: SmTrack? = null): Triple<StateIndexRef, SmState, SmTrack>? {
    val repeatOne = state?.options?.repeatingTrack == true
    val adv = resolveTransition(state?.transitions?.advance)
    if (adv != null && adv.third.contentType != "AD" && (repeatOne || adv.second.trackProvider == "queue" || !isDuplicateRelease(currentTrack, adv.third))) return adv
    val skip = resolveTransition(state?.transitions?.skipNext)
    if (skip != null && skip.third.contentType != "AD" && (repeatOne || skip.second.trackProvider == "queue" || !isDuplicateRelease(currentTrack, skip.third))) return skip
    if (adv != null && adv.third.contentType != "AD") return adv
    if (skip != null && skip.third.contentType != "AD") return skip
    return adv ?: skip
}

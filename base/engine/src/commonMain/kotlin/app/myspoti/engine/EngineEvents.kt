// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

/** What the engine tells its caller (UI, media session, logs). */
sealed class EngineEvent {
    data class Registered(val deviceId: String) : EngineEvent()
    data class TrackLoading(val uri: String, val stateId: String) : EngineEvent()
    data class StateReported(val debugSource: String, val position: Long?) : EngineEvent()
    data class Preloaded(val uri: String) : EngineEvent()
    /** A server-inserted ad is current. The engine fetches and reports nothing for it (ADS.md). */
    data class AdBreak(val uri: String, val durationMs: Long) : EngineEvent()

    /**
     * Another Connect device took playback, the server cleared this device's state, so the player
     * stopped and [NativeEngine.now] is gone. The song and position are carried so the caller can
     * bring it back.
     */
    data class PlaybackTaken(val uri: String?, val positionMs: Long) : EngineEvent()

    /**
     * The state machine has no song after this one. The uri comes with the event: a dealer frame
     * at the end of a context can clear [NativeEngine.now] before the caller handles it, and the
     * song to carry on from must not depend on that race.
     */
    data class ContextEnded(val uri: String, val contextUri: String?) : EngineEvent()
    data class TokenRefreshed(val url: String) : EngineEvent()
    data class Unauthorized(val url: String) : EngineEvent()
    data class RateLimited(val url: String, val retryAfterMs: Long, val attempt: Int) : EngineEvent()
    data class Failure(val message: String) : EngineEvent()
    /** The dealer WebSocket closed: no command reaches this device until it is started again. */
    object Disconnected : EngineEvent()
}

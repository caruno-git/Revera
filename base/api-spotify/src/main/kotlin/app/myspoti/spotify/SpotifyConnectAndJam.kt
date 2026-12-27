package app.myspoti.spotify

import app.myspoti.api.Device
import app.myspoti.api.Devices
import app.myspoti.api.Jam
import app.myspoti.api.JamAvailability
import app.myspoti.api.JamMember
import app.myspoti.api.JamSession
import app.myspoti.api.Uri
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.bridge.service
import app.myspoti.spotify.gql.GqlException
import app.myspoti.spotify.gql.SpotifyHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

class SpotifyDevices(private val bridge: Bridge, private val http: SpotifyHttp? = null) : Devices {
    /** A device id that is this app too (the native engine's, see [AccountAudio.deviceId]); null: none. */
    @Volatile var ownDeviceId: () -> String? = { null }
    @Volatile var staleOwnDeviceIds: () -> Set<String> = { emptySet() }
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    override val devices: StateFlow<List<Device>> = _devices

    override suspend fun refresh() {
        val own = ownDeviceId()
        val stale = staleOwnDeviceIds()
        val generation = bridge.pagesGone
        val response = bridge.service("ConnectDevicesAPI", "getDevices") as? JsonArray
            ?: throw BridgeException("device list unavailable")
        if (generation != bridge.pagesGone) throw BridgeException("device list page changed")
        _devices.value = response.mapNotNull { d ->
            val id = d.str("id") ?: return@mapNotNull null
            Device(
                id = id,
                name = d.str("name") ?: "",
                type = d.str("type") ?: "unknown",
                active = d.bool("isActive") ?: false,
                volume = d.double("volume"),
                local = (d.bool("isLocal") ?: false) || (own != null && id == own) || id in stale,
            )
        }
    }

    override suspend fun transfer(deviceId: String, play: Boolean) {
        bridge.service("ConnectTransferAPI", "transferPlayback", JsonPrimitive(deviceId), json(mapOf("playOnTransfer" to play)))
        runCatching { refresh() }
    }

    override suspend fun pullHere() {
        bridge.service("ConnectTransferAPI", "pullToLocalDevice", json(mapOf<String, Any>()))
        refresh()
    }

    /**
     * The volume of another device, as the Web Player's own slider sets it while that device plays
     * (connect-state `volume`, 0 to 65535), sent from this app's device.
     */
    override suspend fun setVolume(deviceId: String, level: Double): Boolean {
        val http = http ?: return false
        val from = ownDeviceId() ?: _devices.value.firstOrNull { it.local }?.id
            ?: runCatching { refresh(); _devices.value.firstOrNull { it.local }?.id }.getOrNull() ?: return false
        if (from == deviceId) return false
        val v = (level.coerceIn(0.0, 1.0) * 65535).toInt()
        val (code, _) = http.send("PUT", "https://spclient.wg.spotify.com/connect-state/v1/connect/volume/from/$from/to/$deviceId", """{"volume":$v}""")
        return code in 200..299
    }
}

/** Jam goes through the page's SocialConnectAPI. Free accounts get RESTRICTED from Spotify. */
class SpotifyJam(private val bridge: Bridge, private val http: SpotifyHttp) : Jam {
    private companion object {
        const val SOCIAL = "https://spclient.wg.spotify.com/social-connect"
    }

    private val _session = MutableStateFlow<JamSession?>(null)
    override val session: StateFlow<JamSession?> = _session

    override suspend fun availability(): JamAvailability =
        when ((bridge.service("SocialConnectAPI", "getEnabled") as? JsonPrimitive)?.content) {
            "ENABLED", "AVAILABLE" -> JamAvailability.AVAILABLE
            "RESTRICTED", "DISABLED" -> JamAvailability.RESTRICTED
            else -> JamAvailability.UNKNOWN
        }

    private fun parse(s: JsonElement?): JamSession? {
        val id = s.str("session_id") ?: s.str("sessionId") ?: return null
        val ownerId = s.str("session_owner_id") ?: s.str("sessionOwnerId")
        val members = (s.list("session_members").ifEmpty { s.list("sessionMembers") }).map { m ->
            JamMember(
                userUri = "spotify:user:" + (m.str("username") ?: m.str("id") ?: ""),
                name = m.str("display_name") ?: m.str("displayName") ?: m.str("username") ?: "",
                imageUrl = m.str("image_url") ?: m.str("imageUrl") ?: m.str("large_image_url"),
                host = m.bool("is_host") ?: m.bool("isHost")
                    ?: (ownerId != null && (m.str("id") == ownerId || m.str("username") == ownerId)),
            )
        }
        return JamSession(
            id = id,
            joinToken = s.str("join_session_token") ?: s.str("joinSessionToken"),
            inviteLink = null,
            members = members,
            isHost = s.bool("is_session_owner") ?: s.bool("isSessionOwner") ?: false,
            queueOnly = s.bool("queue_only_mode") ?: s.bool("queueOnlyMode") ?: false,
        )
    }

    /** The session this account is in, read from Spotify (404: none). */
    override suspend fun refresh() {
        val (code, body) = http.send("GET", "$SOCIAL/v2/sessions/current")
        val read = if (code in 200..299) parse(runCatching { Json.parseToJsonElement(body) }.getOrNull()) else if (code == 404) null
            else parse(bridge.service("SocialConnectAPI", "fetchCurrentSession"))
        _session.value = read?.copy(listensHere = read.id == listeningIn)
    }

    /** The session this phone joined as a listener (REMOTE), null when it joined to control the host. */
    @Volatile private var listeningIn: String? = null

    override suspend fun start(): JamSession {
        if (availability() == JamAvailability.RESTRICTED) throw UnsupportedOperationException("Jam is restricted on this account")
        val created = parse(bridge.service("SocialConnectAPI", "createSession")) ?: throw GqlException("jam", "no session")
        runCatching { refresh() }
        return _session.value ?: created.copy(isHost = true).also { _session.value = it }
    }

    override suspend fun join(joinToken: String): JamSession {
        val device = localDevice()
        var last = 0 to ""
        for (control in listOf("LISTEN_AND_CONTROL", "CONTROL")) {
            val body = buildJsonObject {
                put("join_token", joinToken)
                put("join_type", "deeplinking")
                put("playback_control", control)
                device?.let { put("local_device_id", it) }
                put("join_attempt_id", UUID.randomUUID().toString())
                put("permission_mode", "FULL")
            }
            last = http.send("POST", "$SOCIAL/v3/sessions/join", body.toString())
            bridge.logger?.invoke("jam: join as $control (device ${device?.take(6) ?: "none"}) -> HTTP ${last.first} ${last.second.take(300)}")
            if (last.first in 200..299) parse(runCatching { Json.parseToJsonElement(last.second) }.getOrNull())?.let { joined ->
                val listening = control == "LISTEN_AND_CONTROL"
                listeningIn = joined.id.takeIf { listening }
                val s = joined.copy(listensHere = listening)
                _session.value = s
                if (!listening) awaitJamDevice()
                return s
            }
        }
        throw GqlException("jam", "join failed: HTTP ${last.first} ${last.second.take(200)}")
    }

    private suspend fun localDevice(): String? = runCatching {
        (bridge.service("ConnectDevicesAPI", "getDevices") as? JsonArray)
            ?.firstOrNull { it.bool("isLocal") == true }?.let { it.str("id") ?: it.str("connectStateId") }
    }.getOrNull()

    private suspend fun awaitJamDevice() {
        val end = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < end) {
            val devices = runCatching { bridge.service("ConnectDevicesAPI", "getDevices") as? JsonArray }.getOrNull()
            if (devices?.any { it.bool("isActive") == true && it.bool("isLocal") != true } == true) return
            delay(400)
        }
    }

    /** Another account takes the page: the Jam known is that of the account that left. */
    internal fun forgetSession() {
        _session.value = null
        listeningIn = null
    }

    /** In a Jam this account joined: its songs are Spotify's (the Jam's), never an extension's. */
    val member: Boolean get() = _session.value?.isHost == false

    override suspend fun leave() {
        _session.value?.let { http.send("POST", "$SOCIAL/v3/sessions/${it.id}/leave") }
        _session.value = null
        listeningIn = null
    }

    override suspend fun end() {
        _session.value?.let { http.send("DELETE", "$SOCIAL/v3/sessions/${it.id}") }
        _session.value = null
    }

    override suspend fun inviteLink(): String? {
        val token = _session.value?.joinToken ?: return null
        val r = runCatching {
            bridge.service("SocialConnectAPI", "getShortInviteLink", JsonPrimitive(token), JsonPrimitive("spotify:socialsession:$token"))
        }.getOrNull()
        return (r as? JsonPrimitive)?.content ?: r.str("shareableUrl") ?: r.str("shareUrl") ?: r.str("url")
            ?: "https://open.spotify.com/socialsession/$token"
    }

    override suspend fun removeMember(userUri: Uri) {
        bridge.service("SocialConnectAPI", "removeSessionMember", JsonPrimitive(spotifyUriId(userUri)))
        refresh()
    }

    override suspend fun setParticipantVolumeControl(on: Boolean) {
        bridge.service("SocialConnectAPI", "setParticipantVolumeControl", JsonPrimitive(on))
    }
}

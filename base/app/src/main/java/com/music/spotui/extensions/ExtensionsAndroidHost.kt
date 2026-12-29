package com.music.spotui.extensions

import android.widget.Toast
import app.myspoti.extensions.Attestation
import app.myspoti.extensions.AuthRequest
import app.myspoti.extensions.BasicHttp
import app.myspoti.extensions.Consent
import app.myspoti.extensions.Host
import app.myspoti.extensions.HttpRequest
import app.myspoti.extensions.HttpResponse
import app.myspoti.extensions.PlayerMedia
import app.myspoti.extensions.RawGrant
import app.myspoti.extensions.RawRequest
import app.myspoti.extensions.SafeNet
import app.myspoti.extensions.SpotifyCall
import app.myspoti.extensions.SpotifyDispatcher
import app.myspoti.extensions.SpotifyRaw
import app.myspoti.extensions.Storage
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.spotify.bridge.MediaManifests
import app.myspoti.spotify.gql.isMutation as isSpotifyGqlMutation
import com.music.spotui.data.DataSaver
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.api.LyricsCodec
import com.music.spotui.di.AccountSync
import com.music.spotui.di.SongPlayer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

/**
 * Android [Host] implementation exposed to extension JS sandboxes (`myspoti.*`).
 */
internal object ExtensionsAndroidHost : Host {
    private val ARBITRATED = setOf(
        "play", "pause", "resume", "seek", "next", "previous",
        "setShuffle", "setRepeat", "skipTo", "setLocalMute",
    )

    // Spotify's own API, not the app's metadata catalog: an extension's spotify.* calls answer with Spotify's items.
    private val dispatcher by lazy {
        SpotifyDispatcher(MyspotiRuntime.spotify, ExtensionsAppRaw, PlayerMedia { MediaManifests.of(it) })
    }

    override fun http(extensionId: String, request: HttpRequest): HttpResponse {
        if (DataSaver.active) throw IllegalStateException("the data saver is on")
        if (BuiltinExtensions.isLyrics(extensionId)) {
            val timeout = if (SafeNet.localAccessAllowed()) maxOf(request.timeout, 15_000) else request.timeout
            val response = BasicHttp.send(
                request.copy(timeout = timeout),
                "Revera (https://revera.caruno.wtf/carunodev/Revera)",
                LyricsApi.http,
            )
            if (response.body.toByteArray().size > 2 * 1024 * 1024) throw IOException("lyrics response exceeds 2 MiB")
            return response
        }
        return BasicHttp.send(request, userAgent(extensionId))
    }

    override val supportsProviderBridge: Boolean = true

    override suspend fun providerHttp(extensionId: String, request: HttpRequest): HttpResponse =
        ProviderExtensions.http(Extensions.ctx, extensionId, request)

    override fun providerSession(extensionId: String): String =
        ProviderExtensions.sessionJson(Extensions.ctx, extensionId)

    override fun providerAction(extensionId: String, op: String, arg: String?): String =
        ProviderExtensions.action(Extensions.ctx, extensionId, op, arg)

    override val supportsLyricsCodecs: Boolean = true

    override fun lyricsCodec(operation: String, input: String): String = LyricsCodec.call(operation, input)

    override fun log(extensionId: String, message: String) = ExtensionsStore.log(extensionId, message)

    override fun storage(extensionId: String): Storage = ExtensionsStore.storeOf(extensionId)

    override fun setting(extensionId: String, key: String): String? = ExtensionsStore.settingsOf(extensionId).get(key)

    override fun metered(): Boolean = DataSaver.metered

    override fun nowPlaying(): String? = ExtensionsEventWatchers.currentTrack()?.toJson()

    // The language picked in the settings, else the app's configuration (phone or Android 13+ per-app).
    override fun locale(): String = ExtensionsStore.language()

    override fun control(extensionId: String, action: String, argument: Long?): Boolean {
        if (!ExtensionsEventWatchers.arbitrate(extensionId, action)) return false
        Extensions.main.post {
            when (action) {
                "play" -> SongPlayer.play(by = "extension")
                "pause" -> SongPlayer.pause(by = "extension")
                "next" -> SongPlayer.next()
                "previous" -> SongPlayer.previous()
                "seek" -> argument?.let(SongPlayer::seekTo)
            }
        }
        return true
    }

    override fun notify(extensionId: String, text: String) {
        val name = Extensions._registry.value.find(extensionId)?.name ?: extensionId
        ExtensionsStore.log(extensionId, "notify: $text")
        Extensions.main.post { Toast.makeText(Extensions.ctx, "$name: $text", Toast.LENGTH_SHORT).show() }
    }

    override suspend fun spotify(extensionId: String, call: SpotifyCall): String {
        if (!MyspotiRuntime.isStarted) throw IllegalStateException("no Spotify account")
        // Playback commands go through the arbiter like myspoti.player's; a dropped one answers null.
        if (call.area == "player" && call.method == "setLocalMute") return setLocalMute(extensionId, call)
        if (call.area == "player" && call.method in ARBITRATED && !ExtensionsEventWatchers.arbitrate(extensionId, call.method)) {
            return "null"
        }
        if (call.area == "devices" && call.method != "list" && !ExtensionsEventWatchers.arbitrate(extensionId, "transfer")) {
            return "null"
        }
        return dispatcher.execute(call)
    }

    /** The host's side of the mute: only while the local player plays, one extension, rate limited, auto-cleared. */
    private suspend fun setLocalMute(extensionId: String, call: SpotifyCall): String {
        val on = (Json.parseToJsonElement(call.argsJson) as? JsonArray)
            ?.firstOrNull()
            ?.let { (it as? JsonPrimitive)?.content } == "true"
        if (!on) {
            if (!Extensions.mirror.disable(extensionId)) return "null"
            return try {
                dispatcher.execute(call)
            } finally {
                ExtensionsEventWatchers.mirrorEndedBy(extensionId)
            }
        }
        // Revera's own listen sync has the page already ("Count extension plays on Spotify"): it wins.
        if (AccountSync.holdsSpotify) {
            val why = "setLocalMute: Revera already plays this song on Spotify (Count extension plays on Spotify)"
            ExtensionsStore.log(extensionId, "refused: $why")
            throw IllegalStateException(why)
        }
        if (!ExtensionsEventWatchers.arbitrate(extensionId, "setLocalMute")) return "null"
        val (playing, uri, dur) = SongPlayer.localSnapshot3()
        Extensions.mirror.enable(extensionId, playing, uri, dur)?.let {
            ExtensionsStore.log(extensionId, "refused: $it")
            throw IllegalStateException(it)
        }
        var succeeded = false
        try {
            val res = dispatcher.execute(call)
            ExtensionsEventWatchers.mirrorStartedBy(extensionId)
            succeeded = true
            return res
        } finally {
            if (!succeeded) Extensions.mirror.disable(extensionId)
        }
    }

    override fun refresh(extensionId: String, surface: String) {
        Extensions.blocksTick.value++
    }

    override fun postToPage(extensionId: String, json: String) {
        ExtensionsHookRouter.postToPage(extensionId, json)
    }

    override fun spotifyMutation(name: String): Boolean = isSpotifyGqlMutation(name)

    override suspend fun confirm(extensionId: String, text: String): Boolean {
        val ok = ExtensionConfirm.ask(extensionId, text)
        val firstLine = text.lineSequence().first()
        ExtensionsStore.log(extensionId, if (ok) "the user allowed: $firstLine" else "the user refused: $firstLine")
        return ok
    }

    override fun rawGrants(extensionId: String): List<RawGrant> =
        Extensions._registry.value.find(extensionId)?.rawGrants.orEmpty()

    override suspend fun confirmWrite(extensionId: String, text: String, offer: RawGrant): Consent {
        val c = ExtensionConfirm.ask(extensionId, text, offer)
        if (c == Consent.ALWAYS) {
            ExtensionsStore.addRawGrant(extensionId, offer)
        } else {
            val verb = if (c == Consent.ONCE) "allowed once" else "refused"
            ExtensionsStore.log(extensionId, "the user $verb: $offer")
        }
        return c
    }

    override fun openAuth(extensionId: String, request: AuthRequest): String =
        ExtensionAuth.open(extensionId, request)

    override fun whenOnline(extensionId: String) = ExtensionsProbe.askOnline(extensionId)

    override fun attestation(): Attestation = ExtensionAttestation
}

/** The raw door: the Web Player's GraphQL, page services and Spotify URLs, as the account. */
internal object ExtensionsAppRaw : SpotifyRaw {
    private val api get() = MyspotiRuntime.spotify

    override suspend fun gql(operation: String, variables: JsonObject): JsonElement =
        api.raw.gql(operation, variables)

    override fun operations(): Set<String> = api.raw.operations

    override suspend fun service(service: String, method: String, args: List<JsonElement>): JsonElement =
        api.raw.service(service, method, *args.toTypedArray())

    override suspend fun get(url: String): JsonElement? = api.raw.get(url)

    override fun isMutation(operation: String): Boolean = isSpotifyGqlMutation(operation)

    override suspend fun request(method: String, url: String, body: ByteArray?, headers: Map<String, String>): JsonElement =
        api.raw.request(method, url, body, headers).let { RawRequest.response(it.status, it.headers, it.body) }
}

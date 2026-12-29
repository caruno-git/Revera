package app.myspoti.host.android

import android.os.SystemClock
import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.AdSchedule
import app.myspoti.spotify.bridge.DeviceRegistration
import app.myspoti.spotify.bridge.MediaManifests
import app.myspoti.spotify.bridge.PageAuth
import app.myspoti.spotify.bridge.PageDevice
import app.myspoti.spotify.report.Refusal402
import okhttp3.Headers
import org.json.JSONObject
import java.io.File

/**
 * Coordinates device registration state, stale-device cleanup, cluster inspection,
 * and track-playback response rewriting for [ControlRelay].
 */
internal class ControlRelayResponseHandler(
    private val cacheDir: File,
    private val debuggable: Boolean,
    private val devices: PlayerDeviceRecord,
    private val onDeviceRegistered: () -> Unit,
) {
    /** This page's playback device id, read from its registration: never logged, only compared. */
    @Volatile private var self: String? = null

    /** The device id the previous start left registered (see [PlayerDeviceRecord]): only compared. */
    @Volatile private var staleOwn: String? = null

    @Volatile private var lastCluster: String? = null

    /**
     * Prepares an outgoing relayed request body: tracks device registrations, triggers goodbye
     * cleanup for any stale device from a prior run, and rewrites the reported device name.
     */
    fun prepareRequestBody(
        url: String,
        method: String,
        headers: Headers,
        body: String?,
        registrationBody: String?,
        deviceName: String,
    ): String? {
        if (debuggable && body != null && url.contains("/connect-state/")) {
            AppLog.d("connect-state body: ${body.take(500)}")
        }
        if (registrationBody != null) {
            runCatching { JSONObject(registrationBody).optJSONObject("device")?.optString("device_id") }
                .getOrNull()?.takeIf { it.isNotEmpty() }?.let { self = it }
            self?.let { mine ->
                if (debuggable) AppLog.d("player device #${ControlRelayDiagnostics.shortHash(mine)}")
                devices.registering(mine)?.let { (old, seq) ->
                    staleOwn = old
                    ControlRelayTransport.sayGoodbye(url, headers, old, seq, debuggable)
                }
            }
            val rewritten = DeviceRegistration.withDeviceName(registrationBody, deviceName)
            if (debuggable && rewritten != registrationBody) AppLog.d("device registered as \"$deviceName\"")
            return rewritten
        }
        if (method != "DELETE") devices.sent(url, body)
        return body
    }

    /**
     * Applies diagnostic logging, auth/device notifications, cluster reporting, and ad-transition
     * rewriting to a relayed response; returns `(headersJson, replyText)` to hand back to the page.
     */
    fun processResponse(
        url: String,
        method: String,
        body: String?,
        registration: Boolean,
        askedMs: Long,
        answer: RelayAnswer,
    ): Pair<String, String> {
        val out = JSONObject()
        answer.headers.forEach { (name, value) -> out.put(name, value) }
        val text = answer.text
        val net = SystemClock.uptimeMillis() - askedMs
        val path = ControlRelayDiagnostics.shortPath(url)
        AppLog.d("relay $method $path -> ${answer.code} in $net ms")
        if (answer.code >= 400) AppLog.d("relay error body: ${text.take(400)}")
        if (answer.code == 401) PageAuth.unauthorized("relay $method $path")
        if (answer.code == 404 && ControlRelayTransport.isCommandUrl(url) && "DEVICE_NOT_FOUND" in text) {
            PageDevice.commandLost()
        }
        if (answer.code in 200..299 && method == "POST" && url.substringBefore('?').endsWith("/track-playback/v1/devices")) {
            onDeviceRegistered()
        }
        if (answer.code == 402 && !(ControlRelayTransport.isCommandUrl(url) || registration)) {
            ControlRelayDiagnostics.logRefusal(answer, body)
        }
        if (registration) {
            ControlRelayDiagnostics.effectiveLicense(text)?.let { AppLog.d("registration: effective_license=$it") }
            Refusal402.registered(answer.code)
            if (answer.code in 200..299) {
                AppLog.d("registration answer: ${ControlRelayDiagnostics.registrationSummary(text)}")
                runCatching { JSONObject(text).optLong("initial_seq_num", 0) }.getOrNull()?.let(devices::answered)
            }
            DiagnosticReport.fact(
                "registration",
                "${answer.code}" + (ControlRelayDiagnostics.effectiveLicense(text)?.let { " effective_license=$it" } ?: ""),
            )
        }
        if (method == "PUT" && url.contains("/connect-state/v1/devices/")) {
            Refusal402.connectStatePut(
                answer.code,
                answer.headers.map { h -> h.first.lowercase() }.distinct().sorted().joinToString(","),
            )
            if (answer.code in 200..299) PageDevice.joined()
        }
        if (method == "DELETE" && answer.code in 200..299 && url.contains("/track-playback/v1/devices/")) {
            devices.deregistered(url)
        }
        if (answer.code in 200..299 && (url.contains("/connect-state/v1/cluster") || (method == "PUT" && url.contains("/connect-state/v1/devices/")))) {
            recordCluster(text)
        }
        if (debuggable && registration) AppLog.d("registration answered: ${text.take(500)}")
        if (debuggable && ControlRelayDiagnostics.hasAdMark(text)) {
            ControlRelayDiagnostics.keepAdSample(cacheDir, method, url, body, text)
        }
        val replyText = if (answer.code in 200..299 && url.contains("/track-playback/")) {
            MediaManifests.record(text)
            val rewritten = AdBlock.withoutAds(text)
            if (rewritten !== text) AppLog.d("adblock: rewrote track-playback state machine to skip ad transition")
            val before = AdSchedule.due.value
            AdSchedule.record(rewritten)
            AdSchedule.due.value?.takeIf { d -> d != before }?.let { d ->
                AppLog.d("ad due after this song (${d.songUri}), then ${d.nextUri ?: "a song not named"}")
            }
            rewritten
        } else {
            text
        }
        return out.toString() to replyText
    }

    private fun recordCluster(text: String) {
        val cluster = ControlRelayDiagnostics.clusterRoot(text) ?: return
        ControlRelayDiagnostics.clusterSummary(cluster, self, staleOwn)?.let { s ->
            if (s != lastCluster) {
                lastCluster = s
                AppLog.d("cluster: $s")
            }
            ControlRelayDiagnostics.clusterBrief(cluster, s, self, staleOwn)?.let(Refusal402::cluster)
            DiagnosticReport.fact("devices", s)
            if (debuggable) runCatching {
                val hashes = cluster.getJSONObject("devices").keys().asSequence()
                    .joinToString(" ") { k -> "#${ControlRelayDiagnostics.shortHash(k)}" }
                AppLog.d("cluster devices: $hashes")
            }
        }
    }
}

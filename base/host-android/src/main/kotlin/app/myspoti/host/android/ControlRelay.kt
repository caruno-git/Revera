package app.myspoti.host.android

import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.SystemClock
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.myspoti.spotify.bridge.DeviceRegistration
import app.myspoti.spotify.bridge.RelayRoute
import app.myspoti.spotify.report.Refusal402
import okhttp3.CompressionInterceptor
import okhttp3.Headers
import org.json.JSONObject
import java.io.File

/**
 * Sends the Web Player's playback control requests (Spotify Connect commands, transfers,
 * device and track-playback state) from the app instead of the WebView.
 *
 * Every WebView request carries "X-Requested-With: <package>", and Spotify silently drops
 * Connect commands carrying it. The page's `fetch` is wrapped at document start so matching
 * requests go through `MyspotiNet.postMessage` ([exposeToPlayer]) and leave via
 * [ControlRelayTransport] without `X-Requested-With` or WebView cookies.
 */
internal class ControlRelay(private val view: WebView, private val fingerprint: Fingerprint) {
    /** The page's player registered its playback device (it started, and takes commands). */
    @Volatile var onDeviceRegistered: (() -> Unit)? = null

    /** The page's player reports a playback state of its own (a track-playback state PUT). */
    @Volatile var onPlaybackReport: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val appContext = view.context.applicationContext
    private val debuggable = view.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** The guarded fallback channel of a WebView without web message listeners (see [PlayerChannel]). */
    internal var channel: PlayerChannel? = null

    /** The identity the page presents (user agent, client hints, accepted languages). */
    @Volatile private var identity: JSONObject? = null
    @Volatile private var commandHeaders: String? = null

    private val fallbackLanguage: String by lazy {
        Fingerprint.acceptLanguage(LocaleList.getDefault().toLanguageTags().split(','))
    }

    private val deviceName: String by lazy { PhoneName.of(view.context) }
    private val devices = PlayerDeviceRecord(File(view.context.filesDir, "spotify/player-device"))
    private val matrix = Relay402Matrix()
    private val responses = ControlRelayResponseHandler(
        cacheDir = view.context.cacheDir,
        debuggable = debuggable,
        devices = devices,
        onDeviceRegistered = { onDeviceRegistered?.invoke() },
    )

    fun install() {
        NetworkReport.logOnce(appContext)
        CronetStack.prepare(view.context)
        channel = view.exposeToPlayer("MyspotiNet", ::onMessage)
        val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (documentStart) WebViewCompat.addDocumentStartJavaScript(view, SCRIPT, setOf("https://open.spotify.com"))
        AppLog.d("control relay installed (document start: $documentStart)")
    }

    /** Fallback for WebViews without document-start scripts; harmless when already installed. */
    fun injectNow() = view.evaluateJavascript(SCRIPT, null)

    /** The page's identity, for the audio proxy: the user agent and language it presents itself. */
    internal fun identityPair(): Pair<String, String>? {
        val page = identity ?: return null
        val userAgent = page.optString("userAgent").takeIf { it.isNotEmpty() } ?: return null
        return userAgent to page.optString("acceptLanguage")
    }

    private fun onMessage(json: String) {
        val m = runCatching { JSONObject(json) }.getOrNull() ?: return
        when (m.optString("type")) {
            "identity" -> {
                identity = m.optJSONObject("value")
                AppLog.d("page identity: ${identity.toString().take(320)}")
                return
            }
            "stale" -> {
                AppLog.d("relay reply #${m.optInt("id")} for a previous page ignored")
                return
            }
            "direct" -> {
                matrix.onDirectMessage(m)
                return
            }
        }
        val id = m.optInt("id", -1).takeIf { it >= 0 } ?: return
        val body = if (m.isNull("body")) null else m.optString("body")
        send(
            id = id,
            doc = m.optString("doc"),
            url = m.optString("url"),
            method = m.optString("method", "GET"),
            given = m.optJSONObject("headers") ?: JSONObject(),
            body = body,
        )
    }

    private fun send(id: Int, doc: String, url: String, method: String, given: JSONObject, body: String?) {
        if (!ControlRelayTransport.isRelayed(url)) {
            reply(id, doc, 0, "{}", "")
            return
        }
        if (method == "PUT" && ControlRelayTransport.isPlaybackReportUrl(url)) onPlaybackReport?.invoke()
        val built = ControlRelayTransport.relayHeaders(given, identity, fingerprint.userAgent, fallbackLanguage, fingerprint.secChUa)
        val registrationBody = body?.takeIf { DeviceRegistration.isDeviceRegistration(method, url) }
        val registration = registrationBody != null
        val sent = responses.prepareRequestBody(url, method, built, body, registrationBody, deviceName)
        val command = ControlRelayTransport.isCommandUrl(url)
        if (command) {
            val names = ControlRelayDiagnostics.headerNames(given)
            if (names != commandHeaders) {
                commandHeaders = names
                AppLog.d("command headers: $names")
            }
        }
        val asked = SystemClock.uptimeMillis()
        val retriable = command || registration
        val routes = ControlRelayTransport.routes
        val tried = ArrayList<RelayRoute>()
        val rows = ArrayList<String>()
        var refusal: RelayAnswer? = null
        val kind = if (command) ControlRelayDiagnostics.commandKind(url, body) else ""

        fun finish(answer: RelayAnswer) {
            if (refusal != null && command) {
                matrix.recordRelayOutcome(rows, page = answer.code == 402, chromiumRoute = routes.chromiumRoute())
            }
            if (command) Refusal402.command(kind, answer.code, retried = refusal != null)
            val (headersJson, replyText) = responses.processResponse(url, method, body, registration, asked, answer)
            reply(id, doc, answer.code, headersJson, replyText)
        }

        fun attempt(route: RelayRoute) {
            tried += route
            val began = SystemClock.uptimeMillis()
            ControlRelayTransport.fetch(appContext, route, url, method, built, sent) { answer, error ->
                val via = if (route == RelayRoute.DEFAULT) "" else " via $route"
                if (command) {
                    Refusal402.attempt(
                        kind,
                        ControlRelayTransport.shortRoute(route),
                        answer?.code,
                        SystemClock.uptimeMillis() - began,
                        answer?.headers.orEmpty(),
                        answer?.text.orEmpty(),
                    )
                }
                rows += "${ControlRelayTransport.routeLabel(route)}=${answer?.code ?: "failed (${error?.take(60)})"}"
                if (answer == null) {
                    AppLog.d("relay $method ${ControlRelayDiagnostics.shortPath(url)} failed$via: $error")
                    val first = refusal
                    when {
                        first != null -> routes.next(tried, null)?.let { attempt(it) } ?: finish(first)
                        route != RelayRoute.DEFAULT && RelayRoute.DEFAULT !in tried -> attempt(RelayRoute.DEFAULT)
                        else -> reply(id, doc, 0, "{}", "")
                    }
                    return@fetch
                }
                val refused = answer.code == 402 || (registration && answer.code == 403)
                if (refused && retriable) {
                    if (refusal == null) {
                        refusal = answer
                        ControlRelayDiagnostics.logRefusal(answer, body)
                        DiagnosticReport.fact("ads", ControlRelayDiagnostics.adsMode())
                    }
                    val next = routes.next(tried, answer.family)
                    if (next != null) {
                        AppLog.d("relay $method ${ControlRelayDiagnostics.shortPath(url)} -> ${answer.code}$via (${answer.family ?: "family unknown"}): sent again via $next")
                        attempt(next)
                        return@fetch
                    }
                }
                if (refusal != null) {
                    if (answer.code in 200..299) {
                        routes.won(route)
                        AppLog.d("relay: $route answered ${answer.code} where ${tried.first()} was refused: kept for this session")
                        DiagnosticReport.fact("relay route", "$route (taken after a refusal on ${tried.first()})")
                        if (command) checkAudio(ControlRelayTransport.shortRoute(route))
                    } else {
                        AppLog.d("relay: refused on every route (${tried.joinToString()})")
                    }
                }
                finish(answer)
            }
        }
        attempt(routes.kept)
    }

    private fun reply(id: Int, doc: String, status: Int, headersJson: String, body: String) {
        val posted = SystemClock.uptimeMillis()
        val script = "window.__mspNetDone && window.__mspNetDone($id, $status, ${JSONObject.quote(headersJson)}, ${JSONObject.quote(body)}, ${JSONObject.quote(doc)})"
        main.post { replyNow(id, script, posted) }
    }

    private fun replyNow(id: Int, script: String, posted: Long) {
        val waited = SystemClock.uptimeMillis() - posted
        if (waited > 30) AppLog.d("relay reply #$id waited $waited ms for the main thread")
        view.evaluateJavascript(script, null)
    }

    private fun checkAudio(route: String) = main.postDelayed({
        view.evaluateJavascript(PLAYING) { r ->
            val started = r == "true"
            AppLog.d("audio after the $route retry: ${if (started) "playing" else "nothing played"} within 10 s")
            Refusal402.audioAfterRetry(route, started)
        }
    }, 10_000)

    companion object {
        fun resetConnections() = ControlRelayTransport.resetConnections()

        fun isRelayed(url: String): Boolean = ControlRelayTransport.isRelayed(url)

        internal fun shortRoute(route: RelayRoute): String = ControlRelayTransport.shortRoute(route)

        internal fun routeLabel(route: RelayRoute): String = ControlRelayTransport.routeLabel(route)

        internal const val ACCEPT_ENCODING = ControlRelayTransport.ACCEPT_ENCODING

        internal val DECODERS: List<CompressionInterceptor.DecompressionAlgorithm>
            get() = ControlRelayTransport.DECODERS

        internal fun relayHeaders(
            given: JSONObject,
            page: JSONObject?,
            userAgent: String,
            language: String,
            secChUa: String,
        ): Headers = ControlRelayTransport.relayHeaders(given, page, userAgent, language, secChUa)

        internal fun commandKind(url: String, body: String?): String =
            ControlRelayDiagnostics.commandKind(url, body)

        internal fun headerNames(given: JSONObject): String =
            ControlRelayDiagnostics.headerNames(given)

        internal fun registrationSummary(text: String): String =
            ControlRelayDiagnostics.registrationSummary(text)

        internal fun clusterSummary(text: String, self: String?, staleOwn: String? = null): String? =
            ControlRelayDiagnostics.clusterSummary(text, self, staleOwn)

        internal fun clusterBrief(text: String, self: String?, staleOwn: String?): String? =
            ControlRelayDiagnostics.clusterBrief(text, self, staleOwn)

        /** Whether one of the page's media elements plays (the same test as the page script's `plays`). */
        private const val PLAYING = "(() => { const m = window.__mspMedia; return !!m && [...m].some(e => !e.paused && !e.ended && e.readyState > 2); })()"

        /** Wraps window.fetch; the same pattern as [ControlRelayTransport.isRelayed]. */
        private val SCRIPT = """
            (() => {
              if (window.__mspNetInstalled || !window.MyspotiNet) return;
              window.__mspNetInstalled = true;
              // The identity this page really presents, read from the browser itself and handed to
              // the host, which echoes it on every relayed request. Written by hand before, the
              // relayed headers contradicted the page's own (a grease brand that read
              // "Not:A-Brand" against the page's "Not?A_Brand", and "en" against its "fr-CH"):
              // a client whose headers disagree with its page is what a server-side gate can spot.
              try {
                const d = navigator.userAgentData || {};
                const langs = (navigator.languages && navigator.languages.length) ? navigator.languages : [navigator.language];
                window.MyspotiNet.postMessage(JSON.stringify({ type: 'identity', value: {
                  userAgent: navigator.userAgent,
                  brands: (d.brands || []).map(b => '"' + b.brand + '";v="' + b.version + '"').join(', '),
                  mobile: d.mobile === true ? '?1' : '?0',
                  platform: d.platform || 'Linux',
                  // Chromium's own shape: the first language plain, then q=0.9, 0.8, ...
                  acceptLanguage: langs.map((l, i) => i === 0 ? l : l + ';q=0.' + Math.max(1, 10 - i)).join(','),
                }}));
              } catch (e) { /* the host keeps its fallback identity */ }
              // The player's media elements, often never added to the document: the bridge
              // silences them while the song is unheard here ("media.quiet"); one started then
              // starts silent.
              // Silent is a tiny volume, never muted: Chromium pauses muted media of a hidden page.
              const media = new Set();
              window.__mspMedia = media;
              // Held silent from its first play while the flag stands: the page raises its own
              // volume again (a new song, its fade-in, a Connect volume), which left the page heard.
              const silence = el => {
                if (el.__mspGuard) return;
                el.__mspGuard = () => { if (window.__mspQuiet && !el.muted && el.volume > 0.001) el.volume = 0.001; };
                el.addEventListener('volumechange', el.__mspGuard);
                el.addEventListener('playing', el.__mspGuard);
              };
              window.__mspSilence = silence;
              const play = HTMLMediaElement.prototype.play;
${EmeAudioSync.SCRIPT}
              const relayed = /^https:\/\/([a-z0-9-]+\.)*spotify\.com\/(connect-state|track-playback)\/v1\//;
              const notRelayed = /^https:\/\/(accounts|challenge|www)\.spotify\.com\//;
              // The play reports (REPORTS on the host side), relayed only once this page's device
              // is registered: until then the page boots exactly as in 2.0.1.
              const reports = /^https:\/\/([a-z0-9-]+\.)*spotify\.com\/melody\/v1\/msg\//;
              const registration = /^https:\/\/([a-z0-9-]+\.)*spotify\.com\/track-playback\/v1\/devices(\?|$)/;
              let registered = false;
              const pending = new Map();
              let seq = 0;
              // This document's own mark on its requests: ids start again at 1 in every page, and an
              // answer relayed for the page before a reload must not resolve the new page's request
              // of the same id.
              const doc = Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
              const original = window.fetch;
              const command = /player\/command|connect\/transfer/;
              // A refused play or transfer (free accounts in some countries): the app tries another way.
              // late: the command was acknowledged but nothing played (see trust): the host judges it
              // more than its usual few seconds after the play.
              // kind: what was refused (a transfer, or the command's endpoint: play, seek_to...). The
              // app stops trying other ways once two kinds were refused: the account is refused everything.
              const kindOf = (url, body) => {
                if (/connect\/transfer/.test(url)) return 'transfer';
                try { const c = JSON.parse(body).command; return (c && c.endpoint) || 'command'; } catch (e) { return 'command'; }
              };
              const tell = (status, url, late, body) => {
                if ((status === 402 || status === 403) && command.test(url) && window.MyspotiHost) {
                  try { window.MyspotiHost.postMessage(JSON.stringify({ type: 'refused', status, late: !!late, kind: kindOf(url, body), path: url.split('?')[0].replace(/^.*\/v1\//, '').replace(/\/from\/.*$/, '') })); } catch (e) { /* host gone */ }
                }
              };
              const note = (value) => { try { window.MyspotiNet.postMessage(JSON.stringify(Object.assign({ type: 'direct' }, value))); } catch (e) { /* host gone */ } };
              // Some free accounts get every relayed command refused (402 COMMAND_FAILED) while the
              // same account plays in apps that send them from the page itself (Spotui): a refused
              // command is sent once more that way, and the page's commands keep going that way if
              // it took. Kept only if something plays within 10 s: a command sent from the page can
              // be acknowledged and never delivered (X-Requested-With, see above).
              const plays = () => [...media].some(m => !m.paused && !m.ended && m.readyState > 2);
              const trust = (url, body) => {
                if (window.__mspDirect) return;
                window.__mspDirect = true;
                setTimeout(() => {
                  const kept = plays();
                  if (!kept) window.__mspDirect = false;
                  note({ kept });
                  // Acknowledged and never delivered: the page showed a song at 0:00 that never
                  // started (reported after 2.0.1: "I can press play, the clock moves, nothing
                  // plays"). Told as a refusal, so the app's fallbacks run and, failing all of
                  // them, the user is told instead of left on a silent player.
                  if (!kept) tell(402, url, true, body);
                }, 10000);
              };
              const direct = (url, init) => original.call(window, url, init).then(r => { tell(r.status, url, false, init && init.body); return r; });
              window.__mspNetDone = (id, status, headers, body, from) => {
                if (from !== doc) {
                  try { window.MyspotiNet.postMessage(JSON.stringify({ type: 'stale', id })); } catch (e) { /* host gone */ }
                  return;
                }
                const p = pending.get(id);
                if (!p) return;
                pending.delete(id);
                if (!status) return p.reject(new TypeError('Failed to fetch'));
                if (status >= 200 && status < 300 && p.method === 'POST' && registration.test(p.url)) registered = true;
                const relayedAnswer = () => {
                  const noBody = status === 204 || status === 205 || status === 304;
                  return new Response(noBody ? null : body, { status, headers: JSON.parse(headers) });
                };
                if (status === 402 && command.test(p.url) && !window.__mspDirect) {
                  original.call(window, p.url, p.init).then(r => {
                    note({ status: r.status });
                    const sentBody = p.init && p.init.body;
                    if (r.ok) trust(p.url, sentBody); else tell(r.status, p.url, false, sentBody);
                    p.resolve(r);
                  }, () => { tell(status, p.url, false, p.init && p.init.body); p.resolve(relayedAnswer()); });
                  return;
                }
                tell(status, p.url, false, p.init && p.init.body);
                p.resolve(relayedAnswer());
              };
              window.fetch = function (input, init) {
                const url = typeof input === 'string' ? input : (input instanceof URL ? input.href : null);
                const body = init && init.body;
                const report = registered && !!url && reports.test(url) && typeof body === 'string' &&
                  ((init && init.method) || 'GET').toUpperCase() === 'POST';
                if (!url || !(relayed.test(url) || report) || notRelayed.test(url) || (body != null && typeof body !== 'string')) return original.apply(this, arguments);
                if (window.__mspDirect && command.test(url)) return direct(url, init);
                const headers = {};
                new Headers((init && init.headers) || {}).forEach((v, k) => { headers[k] = v; });
                const method = ((init && init.method) || 'GET').toUpperCase();
                return new Promise((resolve, reject) => {
                  const id = ++seq;
                  pending.set(id, { resolve, reject, url, init, method });
                  window.MyspotiNet.postMessage(JSON.stringify({ id, doc, url, method, headers, body: body == null ? null : body }));
                });
              };
            })();
        """.trimIndent()
    }
}

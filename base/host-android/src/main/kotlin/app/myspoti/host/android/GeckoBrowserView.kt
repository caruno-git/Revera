package app.myspoti.host.android

import android.content.Context
import android.widget.FrameLayout
import app.myspoti.engine.android.GeckoRuntimeHolder
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError

/** Visible browser with its own session, no privileged message delegate and no raw cookie access. */
class GeckoBrowserView(
    context: Context,
    private val scopeId: String,
    private val onCallback: (String) -> Boolean = { false },
    private val onLocation: (String) -> Unit = {},
    private val onFailure: () -> Unit = {},
) : FrameLayout(context) {
    private val runtime = GeckoRuntimeHolder.runtime(context)
    private val gecko = GeckoView(context)
    private val session = GeckoSession(GeckoSessionSettings.Builder().contextId(scopeId).usePrivateMode(false).build())
    private var disposed = false
    private var completed = false
    private var back = false
    private fun finishIfCallback(url: String): Boolean {
        if (disposed || completed) return true
        val handled = try { onCallback(url) } catch (e: Exception) {
            AppLog.d("gecko: auxiliary callback failed")
            fail()
            return true
        }
        if (disposed || completed) return true
        if (!handled) return false
        completed = true
        return true
    }
    private fun notifyFailure() {
        runCatching { onFailure() }.onFailure { AppLog.d("gecko: auxiliary failure callback failed") }
    }
    private fun fail() {
        if (disposed || completed) return
        completed = true
        dispose()
        notifyFailure()
    }
    private fun loadChecked(url: String) {
        if (disposed || completed) return
        try { session.loadUri(url) } catch (e: Exception) {
            AppLog.d("gecko: auxiliary navigation failed")
            fail()
        }
    }
    init {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { if (!disposed) back = canGoBack }
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                val url = request.uri
                if (finishIfCallback(url) || !GeckoScopePolicy.webUrl(url)) return GeckoResult.fromValue(AllowOrDeny.DENY)
                if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                    // Keep the new destination in this same isolated session. No external intent or popup profile.
                    post { loadChecked(url) }
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }
            override fun onLocationChange(session: GeckoSession, url: String?, perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                val address = url ?: return
                if (!finishIfCallback(address) && GeckoScopePolicy.webUrl(address)) {
                    try { onLocation(address) } catch (e: Exception) {
                        AppLog.d("gecko: auxiliary location callback failed")
                        fail()
                    }
                }
            }
            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                if (!disposed) GeckoRuntimeHolder.diagnostic("error", "auxiliary load error code=${error.code}")
                if (uri == null || !finishIfCallback(uri)) fail()
                return null
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = rendererTerminated(session, "crash")
            override fun onKill(session: GeckoSession) = rendererTerminated(session, "os_kill")
        }
        GeckoBrowserScopes.requireActive(scopeId)
        GeckoBrowserScopes.register(scopeId, this)
        try {
            session.open(runtime)
            gecko.setSession(session)
            addView(gecko, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        } catch (e: Exception) {
            dispose()
            throw e
        }
    }
    private fun rendererTerminated(dead: GeckoSession, reason: String) {
        if (disposed || dead !== session) return
        GeckoRuntimeHolder.diagnostic("error", "auxiliary renderer terminated reason=$reason")
        val notify = !completed
        completed = true
        // Release the dead view and unregister before notifying the owner. Never replay auth URLs.
        dispose()
        if (notify) notifyFailure()
    }
    fun load(url: String) {
        if (!disposed) GeckoRuntimeHolder.diagnostic("detail", "auxiliary load requested")
        if (disposed || completed) return
        if (finishIfCallback(url)) return
        if (!GeckoScopePolicy.webUrl(url)) { fail(); return }
        loadChecked(url)
    }
    fun goBackIfPossible(): Boolean {
        if (disposed || completed || !back) return false
        return try { session.goBack(); true } catch (e: Exception) {
            AppLog.d("gecko: auxiliary back navigation failed")
            fail()
            false
        }
    }
    internal fun retire() {
        if (disposed) return
        val notify = !completed
        dispose()
        if (notify) notifyFailure()
    }
    fun dispose() {
        if (disposed) return
        disposed = true
        GeckoBrowserScopes.unregister(scopeId, this)
        runCatching { gecko.releaseSession() }.onFailure { AppLog.d("gecko: auxiliary view release failed") }
        runCatching { if (session.isOpen) session.close() }.onFailure { AppLog.d("gecko: auxiliary session close failed") }
    }
}

package app.myspoti.host.android

import android.content.Context
import android.os.Looper
import app.myspoti.engine.android.GeckoRuntimeHolder
import java.util.UUID

/** Main-thread registry of persistent storage scopes. Rotation fences a retired scope even though
 * Gecko's clearDataForSessionContext is asynchronous and has no completion result. */
object GeckoBrowserScopes {
    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("gecko_browser_scopes", Context.MODE_PRIVATE)
    fun contextId(context: Context, namespace: String, owner: String): String {
        checkMain()
        val key = GeckoScopePolicy.key(namespace, owner)
        val prefs = prefs(context)
        return prefs.getString(key, null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString(key, it).commit()) { "Unable to save browser storage scope" }
        }
    }
    private val retiring = mutableSetOf<String>()
    private val cleanupRequested = mutableSetOf<String>()
    private val auxiliary = mutableMapOf<String, MutableSet<GeckoBrowserView>>()
    internal fun requireActive(id: String) { checkMain(); check(id !in retiring) { "Browser storage scope retired" } }
    internal fun register(id: String, view: GeckoBrowserView) { requireActive(id); auxiliary.getOrPut(id) { mutableSetOf() }.add(view) }
    internal fun unregister(id: String, view: GeckoBrowserView) { checkMain(); auxiliary[id]?.let { it.remove(view); if (it.isEmpty()) auxiliary.remove(id) } }
    fun closeAuxiliary(id: String) {
        checkMain()
        auxiliary.remove(id)?.toList()?.forEach { view ->
            runCatching { view.retire() }.onFailure { AppLog.d("gecko: auxiliary retirement callback failed") }
        }
    }
    /** Caller closes the player for this scope first. Never clear other accounts' data. */
    fun retire(context: Context, namespace: String, owner: String) {
        checkMain()
        val prefs = prefs(context)
        val key = GeckoScopePolicy.key(namespace, owner)
        val old = prefs.getString(key, null) ?: return
        // Retire before clearing: even a failed or delayed deletion cannot restore an old sign-in.
        check(prefs.edit().remove(key).putBoolean("retired-$old", true).commit()) { "Unable to retire browser storage scope" }
        retiring.add(old)
        closeAuxiliary(old)
        retryRetired(context)
    }
    fun retryRetired(context: Context) {
        checkMain()
        val prefs = prefs(context)
        // API returns void; keep tombstones and retry on startup. Never claim deletion was confirmed.
        for (key in prefs.all.keys.filter { it.startsWith("retired-") }) {
            val id = key.removePrefix("retired-")
            retiring.add(id)
            if (id in cleanupRequested) continue
            runCatching { GeckoRuntimeHolder.runtime(context).storageController.clearDataForSessionContext(id) }
                .onSuccess { cleanupRequested.add(id) }
                .onFailure { AppLog.d("gecko: retired storage cleanup request failed") }
        }
    }
}

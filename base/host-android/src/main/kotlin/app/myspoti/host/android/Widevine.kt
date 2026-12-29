package app.myspoti.host.android

import android.media.MediaDrm
import android.os.Build
import java.util.UUID

/** Widevine version reported by MediaDrm (15.0/16.0 saw 403 licence refusals; 16.1+/18.0 did not). */
object Widevine {
    private val WIDEVINE_UUID = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")
    internal fun <T> withDrm(block: (MediaDrm) -> T): T {
        val drm = MediaDrm(WIDEVINE_UUID)
        return try { block(drm) } finally {
            if (Build.VERSION.SDK_INT >= 28) drm.close() else @Suppress("DEPRECATION") drm.release()
        }
    }

    /** "15.0.0", "18.0.0@343213000", or null when MediaDrm does not answer. Read once. */
    val version: String? by lazy { runCatching { withDrm { it.getPropertyString("version") } }.getOrNull() }

    /** True for a version below 16.1, the ones seen refused; false when it cannot be read. */
    fun tooOld(version: String?): Boolean {
        val m = Regex("""^(\d+)\.(\d+)""").find(version ?: return false) ?: return false
        return m.groupValues[1].toInt().let { it < 16 || (it == 16 && m.groupValues[2].toInt() < 1) }
    }
}

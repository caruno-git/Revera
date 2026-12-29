package app.myspoti.host.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches, decodes, downsamples, and caches album artwork for [PlaybackService]
 * (media session metadata and foreground notification).
 */
internal class PlaybackCoverLoader(
    private val context: Context,
    private val scope: CoroutineScope,
    private val http: () -> OkHttpClient,
) {
    private var lastCoverUrl: String? = null
    private var cover: Bitmap? = null
    private var coverJob: Job? = null

    /**
     * Cached recent covers. Bitmaps are never recycled by hand because the session,
     * notification, and this cache may all reference the same instance.
     */
    private val covers = object : LruCache<String, Bitmap>(COVER_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    val currentCover: Bitmap? get() = cover
    val currentCoverUrl: String? get() = lastCoverUrl

    /** Drops [cover] if Android recycled it out from under us; returns true if cleared. */
    fun clearIfRecycled(): Boolean {
        if (cover?.isRecycled != true) return false
        cover = null
        lastCoverUrl = null
        return true
    }

    /** Ensures [url] is loaded or currently loading, retrying previously failed artwork on state changes. */
    fun ensureLoaded(url: String?, onLoaded: () -> Unit) {
        clearIfRecycled()
        if (url != lastCoverUrl || (cover == null && !url.isNullOrBlank() && coverJob?.isActive != true)) {
            loadCover(url, onLoaded)
        }
    }

    fun loadCover(url: String?, onLoaded: () -> Unit) {
        coverJob?.cancel()
        lastCoverUrl = url
        cover = url?.let { covers.get(it) }?.takeIf { !it.isRecycled }
        if (url.isNullOrBlank() || cover != null) return
        coverJob = scope.launch {
            // Defer heavy 640x640 cover decode + MediaSession/Notification Binder IPC past the
            // initial AAudio / Widevine startup window so WebView's main thread does not stall.
            delay(350)
            var attempt = 0
            while (true) {
                val bitmap = withContext(Dispatchers.IO) { fetchCover(url) }
                if (bitmap != null) {
                    covers.put(url, bitmap)
                    if (url == lastCoverUrl) {
                        cover = bitmap
                        onLoaded()
                        AppLog.d("cover $url -> ${bitmap.width}x${bitmap.height}")
                    }
                    return@launch
                }
                delay(COVER_RETRY_MS.getOrNull(attempt++) ?: break)
            }
            Log.w("Myspoti", "cover not loaded: $url")
        }
    }

    fun cancel() {
        coverJob?.cancel()
    }

    private fun fetchCover(url: String): Bitmap? {
        val resolved = when {
            url.startsWith("spotify:image:") -> "https://i.scdn.co/image/" + url.removePrefix("spotify:image:")
            url.startsWith("spotify:mosaic:") -> "https://mosaic.scdn.co/640/" + url.removePrefix("spotify:mosaic:").split(':').joinToString("")
            else -> url
        }
        val candidates = listOfNotNull(
            Covers.large(resolved).takeIf { it != resolved },
            resolved,
        ).distinct()
        for (candidate in candidates) {
            val bytes = runCatching {
                if (candidate.startsWith("http")) {
                    http().newCall(Request.Builder().url(candidate).build()).execute().use { r ->
                        if (r.isSuccessful) r.body.bytes()
                        else null.also { Log.w("Myspoti", "cover http ${r.code} $candidate") }
                    }
                } else {
                    context.contentResolver.openInputStream(Uri.parse(candidate))?.use { it.readBytes() }
                }
            }.onFailure { Log.w("Myspoti", "cover $candidate: $it") }.getOrNull() ?: continue
            decode(bytes)?.let { return it }
        }
        return null
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= COVER_MAX_PX) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= COVER_MAX_PX) return bitmap
        val scale = COVER_MAX_PX.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        ).also { if (it !== bitmap) bitmap.recycle() }
    }

    companion object {
        private const val COVER_MAX_PX = 640
        private const val COVER_CACHE_BYTES = 8 * 1024 * 1024
        private val COVER_RETRY_MS = longArrayOf(2_000L, 6_000L, 15_000L)
    }
}

package com.music.spotui.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Fetches, decodes, and caches downscaled album artwork for [NowPlayingWidget].
 * Stores the URL and [Bitmap] together in one immutable reference to avoid torn reads.
 */
internal object NowPlayingWidgetCover {
    private const val TAG = "NowPlayingWidget"
    private const val COVER_SIZE = 160
    private const val MAX_COVER_BYTES = 8 * 1024 * 1024

    private data class CachedCover(val url: String, val bitmap: Bitmap)

    @Volatile private var cached: CachedCover? = null
    private val http by lazy { OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build() }

    fun cachedUrl(): String? = cached?.url

    fun bitmapFor(url: String?): Bitmap? = cached?.takeIf { it.url == url }?.bitmap

    fun put(url: String, bitmap: Bitmap) {
        cached = CachedCover(url, bitmap)
    }

    fun clear() {
        cached = null
    }

    fun fetch(url: String): Bitmap? = try {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val body = r.body
            if (body.contentLength() > MAX_COVER_BYTES) return@use null
            val bytes = readBounded(body.byteStream()) ?: return@use null
            decodeScaledCover(bytes)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d(TAG, "cover fetch failed: ${e.message}")
        null
    }

    private fun readBounded(stream: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            total += read
            if (total > MAX_COVER_BYTES) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun decodeScaledCover(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / (sample * 2) >= COVER_SIZE && h / (sample * 2) >= COVER_SIZE) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        if (decoded.width == COVER_SIZE && decoded.height == COVER_SIZE) return decoded
        val scaled = Bitmap.createScaledBitmap(decoded, COVER_SIZE, COVER_SIZE, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }
}

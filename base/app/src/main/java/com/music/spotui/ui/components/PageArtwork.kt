package com.music.spotui.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import app.myspoti.extensions.Artwork
import app.myspoti.extensions.ExtensionMediaHttp
import app.myspoti.extensions.SurfaceGuard
import com.music.spotui.extensions.Extensions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Resources are keyed by identity and installed-provider state; a disabled extension stops drawing at once. */
@Composable
fun rememberPageArtwork(slot: String, uri: String, name: String, artist: String = "", originalUrl: String? = null): File? {
    val registry by Extensions.registry.collectAsState()
    val providers by Extensions.artworkProviders.collectAsState()
    val tick by Extensions.blocksTick.collectAsState()
    val guard by SurfaceGuard.app.state.collectAsState()
    val context = LocalContext.current.applicationContext
    return key(slot, uri, name, artist, originalUrl, registry, providers.artwork, providers.ready, tick, guard) {
        val file by produceState<File?>(null) {
            if (guard.isEmpty() && uri.isNotBlank()) {
                val input = Artwork.request(slot, uri, name, artist, originalUrl)
                Extensions.artwork(input)?.let { url -> value = loadArtwork(context, url) }
            }
        }
        file
    }
}

private val artworkCacheLock = Mutex()

/** Download through the extension media transport, including DNS and redirect checks, with bounded storage. */
private suspend fun loadArtwork(context: Context, url: String): File? = withContext(Dispatchers.IO) {
    artworkCacheLock.withLock {
        val dir = File(context.cacheDir, "page-artwork").apply { mkdirs() }
        val key = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        val target = File(dir, key)
        if (target.isFile && System.currentTimeMillis() - target.lastModified() < 7L * 24 * 60 * 60 * 1000) return@withLock target
        val temp = runCatching { File.createTempFile("download-", ".tmp", dir) }.getOrNull() ?: return@withLock null
        try {
            ExtensionMediaHttp().open(url).use { opened ->
                check(opened.response.isSuccessful)
                val body = opened.response.body
                require(body.contentLength() <= 8 * 1024 * 1024)
                body.byteStream().use { input -> temp.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 8 * 1024 * 1024)
                        output.write(buffer, 0, count)
                    }
                } }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.path, bounds)
            require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192 && bounds.outWidth.toLong() * bounds.outHeight <= 32_000_000)
            // Bound this cache to 32 MiB. It is separate from downloaded music.
            var bytes = dir.listFiles()?.filter { it != temp && it != target }?.sumOf { it.length() } ?: 0L
            for (old in dir.listFiles().orEmpty().filter { it != temp && it != target }.sortedBy { it.lastModified() }) {
                if (bytes + temp.length() <= 32L * 1024 * 1024) break
                val size = old.length()
                if (old.delete()) bytes -= size
            }
            check(temp.renameTo(target))
            target
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally { temp.delete() }
    }
}

/** A logo replaces just the large heading. Loading and decode failures leave its text readable. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun PageArtworkTitle(logo: File?, name: String, modifier: Modifier = Modifier, fallback: @Composable () -> Unit) {
    if (logo == null) fallback()
    else GlideImage(
        model = logo, contentDescription = name, contentScale = ContentScale.Fit,
        modifier = modifier.fillMaxWidth().heightIn(min = 40.dp, max = 96.dp),
        loading = placeholder { fallback() }, failure = placeholder { fallback() },
    )
}

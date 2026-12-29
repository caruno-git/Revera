package com.music.spotui.di

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.myspoti.engine.BuildConfig
import com.bumptech.glide.Glide
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Cover art for Android Auto, which only shows local (`content://`) artwork: serves an
 * image from Spotify's image CDN through Glide's disk cache. Other hosts are refused.
 */
class ArtworkProvider : ContentProvider() {
    companion object {
        private val AUTHORITY = BuildConfig.APPLICATION_ID + ".artwork"
        private val allowedHosts = setOf(
            "i.scdn.co",
            "mosaic.scdn.co",
            "image-cdn-ak.spotifycdn.com",
            "image-cdn-fa.spotifycdn.com",
            "thisis-images.spotifycdn.com",
            "seeded-session-images.scdn.co",
            "pickasso.spotifycdn.com",
        )

        /** A downloaded song's cover: its file (the car is offline), else the CDN image. */
        fun uriForDownloaded(t: OfflineTrack): Uri? {
            if (t.cover.isNotBlank() && File(OfflineStore.coverDir, t.cover).isFile) {
                return Uri.Builder().scheme("content").authority(AUTHORITY)
                    .appendPath("cover").appendQueryParameter("f", t.cover).build()
            }
            return uriFor(t.coverUrl)
        }

        private fun resolveUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            return when {
                url.startsWith("spotify:image:") -> "https://i.scdn.co/image/" + url.removePrefix("spotify:image:")
                url.startsWith("spotify:mosaic:") -> "https://mosaic.scdn.co/640/" + url.removePrefix("spotify:mosaic:").split(':').joinToString("")
                else -> url
            }
        }

        fun uriFor(url: String?): Uri? {
            val resolved = resolveUrl(url) ?: return null
            if (!allowed(resolved)) return null
            return Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath("img").appendQueryParameter("u", resolved).build()
        }

        /**
         * Only https URLs on Spotify's CDN hosts: a `file:` URL whose authority happens to be
         * an allowed host (`file://i.scdn.co/data/data/...`) must never reach Glide,
         * which would open the local path and hand this app's private files to any caller
         * (the provider is exported, for Android Auto).
         */
        private fun allowed(url: String): Boolean {
            val u = Uri.parse(url)
            val host = u.host?.lowercase(Locale.ROOT) ?: return false
            return u.scheme == "https" && (
                host in allowedHosts ||
                    host == "scdn.co" || host.endsWith(".scdn.co") ||
                    host == "spotifycdn.com" || host.endsWith(".spotifycdn.com")
                )
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        // A downloaded song's cover: only a file that a download of the store names, never a path.
        uri.getQueryParameter("f")?.let { name ->
            if (name.isBlank()) return null
            val file = OfflineStore.tracks.values.firstOrNull { it.cover == name }
                ?.let(OfflineStore::coverFile)?.takeIf { it.isFile } ?: return null
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val url = uri.getQueryParameter("u") ?: return null
        if (!allowed(url)) return null
        val ctx = context ?: return null
        val online = OfflineStore.isOnline(ctx)
        val file = runCatching {
            val req = Glide.with(ctx).asFile().load(url)
                .let { if (online) it else it.onlyRetrieveFromCache(true) }
            req.submit().get(if (online) 4L else 1L, TimeUnit.SECONDS)
        }.getOrNull() ?: return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "image/jpeg"
    override fun onCreate(): Boolean = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0
}

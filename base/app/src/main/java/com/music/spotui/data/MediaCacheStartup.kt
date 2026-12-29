package com.music.spotui.data

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object MediaCacheStartup {
    var clearPreviousSession: Boolean = false
        private set

    fun prepareSession(context: Context) {
        clearPreviousSession = context.getSharedPreferences(AppStorage.PREFS, Context.MODE_PRIVATE)
            .getBoolean(AppStorage.KEY_CLEAR_MEDIA_ON_NEW_SESSION, false)
    }

    fun open(context: Context, clearPreviousSession: Boolean, limit: Long): SimpleCache =
        SimpleCache(File(context.cacheDir, "media"), LeastRecentlyUsedCacheEvictor(limit), StandaloneDatabaseProvider(context)).also { cache ->
            if (clearPreviousSession) {
                try { cache.keys.toList().forEach(cache::removeResource) }
                catch (error: Exception) {
                    cache.release()
                    throw error
                }
            }
        }
}

package com.music.spotui.data.preferences

/*
 * Download preferences: availability and quality.
 */

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// The stored file keeps its first name: renaming it would reset everyone's settings.
private const val PREF = "LosslessPref"
private const val KEY_HI_RES = "hires_24bit"
private const val KEY_ENABLED = "enabled"
private const val KEY_SMALL = "small_aac"
private const val KEY_ASK = "ask_each_time"
private const val KEY_ASK_SOURCE = "ask_download_source"
private const val KEY_PUBLIC = "public_music"
private const val KEY_CUSTOM_TREE_URI = "custom_download_tree_uri"

/**
 * Hi-res downloads (24-bit when the source has it: bigger files, ~3× a CD-quality FLAC).
 * Default off: CD quality is asked for.
 */
fun isHiRes(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_HI_RES, false)

fun setHiRes(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_HI_RES), on).apply()

/** Downloads on. Off: no downloads at all, "Downloaded" becomes Local Files only. */
fun isDownloadsEnabled(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_ENABLED, true)

fun setDownloadsEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_ENABLED), on).apply()

/** Downloads kept small: the checked FLAC re-encoded to AAC on the phone. */
fun isSmallDownloads(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_SMALL, false)

fun setSmallDownloads(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_SMALL), on).apply()

/** The quality is asked at each download (once for a whole list). */
fun isAskDownloadQuality(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_ASK, false)

fun setAskDownloadQuality(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_ASK), on).apply()

/** The download source is asked before downloading a single track when multiple sources are enabled. */
fun isAskDownloadSource(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_ASK_SOURCE, false)

fun setAskDownloadSource(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_ASK_SOURCE), on).apply()

/**
 * Downloads saved as plain files in the phone's Download folder (Download/Orpheon), visible in the
 * file manager and playable by other apps — instead of encrypted in the app's private storage.
 * Default off: private, encrypted. Takes effect only with Android's "All files access" granted;
 * without it the store falls back to private (see OfflineStore.songAudioDir).
 */
fun isPublicDownloads(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_PUBLIC, false)

fun setPublicDownloads(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_PUBLIC), on).apply()

/** User-picked SAF tree URI (internal storage or SD card) for plain downloads; null = default location. */
fun getCustomDownloadTreeUri(context: Context): String? =
    ProfilePrefs.getString(prefs(context), KEY_CUSTOM_TREE_URI, null)?.takeIf { it.isNotBlank() }

fun setCustomDownloadTreeUri(context: Context, treeUri: String?) {
    val edit = prefs(context).edit()
    if (treeUri.isNullOrBlank()) edit.remove(ProfilePrefs.key(KEY_CUSTOM_TREE_URI))
    else edit.putString(ProfilePrefs.key(KEY_CUSTOM_TREE_URI), treeUri)
    edit.apply()
}

/** Compose-observable state for the user-selected SAF download folder URI. */
object DownloadFolderPref {
    var treeUri by androidx.compose.runtime.mutableStateOf(
        runCatching { getCustomDownloadTreeUri(com.music.spotui.di.Graph.app) }.getOrNull()
    )
        private set

    fun refresh(context: Context) {
        treeUri = getCustomDownloadTreeUri(context)
    }

    fun set(context: Context, uri: String) {
        setCustomDownloadTreeUri(context, uri)
        treeUri = uri
        com.music.spotui.data.offline.OfflineStore.refreshPublicMode(context)
        com.music.spotui.data.local.MediaLibrary.refresh(context, immediate = true)
    }

    fun clear(context: Context) {
        setCustomDownloadTreeUri(context, null)
        treeUri = null
        com.music.spotui.data.offline.OfflineStore.refreshPublicMode(context)
        com.music.spotui.data.local.MediaLibrary.refresh(context, immediate = true)
    }
}

private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

/** Prefer permits a visible fallback. Require never stores audio below the selected FLAC level. */
enum class DownloadQualityMode { PREFER, REQUIRE }

fun getDownloadQualityMode(context: Context): DownloadQualityMode =
    ProfilePrefs.getString(prefs(context), "quality_mode", null)?.let { raw ->
        DownloadQualityMode.entries.firstOrNull { it.name == raw }
    } ?: DownloadQualityMode.REQUIRE

fun setDownloadQualityMode(context: Context, mode: DownloadQualityMode) =
    prefs(context).edit().putString(ProfilePrefs.key("quality_mode"), mode.name).apply()

@androidx.compose.runtime.Composable
fun rememberPublicDownloadToggle(context: Context): (Boolean) -> Unit {
    val store = com.music.spotui.data.offline.OfflineStore
    fun update(enabled: Boolean) {
        setPublicDownloads(context, enabled)
        store.refreshPublicMode(context)
    }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> update(granted) }
    return { enabled ->
        if (enabled && android.os.Build.VERSION.SDK_INT <= 28 && !store.canWritePublic(context)) {
            permission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            update(enabled)
            if (enabled && android.os.Build.VERSION.SDK_INT >= 30 && !store.canWritePublic(context)) {
                context.startActivity(android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.fromParts("package", context.packageName, null)
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

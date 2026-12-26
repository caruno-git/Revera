package com.music.spotui.ui.screens

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore.Audio.Media
import app.myspoti.engine.R
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalItem
import com.music.spotui.data.preferences.Look
import com.music.spotui.di.Graph
import com.music.spotui.ui.immersive.pages.ImmersiveLocalFilesScreen
import com.music.spotui.ui.look.LocalLook
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalAlbumScreenTest {
    // v2: what is read on IO comes back on the main thread, as in the app. The older rule went on from
    // the IO thread while the page was still being drawn, and now and then left it half updated.
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var indexedAlbumId = 0L

    @Before fun installLocalAlbum() {
        val app = RuntimeEnvironment.getApplication()
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        shadowOf(app).grantPermissions(LocalMusic.permission)
        ShadowContentResolver.registerProviderInternal("media", object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "audio/mpeg"
            override fun insert(uri: Uri, values: ContentValues?) = null
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

            override fun query(
                uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
            ): MatrixCursor? {
                val columns = projection?.map { it }?.toTypedArray() ?: return null
                return MatrixCursor(columns).apply {
                    addRow(columns.map { column ->
                        when (column) {
                            Media._ID -> 42L
                            Media.ALBUM_ID -> indexedAlbumId
                            Media.TITLE -> "First home recording"
                            Media.ALBUM -> "Live / West & East"
                            Media.ARTIST, Media.ALBUM_ARTIST -> "Local Artist"
                            Media.RELATIVE_PATH -> "Music/"
                            Media.DURATION -> 60_000L
                            Media.YEAR -> 2007
                            Media.TRACK -> 1
                            else -> 0
                        }
                    })
                }
            }
        })
    }

    @Test fun classicOpensTheAlbumAndReturnsToTheAlbumList() = openAlbum(Look.CLASSIC)
    @Test fun immersiveOpensTheAlbumAndReturnsToTheAlbumList() = openAlbum(Look.IMMERSIVE)

    @Test fun savedPlaylistEntryResolvesToTheIndexedAlbum() = runBlocking {
        indexedAlbumId = 17L
        val app = RuntimeEnvironment.getApplication()
        val indexed = LocalMusic.tracks(app, refresh = true).single()
        val fromPlaylist = LocalItem.of(indexed).toTrack()

        assertNotEquals(localAlbumRoute(indexed), localAlbumRoute(fromPlaylist))
        val destination = CompletableDeferred<String>()
        openNowPlayingAlbum(PlayerViewModel(), indexed.artist, this, fromPlaylist) { destination.complete(it) }
        assertEquals(localAlbumRoute(indexed), withTimeout(5_000) { destination.await() })
    }

    private fun openAlbum(look: Look, fromSong: Boolean = false) {
        lateinit var nav: NavHostController
        val detail = "${Routes.LocalAlbum.route}/{key}"
        val immersive = look == Look.IMMERSIVE
        rule.setContent {
            nav = rememberNavController()
            CompositionLocalProvider(LocalLook provides look) {
                MaterialTheme {
                    NavHost(nav, startDestination = Routes.LocalFiles.route) {
                        composable(Routes.LocalFiles.route) {
                            if (immersive) ImmersiveLocalFilesScreen(nav) else LocalFilesScreen(nav)
                        }
                        composable(detail) { entry ->
                            LocalAlbumScreen(nav, entry.arguments?.getString("key").orEmpty(), immersive)
                        }
                    }
                }
            }
        }
        val album = hasText("Live / West & East") and hasClickAction()
        rule.waitUntil(15_000) { rule.onAllNodes(album).fetchSemanticsNodes().isNotEmpty() }
        if (fromSong) rule.onNode(hasText(rule.activity.getString(R.string.local_files_view_songs)) and hasClickAction()).performClick()
        val link = if (fromSong) hasText("First home recording") and hasClickAction() else album
        rule.waitUntil(15_000) { rule.onAllNodes(link).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(link).performClick()
        rule.waitUntil(15_000) { rule.onAllNodesWithText("2007", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.runOnIdle { assertEquals(detail, nav.currentDestination?.route) }
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("First home recording"))
        rule.onNodeWithText("First home recording").assertIsDisplayed()
        rule.runOnIdle { nav.popBackStack() }
        rule.waitUntil(15_000) { rule.onAllNodes(link).fetchSemanticsNodes().isNotEmpty() }
        rule.runOnIdle { assertEquals(Routes.LocalFiles.route, nav.currentDestination?.route) }
    }
}

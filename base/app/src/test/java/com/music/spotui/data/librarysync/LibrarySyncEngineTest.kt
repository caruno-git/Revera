package com.music.spotui.data.librarysync

import android.app.Application
import androidx.room.Room
import app.myspoti.api.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LibrarySyncEngineTest {
    private lateinit var db: SyncDatabase
    private lateinit var source: Fake
    private lateinit var target: Fake
    private var time = 10_000L
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SyncDatabase::class.java).build()
        source = Fake("spotify"); target = Fake("ytmusic")
    }
    @After fun close() { db.close() }
    private fun engine() = LibrarySyncEngine(db, { if (it == "spotify") source else target }, { time }, { time += it })
    private fun job(snapshot: Boolean = true, likes: Boolean = true) = SyncJob(source = "spotify", target = "ytmusic",
        sourceAccount = "spotify:account", targetAccount = "ytmusic:account", snapshotDone = snapshot, likes = likes)
    private fun song(id: String, name: String = id) = Track("spotify:track:$id", name, 180_000,
        listOf(ArtistRef("", "Artist")), AlbumRef("spotify:album:a", "Album"))
    private suspend fun seed(playlist: Boolean = false) {
        db.sync().save(job(likes = !playlist))
        val songs = listOf(song("a"), song("b"))
        db.sync().saveTracks(songs.mapIndexed { i, t -> SourceTrack(t.uri, t.name, t.name, "Artist", t.album!!.uri, "Album", 180_000, false, likedOrder = -i.toLong()) })
        db.sync().saveMappings(songs.map { TrackMapping(it.uri, it.uri.replace("spotify", "ytmusic"), "EXACT_ALBUM", "RESOLVED") })
        if (playlist) {
            db.sync().savePlaylists(listOf(SourcePlaylist("spotify:playlist:p", "My list", complete = true, creationTitle = "Unique backup")))
            // Deliberate duplicate: two occurrences of A must survive interrupted appends.
            val rows = listOf("a", "a", "b").mapIndexed { i, id -> SyncPlaylistItem("spotify:playlist:p", i.toLong(), "spotify:track:$id") }
            db.sync().saveItems(rows)
            db.sync().saveOperations(rows.map { SyncOperation("p:${it.position}", "APPEND", it.sourceTrackId, it.playlistId, it.position) })
        } else db.sync().saveOperations(songs.mapIndexed { i, t -> SyncOperation("like:${t.uri}", "LIKE", t.uri, position = -i.toLong()) })
    }

    @Test fun `ordered mode snapshots every page before the first like and skips absent songs`() = runBlocking {
        db.sync().save(job(snapshot = false))
        source.pages = listOf(listOf(song("new"), song("missing")), listOf(song("old")))
        target.candidates = listOf("new", "old").map { SyncCandidate("ytmusic:track:$it", it, "Artist", 180_000, "ytmusic:album:a", "Album", false, true) }
        target.onLike = { assertTrue(source.pagesRead >= 2) }
        engine().run()
        assertEquals(listOf("ytmusic:track:old", "ytmusic:track:new"), target.likesSent)
        assertEquals("NOT_FOUND", db.sync().mappings().single { it.sourceTrackId.endsWith("missing") }.status)
        assertTrue(db.sync().job()!!.finished)
    }

    @Test fun `lost like response is reconciled without a second mutation`() = runBlocking {
        seed(); target.loseLike = true
        engine().run()
        assertEquals(1, target.likesSent.size)
        time += LibrarySyncEngine.DAY
        engine().run()
        assertEquals(2, target.likesSent.size)
        assertEquals(2, target.likesSent.distinct().size)
        assertTrue(db.sync().job()!!.finished)
    }

    @Test fun `lost append response preserves repeated tracks and avoids duplicates after restart`() = runBlocking {
        seed(playlist = true); target.loseAppend = true
        engine().run()
        assertEquals(listOf("ytmusic:track:a"), target.remote)
        time += LibrarySyncEngine.DAY
        engine().run()
        assertEquals(listOf("ytmusic:track:a", "ytmusic:track:a", "ytmusic:track:b"), target.remote)
        assertEquals(3, target.appends)
        assertEquals("My list", target.lists.single().name)
        assertTrue(db.sync().job()!!.finished)
    }

    @Test fun `lost create response binds the recoverable playlist instead of creating another`() = runBlocking {
        seed(playlist = true); target.loseCreate = true
        engine().run(); assertEquals(1, target.creates)
        time += LibrarySyncEngine.DAY
        engine().run()
        assertEquals(1, target.creates)
        assertTrue(db.sync().job()!!.finished)
    }

    @Test fun `write budget is persisted and stops before sending`() = runBlocking {
        seed()
        db.sync().saveBudget(SyncBudget("ytmusic|ytmusic:account", time, 200))
        engine().run()
        assertTrue(target.likesSent.isEmpty())
        assertEquals("DAILY_LIMIT", db.sync().job()!!.message)
    }

    @Test fun `account switch pauses without applying to another account`() = runBlocking {
        seed(); target.identity = "other"
        engine().run()
        assertTrue(target.likesSent.isEmpty())
        assertEquals("ACCOUNT_CHANGED", db.sync().job()!!.message)
        assertTrue(db.sync().job()!!.paused)
    }

    @Test fun `complete snapshot can transfer after losing the source session`() = runBlocking {
        seed(); source.identityUnavailable = true
        engine().run()
        assertTrue(db.sync().job()!!.finished)
    }

    @Test fun `manual target modifications pause the backup rather than appending blindly`() = runBlocking {
        seed(playlist = true)
        target.remote += "ytmusic:track:unrelated"
        engine().run()
        assertEquals(0, target.appends)
        assertEquals("TARGET_CHANGED", db.sync().job()!!.message)
    }

    @Test fun `export import restores pending operations but keeps local quota and pauses`() = runBlocking {
        seed()
        db.sync().saveBudget(SyncBudget("ytmusic|ytmusic:account", time, 190))
        val text = SyncArchive.export(db)
        assertFalse(text.contains("Authorization")); assertFalse(text.contains("Cookie"))
        SyncArchive.import(db, text)
        assertTrue(db.sync().job()!!.paused)
        assertEquals(2, db.sync().operations().size)
        assertTrue(db.sync().budget("ytmusic|ytmusic:account")!!.used >= 200)
    }

    @Test fun `subsequent snapshots append only new playlist occurrences and keep intentional duplicates`() = runBlocking {
        db.sync().save(job(snapshot = false, likes = false))
        db.sync().savePlaylists(listOf(SourcePlaylist("spotify:playlist:p", "My list", creationTitle = "Unique backup")))
        source.pages = listOf(listOf(song("a"), song("a")))
        target.candidates = listOf("a", "b").map { SyncCandidate("ytmusic:track:$it", it, "Artist", 180_000, "ytmusic:album:a", "Album", false, true) }
        engine().run()
        assertEquals(listOf("ytmusic:track:a", "ytmusic:track:a"), target.remote)
        LibrarySyncEngine.refresh(db, time)
        source.pages = listOf(listOf(song("a"), song("b"), song("a"), song("a")))
        engine().run()
        // Additive refresh preserves existing reserve order; new occurrences append in source order.
        assertEquals(listOf("ytmusic:track:a", "ytmusic:track:a", "ytmusic:track:b", "ytmusic:track:a"), target.remote)
        assertEquals(1, target.creates)
        assertTrue(db.sync().job()!!.finished)
    }

    @Test fun `completed backup reuses mappings and adds only new likes on rescan`() = runBlocking {
        db.sync().save(job(snapshot = false))
        source.pages = listOf(listOf(song("a")))
        target.candidates = listOf("a", "b").map { SyncCandidate("ytmusic:track:$it", it, "Artist", 180_000, "ytmusic:album:a", "Album", false, true) }
        engine().run()
        LibrarySyncEngine.refresh(db, time)
        source.pages = listOf(listOf(song("b"), song("a")))
        engine().run()
        assertEquals(listOf("ytmusic:track:a", "ytmusic:track:b"), target.likesSent)
    }

    private class Fake(override val id: String) : SyncProvider {
        var identity = "$id:account"
        var identityUnavailable = false
        var pages = emptyList<List<Track>>()
        var pagesRead = 0
        var candidates = emptyList<SyncCandidate>()
        val likesSent = mutableListOf<String>()
        val liked = mutableSetOf<String>()
        var onLike: () -> Unit = {}
        var loseLike = false
        var loseAppend = false
        var loseCreate = false
        var appends = 0
        var creates = 0
        val remote = mutableListOf<String>()
        val lists = mutableListOf<Playlist>()
        override suspend fun accountId(): String { check(!identityUnavailable); return identity }
        override suspend fun playlists() = lists.toList()
        override suspend fun page(playlist: String?, cursor: String?): SyncSlice {
            pagesRead++
            val i = cursor?.toInt() ?: 0
            return SyncSlice(pages.getOrElse(i) { emptyList() }, (i + 1).takeIf { it < pages.size }?.toString())
        }
        override suspend fun searchAlbums(query: String) = listOf(Album("$id:album:a", "Album", listOf(ArtistRef("", "Artist")), emptyList(), "album", null, 2))
        override suspend fun albumTracks(id: String) = candidates
        override suspend fun searchSongs(query: String) = candidates
        override suspend fun liked(id: String) = id in liked
        override suspend fun like(id: String) {
            onLike(); likesSent += id; liked += id
            if (loseLike) { loseLike = false; error("Lost response") }
        }
        override suspend fun createPlaylist(title: String): String {
            creates++
            val uri = "$id:playlist:backup"
            lists += Playlist(uri, title, null, null, emptyList(), 0, editable = true)
            if (loseCreate) { loseCreate = false; error("Lost response") }
            return uri
        }
        override suspend fun renamePlaylist(id: String, title: String) { lists[0] = lists[0].copy(name = title) }
        override suspend fun append(playlist: String, track: String) {
            appends++; remote += track
            if (loseAppend) { loseAppend = false; error("Lost response") }
        }
        override suspend fun allTracks(playlist: String) = remote.toList()
    }
}

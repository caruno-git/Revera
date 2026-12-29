/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/** One explicitly selected source/target pair. No credentials enter this database. */
@Serializable
@Entity(tableName = "sync_jobs")
data class SyncJob(
    @PrimaryKey val id: Int = 1,
    val source: String, val target: String, val sourceAccount: String, val targetAccount: String,
    val likes: Boolean = true, val fast: Boolean = false, val wifiCharging: Boolean = true,
    val paused: Boolean = false, val snapshotDone: Boolean = false,
    val likesCursor: String? = null, val likesDone: Boolean = false, val likesRead: Long = 0,
    val cooldownUntil: Long = 0, val message: String = "", val finished: Boolean = false,
    val likesHead: String? = null, val orderBase: Long = 0,
    val nextScanAt: Long = 0,
)

@Serializable
@Entity(tableName = "source_tracks")
data class SourceTrack(
    @PrimaryKey val sourceId: String, val title: String, val normalizedTitle: String,
    val artist: String, val albumId: String?, val albumTitle: String?, val durationMs: Long,
    val isExplicit: Boolean?, val isrc: String? = null,
    /** Negative newest-first index: ascending means oldest first, even without service timestamps. */
    val likedOrder: Long? = null,
)

@Serializable
@Entity(tableName = "source_playlists")
data class SourcePlaylist(
    @PrimaryKey val sourceId: String, val title: String,
    val cursor: String? = null, val read: Long = 0, val complete: Boolean = false,
    val targetId: String? = null,
    /** Unique recoverable title used only until a newly created playlist has been bound. */
    val creationTitle: String,
    val head: String? = null,
    val scanCountsJson: String = "{}",
)

@Serializable
@Entity(
    tableName = "playlist_items",
    primaryKeys = ["playlistId", "position"],
    indices = [Index(value = ["playlistId"], name = "index_playlist_items_playlistId")],
)
data class SyncPlaylistItem(val playlistId: String, val position: Long, val sourceTrackId: String, val sourceRowKey: String = "")

@Serializable
@Entity(
    tableName = "track_mappings",
    indices = [Index(value = ["status"], name = "index_track_mappings_status")],
)
data class TrackMapping(
    @PrimaryKey val sourceTrackId: String, val targetTrackId: String? = null,
    val matchQuality: String = "NONE", val status: String = "PENDING_RESOLVE",
)

@Serializable
@Entity(tableName = "album_cache")
data class AlbumCache(@PrimaryKey val sourceAlbumKey: String, val candidatesJson: String)

@Serializable
@Entity(
    tableName = "sync_operations",
    indices = [
        Index(value = ["playlistId", "kind", "status"], name = "index_sync_operations_playlistId_kind_status"),
        Index(value = ["kind", "status"], name = "index_sync_operations_kind_status"),
    ],
)
data class SyncOperation(
    @PrimaryKey val key: String, val kind: String, val sourceTrackId: String = "",
    val playlistId: String = "", val position: Long = 0,
    val status: String = "PENDING", val attempts: Int = 0,
)

/** Separate from portable progress: importing a backup must never reset a local write budget. */
@Entity(tableName = "sync_budgets")
data class SyncBudget(@PrimaryKey val account: String, val windowStart: Long, val used: Int, val nextWriteAt: Long = 0)

@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_jobs WHERE id = 1") suspend fun job(): SyncJob?
    @Query("SELECT * FROM sync_jobs WHERE id = 1") fun observeJob(): Flow<SyncJob?>
    @Upsert suspend fun save(job: SyncJob)
    @Query("SELECT * FROM source_tracks") suspend fun tracks(): List<SourceTrack>
    @Query("SELECT * FROM source_tracks WHERE sourceId = :id") suspend fun track(id: String): SourceTrack?
    @Query("SELECT * FROM source_tracks WHERE sourceId IN (:ids)") suspend fun tracksByIds(ids: List<String>): List<SourceTrack>
    @Query("""
        SELECT t.* FROM source_tracks t
        INNER JOIN track_mappings m ON m.sourceTrackId = t.sourceId
        WHERE m.status = 'PENDING_RESOLVE'
        ORDER BY CASE WHEN t.likedOrder IS NULL THEN 1 ELSE 0 END, t.likedOrder ASC, t.sourceId ASC
        LIMIT :limit
    """)
    suspend fun pendingTracks(limit: Int = 40): List<SourceTrack>
    @Upsert suspend fun saveTracks(rows: List<SourceTrack>)
    @Query("SELECT * FROM source_playlists ORDER BY sourceId") suspend fun playlists(): List<SourcePlaylist>
    @Query("SELECT * FROM source_playlists WHERE complete = 0 ORDER BY sourceId LIMIT 1") suspend fun firstIncompletePlaylist(): SourcePlaylist?
    @Query("SELECT * FROM source_playlists WHERE complete = 1 ORDER BY sourceId") suspend fun completePlaylists(): List<SourcePlaylist>
    @Upsert suspend fun savePlaylists(rows: List<SourcePlaylist>)
    @Query("SELECT * FROM playlist_items ORDER BY playlistId, position") suspend fun items(): List<SyncPlaylistItem>
    @Query("SELECT * FROM playlist_items WHERE playlistId = :playlistId ORDER BY position") suspend fun playlistItems(playlistId: String): List<SyncPlaylistItem>
    @Upsert suspend fun saveItems(rows: List<SyncPlaylistItem>)
    @Query("SELECT * FROM track_mappings") suspend fun mappings(): List<TrackMapping>
    @Query("SELECT * FROM track_mappings WHERE sourceTrackId IN (:ids)") suspend fun mappingsByIds(ids: List<String>): List<TrackMapping>
    @Query("SELECT sourceTrackId FROM track_mappings WHERE sourceTrackId IN (:ids)") suspend fun existingMappingIds(ids: List<String>): List<String>
    @Query("SELECT EXISTS(SELECT 1 FROM track_mappings WHERE status = 'PENDING_RESOLVE')") suspend fun hasUnresolvedMappings(): Boolean
    @Upsert suspend fun saveMappings(rows: List<TrackMapping>)
    @Query("SELECT * FROM album_cache") suspend fun albums(): List<AlbumCache>
    @Query("SELECT * FROM album_cache WHERE sourceAlbumKey = :key LIMIT 1") suspend fun albumByKey(key: String): AlbumCache?
    @Upsert suspend fun saveAlbums(rows: List<AlbumCache>)
    @Query("SELECT * FROM sync_operations ORDER BY position, key") suspend fun operations(): List<SyncOperation>
    @Query("SELECT * FROM sync_operations WHERE key = :key LIMIT 1") suspend fun operation(key: String): SyncOperation?
    @Query("SELECT key FROM sync_operations WHERE key IN (:keys)") suspend fun existingOperationKeys(keys: List<String>): List<String>
    @Query("SELECT * FROM sync_operations WHERE kind = 'LIKE' AND status NOT IN ('APPLIED', 'SKIPPED') ORDER BY position, key") suspend fun pendingLikeOperations(): List<SyncOperation>
    @Query("SELECT * FROM sync_operations WHERE kind = 'LIKE' AND status NOT IN ('APPLIED', 'SKIPPED') ORDER BY key") suspend fun pendingLikeOperationsFast(): List<SyncOperation>
    @Query("SELECT * FROM sync_operations WHERE playlistId = :playlistId AND kind = 'APPEND' ORDER BY position, key") suspend fun playlistAppendOperations(playlistId: String): List<SyncOperation>
    @Query("SELECT EXISTS(SELECT 1 FROM sync_operations WHERE status NOT IN ('APPLIED', 'SKIPPED'))") suspend fun hasRemainingOps(): Boolean
    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM source_playlists p
            WHERE p.targetId IS NULL
               OR NOT EXISTS(
                   SELECT 1 FROM sync_operations o
                   WHERE o.key = ('rename:' || p.sourceId) AND o.status = 'APPLIED'
               )
        )
    """)
    suspend fun hasUnfinishedPlaylists(): Boolean
    @Upsert suspend fun saveOperations(rows: List<SyncOperation>)
    @Query("SELECT * FROM sync_budgets WHERE account = :account") suspend fun budget(account: String): SyncBudget?
    @Upsert suspend fun saveBudget(row: SyncBudget)
    @Query("DELETE FROM sync_jobs") suspend fun clearJobs()
    @Query("DELETE FROM source_tracks") suspend fun clearTracks()
    @Query("DELETE FROM source_playlists") suspend fun clearPlaylists()
    @Query("DELETE FROM playlist_items") suspend fun clearItems()
    @Query("DELETE FROM track_mappings") suspend fun clearMappings()
    @Query("DELETE FROM album_cache") suspend fun clearAlbums()
    @Query("DELETE FROM sync_operations") suspend fun clearOperations()
    @Query("DELETE FROM playlist_items WHERE playlistId = :id") suspend fun clearPlaylistItems(id: String)
    @Query("DELETE FROM sync_operations WHERE playlistId = :id AND kind = 'APPEND'") suspend fun clearPlaylistAppends(id: String)
}

@Database(entities = [SyncJob::class, SourceTrack::class, SourcePlaylist::class, SyncPlaylistItem::class,
    TrackMapping::class, AlbumCache::class, SyncOperation::class, SyncBudget::class], version = 2, exportSchema = false)
abstract class SyncDatabase : RoomDatabase() {
    abstract fun sync(): SyncDao
    companion object {
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_items_playlistId` ON `playlist_items` (`playlistId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_mappings_status` ON `track_mappings` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_operations_playlistId_kind_status` ON `sync_operations` (`playlistId`, `kind`, `status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_operations_kind_status` ON `sync_operations` (`kind`, `status`)")
            }
        }

        fun open(context: android.content.Context): SyncDatabase =
            Room.databaseBuilder(context.applicationContext, SyncDatabase::class.java, "library-sync.db")
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}

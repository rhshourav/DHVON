// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** Videos longer than this are "long": they resume where you left off and keep up to three resume points. Shorter ones always start at 0:00. */
const val LONG_VIDEO_THRESHOLD_MS = 6L * 60L * 1000L

/** Resume points closer together than this share one slot, so pausing several times in the same minute updates a point instead of flooding. */
const val CHECKPOINT_BUCKET_MS = 20_000L

/** Resume position + recently-played history. One row per media URI. */
@Entity(tableName = "playback_state")
data class PlaybackStateEntity(
    @PrimaryKey val uri: String,
    val title: String,
    val isVideo: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
) {
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

@Entity(tableName = "favorites")
data class FavoriteEntity(@PrimaryKey val uri: String, val addedAt: Long)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "playlist_items",
    foreignKeys = [ForeignKey(
        entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("playlistId")],
)
data class PlaylistItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val uri: String,
    val title: String,
    val artist: String,
    val isVideo: Boolean,
    val durationMs: Long,
    val sortOrder: Int,
)

@Entity(tableName = "folder_history")
data class FolderHistoryEntity(@PrimaryKey val path: String, val openedAt: Long)

/** Which file was playing last in a given folder (physical folder path, or a pseudo-folder like "@videos"). */
@Entity(tableName = "folder_last_played")
data class FolderLastPlayedEntity(@PrimaryKey val folderPath: String, val uri: String, val title: String, val updatedAt: Long)

/**
 * Every media URI the scanner has ever seen. [isNew] is true from the scan that first discovered the file until it is first played;
 * the very first scan of a fresh install records the existing library with isNew = false so nothing floods with NEW badges.
 */
@Entity(tableName = "known_media")
data class KnownMediaEntity(@PrimaryKey val uri: String, val firstSeenAt: Long, val isNew: Boolean)

/** One of the last three spots a long video was left at (see LONG_VIDEO_THRESHOLD_MS). [bucketSec] is positionMs / CHECKPOINT_BUCKET_MS — a slot number, not seconds. */
@Entity(tableName = "video_checkpoints", primaryKeys = ["uri", "bucketSec"])
data class VideoCheckpointEntity(
    val uri: String,
    val bucketSec: Long,
    val positionMs: Long,
    val savedAt: Long,
)

data class PlaylistSummary(val id: Long, val name: String, val itemCount: Int)

@Dao
interface PlaybackDao {
    @Upsert suspend fun upsert(entity: PlaybackStateEntity)
    @Query("SELECT * FROM playback_state WHERE uri = :uri") suspend fun get(uri: String): PlaybackStateEntity?
    @Query("SELECT * FROM playback_state ORDER BY updatedAt DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<PlaybackStateEntity>>
    // Same rule as smart resume: only long videos resume, so only they are offered as "Continue watching".
    @Query("SELECT * FROM playback_state WHERE isVideo = 1 AND positionMs > 5000 AND durationMs > $LONG_VIDEO_THRESHOLD_MS AND positionMs <= durationMs - 10000 ORDER BY updatedAt DESC LIMIT :limit")
    fun continueWatching(limit: Int): Flow<List<PlaybackStateEntity>>
    @Query("DELETE FROM playback_state WHERE uri IN (:uris)") suspend fun delete(uris: List<String>)
    @Query("DELETE FROM playback_state") suspend fun clear()
}

@Dao
interface FavoriteDao {
    @Query("SELECT uri FROM favorites ORDER BY addedAt DESC") fun all(): Flow<List<String>>
    @Query("SELECT COUNT(*) FROM favorites WHERE uri = :uri") suspend fun exists(uri: String): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun add(e: FavoriteEntity)
    @Query("DELETE FROM favorites WHERE uri = :uri") suspend fun remove(uri: String)
}

@Dao
interface PlaylistDao {
    @Query("SELECT p.id AS id, p.name AS name, (SELECT COUNT(*) FROM playlist_items i WHERE i.playlistId = p.id) AS itemCount FROM playlists p ORDER BY p.createdAt DESC")
    fun summaries(): Flow<List<PlaylistSummary>>
    @Query("SELECT * FROM playlists WHERE id = :id") fun playlist(id: Long): Flow<PlaylistEntity?>
    @Query("SELECT * FROM playlist_items WHERE playlistId = :id ORDER BY sortOrder ASC") fun items(id: Long): Flow<List<PlaylistItemEntity>>
    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM playlist_items WHERE playlistId = :id") suspend fun maxOrder(id: Long): Int
    @Insert suspend fun insert(p: PlaylistEntity): Long
    @Insert suspend fun insertItems(items: List<PlaylistItemEntity>)
    @Update suspend fun updateItems(items: List<PlaylistItemEntity>)
    @Query("UPDATE playlists SET name = :name WHERE id = :id") suspend fun rename(id: Long, name: String)
    @Query("DELETE FROM playlists WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM playlist_items WHERE id = :itemId") suspend fun removeItem(itemId: Long)
}

@Dao
interface FolderHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(e: FolderHistoryEntity)
    @Query("SELECT path FROM folder_history ORDER BY openedAt DESC LIMIT 1") fun last(): Flow<String?>
}

@Dao
interface FolderLastPlayedDao {
    @Upsert suspend fun upsert(e: FolderLastPlayedEntity)
    @Query("SELECT uri FROM folder_last_played WHERE folderPath = :path") fun last(path: String): Flow<String?>
}

@Dao
interface KnownMediaDao {
    @Query("SELECT uri FROM known_media") suspend fun allUris(): List<String>
    @Query("SELECT COUNT(*) FROM known_media") suspend fun count(): Int
    /** Room returns a List here; [com.rhshourav.dhvon.data.user.UserDataRepository.newUris] exposes it as a Set. */
    @Query("SELECT uri FROM known_media WHERE isNew = 1") fun observeNewUris(): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(items: List<KnownMediaEntity>)
    @Query("UPDATE known_media SET isNew = 0 WHERE uri = :uri") suspend fun markPlayed(uri: String)
}

@Dao
interface VideoCheckpointDao {
    @Query("SELECT * FROM video_checkpoints WHERE uri = :uri ORDER BY savedAt DESC LIMIT 3")
    fun observeCheckpoints(uri: String): Flow<List<VideoCheckpointEntity>>

    @Query("SELECT * FROM video_checkpoints WHERE uri = :uri ORDER BY savedAt DESC LIMIT 3")
    suspend fun getCheckpoints(uri: String): List<VideoCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(checkpoint: VideoCheckpointEntity)

    /** Keeps only the three most recently saved points of [uri]. */
    @Query("""
        DELETE FROM video_checkpoints
        WHERE uri = :uri AND bucketSec NOT IN (
            SELECT bucketSec FROM video_checkpoints WHERE uri = :uri ORDER BY savedAt DESC LIMIT 3
        )
    """)
    suspend fun trimToThree(uri: String)

    @Query("DELETE FROM video_checkpoints WHERE uri = :uri")
    suspend fun clearForUri(uri: String)

    @Query("DELETE FROM video_checkpoints")
    suspend fun clearAll()
}

@Database(
    entities = [PlaybackStateEntity::class, FavoriteEntity::class, PlaylistEntity::class,
        PlaylistItemEntity::class, FolderHistoryEntity::class, FolderLastPlayedEntity::class, KnownMediaEntity::class,
        VideoCheckpointEntity::class],
    version = 4,
    exportSchema = false,
)
abstract class DhvonDatabase : RoomDatabase() {
    abstract fun playback(): PlaybackDao
    abstract fun favorites(): FavoriteDao
    abstract fun playlists(): PlaylistDao
    abstract fun folderHistory(): FolderHistoryDao
    abstract fun folderLastPlayed(): FolderLastPlayedDao
    abstract fun knownMedia(): KnownMediaDao
    abstract fun videoCheckpoints(): VideoCheckpointDao
}

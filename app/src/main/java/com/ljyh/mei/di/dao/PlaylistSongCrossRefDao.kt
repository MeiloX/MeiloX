package com.ljyh.mei.di.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ljyh.mei.data.model.room.PlaylistSongCrossRef
import com.ljyh.mei.data.model.room.Song
import kotlinx.coroutines.flow.Flow

data class PositionedSong(
    @androidx.room.Embedded val song: Song,
    val beforeTrackId: String?,
    val sortOrder: Int,
)

@Dao
interface PlaylistSongCrossRefDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addLocalLink(link: PlaylistSongCrossRef): Long

    @Query("""
        SELECT song.*, link.beforeTrackId, link.sortOrder FROM song JOIN playlist_song_cross_ref AS link ON song.id = link.songId
        WHERE link.playlistId = :key AND song.sourceType = 'LOCAL' AND song.path IS NOT NULL AND song.path != ''
        ORDER BY link.addedAt DESC, song.id
    """)
    fun localSongs(key: String): Flow<List<PositionedSong>>

    @Query("""
        DELETE FROM playlist_song_cross_ref WHERE playlistId = :key AND songId IN (
            SELECT id FROM song WHERE sourceType = 'LOCAL' AND providerId = 'local'
                AND (providerTrackId = :trackId OR (providerTrackId = '' AND id = :trackId))
        )
    """)
    suspend fun removeLocalLink(key: String, trackId: String): Int

    @Query("SELECT songId FROM playlist_song_cross_ref WHERE playlistId = :playlistId ORDER BY sortOrder")
    fun getSongIdsByPlaylist(playlistId: String): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(crossRef: PlaylistSongCrossRef)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(crossRefs: List<PlaylistSongCrossRef>)

    @Query("DELETE FROM playlist_song_cross_ref WHERE playlistId = :playlistId")
    suspend fun deleteByPlaylist(playlistId: String)

    @Query("DELETE FROM playlist_song_cross_ref WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun delete(playlistId: String, songId: String)
}

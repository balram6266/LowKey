package com.lowkey.music.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface LowKeyDao {

    @Query("SELECT * FROM tracks WHERE isLiked = 1 ORDER BY updatedAt DESC")
    fun observeLikedTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isDownloaded = 1 ORDER BY updatedAt DESC")
    fun observeDownloadedTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE lastPlayedAt > 0 ORDER BY lastPlayedAt DESC LIMIT :limit")
    fun observeListeningHistory(limit: Int = 30): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE playCount >= 2 ORDER BY playCount DESC LIMIT :limit")
    fun observeForgottenFavorites(limit: Int = 15): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    suspend fun getTracksByIds(trackIds: List<String>): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrack(track: TrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Transaction
    suspend fun upsertTrackPreservingLocalState(track: TrackEntity) {
        val existing = getTrackById(track.id)
        if (existing == null) {
            upsertTrack(track)
        } else {
            upsertTrack(
                track.copy(
                    artistId = track.artistId ?: existing.artistId,
                    album = track.album ?: existing.album,
                    albumId = track.albumId ?: existing.albumId,
                    durationMs = if (track.durationMs > 0L) track.durationMs else existing.durationMs,
                    artworkUrl = track.artworkUrl ?: existing.artworkUrl,
                    isLiked = existing.isLiked || track.isLiked,
                    isDownloaded = existing.isDownloaded || track.isDownloaded,
                    localFilePath = existing.localFilePath ?: track.localFilePath,
                    contentUri = existing.contentUri ?: track.contentUri,
                    genre = track.genre ?: existing.genre,
                    audioQualityBadge = if (existing.isDownloaded) existing.audioQualityBadge else track.audioQualityBadge,
                    playCount = maxOf(existing.playCount, track.playCount),
                    lastPlayedAt = maxOf(existing.lastPlayedAt, track.lastPlayedAt)
                )
            )
        }
    }

    @Transaction
    suspend fun upsertTracksPreservingLocalState(tracks: List<TrackEntity>) {
        if (tracks.isEmpty()) return
        val existingById = tracks.map { it.id }
            .distinct()
            .chunked(500)
            .flatMap { chunk -> getTracksByIds(chunk) }
            .associateBy { it.id }
        val merged = tracks.map { track ->
            val existing = existingById[track.id]
            if (existing == null) {
                track
            } else {
                track.copy(
                    artistId = track.artistId ?: existing.artistId,
                    album = track.album ?: existing.album,
                    albumId = track.albumId ?: existing.albumId,
                    durationMs = if (track.durationMs > 0L) track.durationMs else existing.durationMs,
                    artworkUrl = track.artworkUrl ?: existing.artworkUrl,
                    isLiked = existing.isLiked || track.isLiked,
                    isDownloaded = existing.isDownloaded || track.isDownloaded,
                    localFilePath = existing.localFilePath ?: track.localFilePath,
                    contentUri = existing.contentUri ?: track.contentUri,
                    genre = track.genre ?: existing.genre,
                    audioQualityBadge = if (existing.isDownloaded) existing.audioQualityBadge else track.audioQualityBadge,
                    playCount = maxOf(existing.playCount, track.playCount),
                    lastPlayedAt = maxOf(existing.lastPlayedAt, track.lastPlayedAt)
                )
            }
        }
        upsertTracks(merged)
    }

    @Query("UPDATE tracks SET isLiked = :liked, updatedAt = :timestamp WHERE id = :trackId")
    suspend fun setLiked(trackId: String, liked: Boolean, timestamp: Long = System.currentTimeMillis())

    @Query(
        "UPDATE tracks SET isDownloaded = :downloaded, localFilePath = :localPath, contentUri = :contentUri, durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END, genre = COALESCE(:genre, genre), updatedAt = :timestamp WHERE id = :trackId"
    )
    suspend fun setDownloaded(
        trackId: String,
        downloaded: Boolean,
        localPath: String?,
        contentUri: String? = null,
        durationMs: Long = 0L,
        genre: String? = null,
        timestamp: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE tracks SET playCount = playCount + 1, lastPlayedAt = :timestamp, updatedAt = :timestamp WHERE id = :trackId"
    )
    suspend fun recordPlay(trackId: String, timestamp: Long = System.currentTimeMillis())

    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :playlistId LIMIT 1")
    suspend fun getPlaylistById(playlistId: String): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylists(playlists: List<PlaylistEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylistTracks(refs: List<PlaylistTrackCrossRef>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylistTrack(ref: PlaylistTrackCrossRef)

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_track_cross_ref WHERE playlistId = :playlistId")
    suspend fun getNextPlaylistPosition(playlistId: String): Int

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)

    @Query("UPDATE playlists SET trackCount = (SELECT COUNT(*) FROM playlist_track_cross_ref WHERE playlistId = :playlistId), updatedAt = :timestamp WHERE id = :playlistId")
    suspend fun refreshPlaylistCount(playlistId: String, timestamp: Long = System.currentTimeMillis())

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId")
    suspend fun deletePlaylistRefs(playlistId: String)

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_track_cross_ref ref ON t.id = ref.trackId
        WHERE ref.playlistId = :playlistId
        ORDER BY ref.position ASC
        """
    )
    fun observePlaylistTracks(playlistId: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM eq_presets ORDER BY updatedAt DESC")
    fun observeCustomEqPresets(): Flow<List<EqPresetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEqPreset(preset: EqPresetEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertListenEvent(event: ListenEventEntity)

    @Query("SELECT * FROM listen_events ORDER BY timestampMs DESC")
    fun observeListenEvents(): Flow<List<ListenEventEntity>>

    @Query("SELECT * FROM search_history ORDER BY timestampMs DESC LIMIT 20")
    fun observeSearchHistory(): Flow<List<SearchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSearchHistory(entry: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE query = :query")
    suspend fun deleteSearchQuery(query: String)

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()

    @Query("SELECT * FROM favorite_artists ORDER BY addedAt DESC")
    fun observeFavoriteArtists(): Flow<List<FavoriteArtistEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM favorite_artists WHERE id = :key OR LOWER(name) = LOWER(:name))")
    fun observeIsFavoriteArtist(key: String, name: String): Flow<Boolean>

    @Query("SELECT * FROM favorite_artists WHERE id = :key OR LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findFavoriteArtist(key: String, name: String): FavoriteArtistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFavoriteArtist(artist: FavoriteArtistEntity)

    @Query("DELETE FROM favorite_artists WHERE id = :key OR LOWER(name) = LOWER(:name)")
    suspend fun deleteFavoriteArtist(key: String, name: String)
}

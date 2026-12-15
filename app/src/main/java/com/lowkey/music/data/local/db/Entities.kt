package com.lowkey.music.data.local.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.lowkey.music.domain.model.FavoriteArtist
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.Track

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val artistId: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val isExplicit: Boolean = false,
    val isVideo: Boolean = false,
    val isLiked: Boolean = false,
    val isDownloaded: Boolean = false,
    val localFilePath: String? = null,
    val contentUri: String? = null,
    val genre: String? = null,
    val audioQualityBadge: String = "OPUS 251",
    val playCount: Int = 0,
    val lastPlayedAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun toDomain() = Track(
        id = id,
        title = title,
        artist = artist,
        artistId = artistId,
        album = album,
        albumId = albumId,
        durationMs = durationMs,
        artworkUrl = artworkUrl,
        isExplicit = isExplicit,
        isVideo = isVideo,
        isLiked = isLiked,
        isDownloaded = isDownloaded,
        localFilePath = localFilePath,
        contentUri = contentUri,
        genre = genre,
        audioQualityBadge = audioQualityBadge
    )

    companion object {
        fun fromDomain(
            track: Track,
            playCount: Int = 0,
            lastPlayedAt: Long = 0L
        ) = TrackEntity(
            id = track.id,
            title = track.title,
            artist = track.artist,
            artistId = track.artistId,
            album = track.album,
            albumId = track.albumId,
            durationMs = track.durationMs,
            artworkUrl = track.artworkUrl,
            isExplicit = track.isExplicit,
            isVideo = track.isVideo,
            isLiked = track.isLiked,
            isDownloaded = track.isDownloaded,
            localFilePath = track.localFilePath,
            contentUri = track.contentUri,
            genre = track.genre,
            audioQualityBadge = track.audioQualityBadge,
            playCount = playCount,
            lastPlayedAt = lastPlayedAt
        )
    }
}

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val title: String,
    val subtitle: String,
    val artworkUrl: String? = null,
    val trackCount: Int = 0,
    val isUserOwned: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun toDomain() = PlaylistSummary(
        id = id,
        title = title,
        subtitle = subtitle,
        artworkUrl = artworkUrl,
        trackCount = trackCount,
        isUserOwned = isUserOwned
    )
}

@Entity(
    tableName = "playlist_track_cross_ref",
    primaryKeys = ["playlistId", "trackId"],
    indices = [Index("trackId")]
)
data class PlaylistTrackCrossRef(
    val playlistId: String,
    val trackId: String,
    val position: Int
)

@Entity(tableName = "eq_presets")
data class EqPresetEntity(
    @PrimaryKey val name: String,
    val bandsCsv: String,
    val bassBoost: Float,
    val virtualizer: Boolean,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "listen_events",
    indices = [Index("trackId"), Index("timestampMs")]
)
data class ListenEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val listenedDurationMs: Long = 0L
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey val query: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "favorite_artists")
data class FavoriteArtistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val artistId: String? = null,
    val artworkUrl: String? = null,
    val subscribers: String? = null,
    val addedAt: Long = System.currentTimeMillis()
) {
    fun toDomain() = FavoriteArtist(
        id = id,
        name = name,
        artistId = artistId,
        artworkUrl = artworkUrl,
        subscribers = subscribers,
        addedAt = addedAt
    )
}

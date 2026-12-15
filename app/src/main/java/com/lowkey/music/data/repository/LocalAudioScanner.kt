package com.lowkey.music.data.repository

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.lowkey.music.domain.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Scans device local audio files via MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
 * and merges them seamlessly with app-downloaded tracks for 100% offline playback.
 */
@Singleton
class LocalAudioScanner @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun hasReadAudioPermission(): Boolean {
        val perm = requiredReadPermission()
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun requiredReadPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    suspend fun scanDeviceAudio(): List<Track> = withContext(Dispatchers.IO) {
        if (!hasReadAudioPermission()) return@withContext emptyList()

        val tracks = mutableListOf<Track>()
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.MIME_TYPE)
            add(MediaStore.Audio.Media.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.Audio.Media.GENRE)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 5000"
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.GENRE)
                } else -1

                val albumArtBase = Uri.parse("content://media/external/audio/albumart")

                while (cursor.moveToNext()) {
                    val mediaId = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol).orEmpty().ifBlank { "Unknown Track" }
                    val rawArtist = cursor.getString(artistCol).orEmpty()
                    val artist = if (rawArtist.isBlank() || rawArtist == "<unknown>") "Local Artist" else rawArtist
                    val rawAlbum = cursor.getString(albumCol)
                    val album = rawAlbum?.takeIf { it.isNotBlank() && it != "<unknown>" }
                    val albumId = cursor.getLong(albumIdCol)
                    val durationMs = cursor.getLong(durationCol).coerceAtLeast(0L)
                    val mime = cursor.getString(mimeCol).orEmpty()
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val genre = if (genreCol >= 0) cursor.getString(genreCol)?.takeIf { it.isNotBlank() } else null

                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        mediaId
                    ).toString()

                    val artUri = if (albumId > 0L) {
                        ContentUris.withAppendedId(albumArtBase, albumId).toString()
                    } else null

                    val badge = when {
                        mime.contains("flac", true) -> "LOCAL FLAC"
                        mime.contains("opus", true) || mime.contains("webm", true) -> "LOCAL OPUS"
                        mime.contains("mpeg", true) || mime.contains("mp3", true) -> "LOCAL MP3"
                        else -> "LOCAL AAC"
                    }

                    tracks += Track(
                        id = "local_ms_$mediaId",
                        title = title,
                        artist = artist,
                        album = album,
                        albumId = albumId.takeIf { it > 0L }?.toString(),
                        durationMs = durationMs,
                        artworkUrl = artUri,
                        isDownloaded = true,
                        localFilePath = dataPath,
                        contentUri = contentUri,
                        genre = genre,
                        audioQualityBadge = badge
                    )
                }
            }
        }
        tracks
    }

    fun mergeOfflineTracks(
        downloaded: List<Track>,
        scanned: List<Track>
    ): List<Track> {
        if (scanned.isEmpty()) return downloaded
        val existingContentUris = downloaded.mapNotNull { it.contentUri }.toHashSet()
        val existingPaths = downloaded.mapNotNull { it.localFilePath }.toHashSet()

        val uniqueScanned = scanned.filter { local ->
            val uriMatch = local.contentUri != null && local.contentUri in existingContentUris
            val pathMatch = local.localFilePath != null && local.localFilePath in existingPaths
            !uriMatch && !pathMatch
        }
        return downloaded + uniqueScanned
    }
}

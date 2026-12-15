package com.lowkey.music.data.repository

import android.media.MediaMetadataRetriever
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin lossless MP4/M4A iTunes metadata & cover art embedder plus duration prober.
 * Preserves all mdat chunk offsets by converting a preceding moov box to 'free' and
 * appending the updated moov at EOF when needed.
 */
object AudioMetadataTagger {

    fun fetchArtworkBytes(okHttpClient: OkHttpClient, artworkUrl: String?): ByteArray? {
        if (artworkUrl.isNullOrBlank()) return null
        val hiResUrl = artworkUrl
            .replace(Regex("""=w\d+-h\d+[^&\s]*"""), "=w640-h640-l90-rj")
            .replace(Regex("""=s\d+[^&\s]*"""), "=s640")
        return runCatching {
            val req = Request.Builder().url(hiResUrl).build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.bytes()?.takeIf { it.isNotEmpty() && it.size <= 2 * 1024 * 1024 }
            }
        }.getOrNull()
    }

    fun probeDurationMs(file: File): Long {
        if (!file.exists() || file.length() <= 0L) return 0L
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun embedMp4Metadata(
        file: File,
        title: String,
        artist: String,
        album: String?,
        genre: String?,
        coverArtBytes: ByteArray?
    ): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        return runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                val fileLen = raf.length()
                val boxes = readTopLevelBoxes(raf, fileLen)
                val moov = boxes.firstOrNull { it.type == "moov" } ?: return@use false
                val mdat = boxes.firstOrNull { it.type == "mdat" }

                val moovPayloadSize = (moov.size - moov.headerSize).toInt()
                if (moovPayloadSize <= 0 || moovPayloadSize > 20 * 1024 * 1024) return@use false

                val moovPayload = ByteArray(moovPayloadSize)
                raf.seek(moov.offset + moov.headerSize)
                raf.readFully(moovPayload)

                val keptChildren = stripChildBox(moovPayload, "udta")
                val ilstPayload = buildIlstPayload(
                    title = title,
                    artist = artist,
                    album = album,
                    genre = genre,
                    coverArtBytes = coverArtBytes
                )
                val udtaBox = buildUdtaBox(ilstPayload)
                val newMoov = wrapBox("moov", keptChildren + udtaBox)

                val moovIsAfterMdat = mdat == null || moov.offset > mdat.offset
                val moovIsLast = boxes.lastOrNull()?.offset == moov.offset

                if (moovIsAfterMdat && moovIsLast) {
                    raf.seek(moov.offset)
                    raf.write(newMoov)
                    raf.setLength(moov.offset + newMoov.size)
                } else {
                    // Convert original moov header type to 'free' so mdat stco/co64 offsets stay intact
                    raf.seek(moov.offset + 4L)
                    raf.write(byteArrayOf('f'.code.toByte(), 'r'.code.toByte(), 'e'.code.toByte(), 'e'.code.toByte()))
                    raf.seek(fileLen)
                    raf.write(newMoov)
                }
                true
            }
        }.getOrDefault(false)
    }

    private data class BoxInfo(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int
    )

    private fun readTopLevelBoxes(raf: RandomAccessFile, fileLen: Long): List<BoxInfo> {
        val list = mutableListOf<BoxInfo>()
        var pos = 0L
        val hdr = ByteArray(8)
        while (pos + 8L <= fileLen) {
            raf.seek(pos)
            raf.readFully(hdr)
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
            val size32 = bb.int.toLong() and 0xFFFFFFFFL
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var headerSize = 8
            val actualSize = when (size32) {
                0L -> fileLen - pos
                1L -> {
                    if (pos + 16L > fileLen) break
                    val ext = ByteArray(8)
                    raf.readFully(ext)
                    headerSize = 16
                    ByteBuffer.wrap(ext).order(ByteOrder.BIG_ENDIAN).long
                }
                else -> size32
            }
            if (actualSize < headerSize || pos + actualSize > fileLen) break
            list += BoxInfo(type, pos, actualSize, headerSize)
            pos += actualSize
        }
        return list
    }

    private fun stripChildBox(payload: ByteArray, targetType: String): ByteArray {
        val out = ByteArrayOutputStream()
        var pos = 0
        while (pos + 8 <= payload.size) {
            val size = ByteBuffer.wrap(payload, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            if (size < 8 || pos + size > payload.size) {
                out.write(payload, pos, payload.size - pos)
                break
            }
            val type = String(payload, pos + 4, 4, Charsets.ISO_8859_1)
            if (type != targetType) {
                out.write(payload, pos, size)
            }
            pos += size
        }
        return out.toByteArray()
    }

    private fun buildIlstPayload(
        title: String,
        artist: String,
        album: String?,
        genre: String?,
        coverArtBytes: ByteArray?
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (title.isNotBlank()) out.write(buildTextAtom(byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte()), title))
        if (artist.isNotBlank()) out.write(buildTextAtom(byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte()), artist))
        if (!album.isNullOrBlank()) out.write(buildTextAtom(byteArrayOf(0xA9.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 'b'.code.toByte()), album))
        if (!genre.isNullOrBlank()) out.write(buildTextAtom(byteArrayOf(0xA9.toByte(), 'g'.code.toByte(), 'e'.code.toByte(), 'n'.code.toByte()), genre))
        if (coverArtBytes != null && coverArtBytes.isNotEmpty()) {
            val isPng = coverArtBytes.size >= 4 &&
                coverArtBytes[0] == 0x89.toByte() &&
                coverArtBytes[1] == 'P'.code.toByte()
            val dataType = if (isPng) 14 else 13
            out.write(buildDataAtom("covr".toByteArray(Charsets.ISO_8859_1), dataType, coverArtBytes))
        }
        return out.toByteArray()
    }

    private fun buildTextAtom(atomType: ByteArray, value: String): ByteArray {
        return buildDataAtom(atomType, 1, value.toByteArray(Charsets.UTF_8))
    }

    private fun buildDataAtom(atomType: ByteArray, dataType: Int, valueBytes: ByteArray): ByteArray {
        val dataPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { dos ->
                dos.writeInt(dataType) // version(1) + type(3)
                dos.writeInt(0)        // locale
                dos.write(valueBytes)
            }
        }.toByteArray()
        val dataBox = wrapBox("data", dataPayload)
        return wrapBoxBytes(atomType, dataBox)
    }

    private fun buildUdtaBox(ilstPayload: ByteArray): ByteArray {
        val hdlrPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { dos ->
                dos.writeInt(0) // version & flags
                dos.writeInt(0) // pre_defined
                dos.write("mdir".toByteArray(Charsets.ISO_8859_1))
                dos.write("appl".toByteArray(Charsets.ISO_8859_1))
                dos.writeInt(0)
                dos.writeInt(0)
                dos.writeInt(0)
                dos.writeByte(0)
            }
        }.toByteArray()
        val hdlrBox = wrapBox("hdlr", hdlrPayload)
        val ilstBox = wrapBox("ilst", ilstPayload)
        val metaPayload = ByteArray(4) + hdlrBox + ilstBox
        val metaBox = wrapBox("meta", metaPayload)
        return wrapBox("udta", metaBox)
    }

    private fun wrapBox(type: String, payload: ByteArray): ByteArray =
        wrapBoxBytes(type.toByteArray(Charsets.ISO_8859_1), payload)

    private fun wrapBoxBytes(typeBytes: ByteArray, payload: ByteArray): ByteArray {
        val totalSize = 8 + payload.size
        return ByteArrayOutputStream(totalSize).apply {
            DataOutputStream(this).use { dos ->
                dos.writeInt(totalSize)
                dos.write(typeBytes, 0, 4)
                dos.write(payload)
            }
        }.toByteArray()
    }
}

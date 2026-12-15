package com.lowkey.music.data.repository

import android.media.MediaMetadataRetriever
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin lossless MP4/M4A iTunes metadata & cover art embedder plus duration prober.
 * Keeps 'moov' in its original position (before 'sidx'/'moof'/'mdat') and updates 'stco'/'co64'
 * (and any absolute 'tfhd' base_data_offset) cleanly so playback starts with audio at 0:00.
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
        val tempOut = File(file.parentFile, "${file.name}.tagtmp")
        val ok = runCatching {
            val fileLen = file.length()
            val boxes: List<BoxInfo>
            val moov: BoxInfo
            val moovPayload: ByteArray

            RandomAccessFile(file, "r").use { raf ->
                boxes = readTopLevelBoxes(raf, fileLen)
                moov = boxes.firstOrNull { it.type == "moov" } ?: return@runCatching false
                val moovPayloadSize = (moov.size - moov.headerSize).toInt()
                if (moovPayloadSize <= 0 || moovPayloadSize > 20 * 1024 * 1024) return@runCatching false
                moovPayload = ByteArray(moovPayloadSize)
                raf.seek(moov.offset + moov.headerSize)
                raf.readFully(moovPayload)
            }

            val keptChildren = stripChildBox(moovPayload, "udta")
            val ilstPayload = buildIlstPayload(
                title = title,
                artist = artist,
                album = album,
                genre = genre,
                coverArtBytes = coverArtBytes
            )
            val udtaBox = buildUdtaBox(ilstPayload)
            val updatedMoovPayload = keptChildren + udtaBox
            val newMoov = wrapBox("moov", updatedMoovPayload)

            val oldMoovEnd = moov.offset + moov.size
            val delta = newMoov.size.toLong() - moov.size

            // Shift any chunk offsets inside newMoov that point at bytes after oldMoovEnd
            if (delta != 0L) {
                shiftMoovChunkOffsets(newMoov, minTargetOffset = oldMoovEnd, delta = delta)
            }

            val hasTailBoxes = oldMoovEnd < fileLen
            if (!hasTailBoxes) {
                // moov is already at EOF: overwrite in place
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(moov.offset)
                    raf.write(newMoov)
                    raf.setLength(moov.offset + newMoov.size)
                }
                return@runCatching true
            }

            // Stream file into tempOut keeping moov in-place before sidx/moof/mdat
            RandomAccessFile(file, "r").use { src ->
                FileOutputStream(tempOut).buffered(64 * 1024).use { out ->
                    // 1. Copy everything before moov (e.g. ftyp)
                    copyRange(src, 0L, moov.offset, out)
                    // 2. Write new moov at its exact original offset
                    out.write(newMoov)
                    // 3. Copy boxes after oldMoovEnd, shifting any absolute tfhd base_data_offset in moof boxes
                    if (delta != 0L && boxes.any { it.type == "moof" && it.offset >= oldMoovEnd }) {
                        var cursor = oldMoovEnd
                        for (box in boxes) {
                            if (box.offset < oldMoovEnd) continue
                            if (box.offset > cursor) {
                                copyRange(src, cursor, box.offset - cursor, out)
                            }
                            if (box.type == "moof" && box.size <= 8L * 1024L * 1024L) {
                                val moofBytes = ByteArray(box.size.toInt())
                                src.seek(box.offset)
                                src.readFully(moofBytes)
                                shiftMoofBaseDataOffsets(moofBytes, minTargetOffset = oldMoovEnd, delta = delta)
                                out.write(moofBytes)
                            } else {
                                copyRange(src, box.offset, box.size, out)
                            }
                            cursor = box.offset + box.size
                        }
                        if (cursor < fileLen) {
                            copyRange(src, cursor, fileLen - cursor, out)
                        }
                    } else {
                        copyRange(src, oldMoovEnd, fileLen - oldMoovEnd, out)
                    }
                    out.flush()
                }
            }

            if (!tempOut.exists() || tempOut.length() <= 0L) return@runCatching false
            if (!file.delete() || !tempOut.renameTo(file)) {
                tempOut.copyTo(file, overwrite = true)
                tempOut.delete()
            }
            true
        }.getOrDefault(false)

        if (!ok) {
            runCatching { tempOut.delete() }
        }
        return ok
    }

    private fun copyRange(src: RandomAccessFile, offset: Long, length: Long, out: java.io.OutputStream) {
        if (length <= 0L) return
        src.seek(offset)
        val buf = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val read = src.read(buf, 0, toRead)
            if (read <= 0) break
            out.write(buf, 0, read)
            remaining -= read
        }
    }

    /**
     * Walks inside a serialized 'moov' box byte array and shifts all 'stco' / 'co64' entries >= minTargetOffset.
     */
    private fun shiftMoovChunkOffsets(moovBytes: ByteArray, minTargetOffset: Long, delta: Long) {
        shiftContainerBox(moovBytes, start = 8, end = moovBytes.size, minTargetOffset = minTargetOffset, delta = delta)
    }

    private fun shiftContainerBox(
        buf: ByteArray,
        start: Int,
        end: Int,
        minTargetOffset: Long,
        delta: Long
    ) {
        var pos = start
        while (pos + 8 <= end) {
            val size = ByteBuffer.wrap(buf, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            if (size < 8 || pos + size > end) break
            val type = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "trak", "mdia", "minf", "stbl" -> {
                    shiftContainerBox(buf, pos + 8, pos + size, minTargetOffset, delta)
                }
                "stco" -> {
                    // 8B header + 4B version/flags + 4B entry_count + entries (4B each)
                    if (size >= 16) {
                        val count = ByteBuffer.wrap(buf, pos + 12, 4).order(ByteOrder.BIG_ENDIAN).int
                        val maxEntries = (size - 16) / 4
                        val safeCount = count.coerceIn(0, maxEntries)
                        val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
                        for (i in 0 until safeCount) {
                            val entryOff = pos + 16 + i * 4
                            val orig = bb.getInt(entryOff).toLong() and 0xFFFFFFFFL
                            if (orig >= minTargetOffset) {
                                bb.putInt(entryOff, (orig + delta).toInt())
                            }
                        }
                    }
                }
                "co64" -> {
                    if (size >= 16) {
                        val count = ByteBuffer.wrap(buf, pos + 12, 4).order(ByteOrder.BIG_ENDIAN).int
                        val maxEntries = (size - 16) / 8
                        val safeCount = count.coerceIn(0, maxEntries)
                        val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
                        for (i in 0 until safeCount) {
                            val entryOff = pos + 16 + i * 8
                            val orig = bb.getLong(entryOff)
                            if (orig >= minTargetOffset) {
                                bb.putLong(entryOff, orig + delta)
                            }
                        }
                    }
                }
            }
            pos += size
        }
    }

    /**
     * Walks a serialized 'moof' box and shifts 'tfhd' 64-bit base_data_offset if base-data-offset-present (0x01) is set.
     */
    private fun shiftMoofBaseDataOffsets(moofBytes: ByteArray, minTargetOffset: Long, delta: Long) {
        var pos = 8
        while (pos + 8 <= moofBytes.size) {
            val size = ByteBuffer.wrap(moofBytes, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            if (size < 8 || pos + size > moofBytes.size) break
            val type = String(moofBytes, pos + 4, 4, Charsets.ISO_8859_1)
            if (type == "traf") {
                var childPos = pos + 8
                val trafEnd = pos + size
                while (childPos + 8 <= trafEnd) {
                    val cSize = ByteBuffer.wrap(moofBytes, childPos, 4).order(ByteOrder.BIG_ENDIAN).int
                    if (cSize < 8 || childPos + cSize > trafEnd) break
                    val cType = String(moofBytes, childPos + 4, 4, Charsets.ISO_8859_1)
                    if (cType == "tfhd" && cSize >= 24) {
                        val flags = ByteBuffer.wrap(moofBytes, childPos + 8, 4).order(ByteOrder.BIG_ENDIAN).int and 0x00FFFFFF
                        if ((flags and 0x000001) != 0) {
                            val bb = ByteBuffer.wrap(moofBytes).order(ByteOrder.BIG_ENDIAN)
                            val baseOff = bb.getLong(childPos + 16)
                            if (baseOff >= minTargetOffset) {
                                bb.putLong(childPos + 16, baseOff + delta)
                            }
                        }
                    }
                    childPos += cSize
                }
            }
            pos += size
        }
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

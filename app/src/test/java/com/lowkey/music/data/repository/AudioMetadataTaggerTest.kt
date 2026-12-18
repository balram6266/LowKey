package com.lowkey.music.data.repository

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioMetadataTaggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun embedMp4Metadata_keepsMoovBeforeMdatAndShiftsOffsets() {
        val mdatPayload = ByteArray(128) { (it and 0xFF).toByte() }
        val ftyp = box("ftyp", "M4A ".toByteArray(Charsets.ISO_8859_1) + ByteArray(8))

        // Build moov with trak/mdia/minf/stbl/stco pointing to mdat payload
        // Calculate exact layout so stco and tfhd point at mdat payload start
        val dummyStco = fullBox("stco", 0, ByteArray(8)) // 4B count=1 + 4B offset
        val stbl = box("stbl", dummyStco)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)
        val mvhd = fullBox("mvhd", 0, ByteArray(16))
        val oldMoovSize = 8 + mvhd.size + trak.size

        val sidx = fullBox("sidx", 0, ByteArray(16))

        // tfhd with base-data-offset-present flag (0x000001)
        val dummyTfhdPayload = ByteArray(12) // 4B trackId + 8B base_data_offset
        val tfhd = fullBox("tfhd", 0x000001, dummyTfhdPayload)
        val traf = box("traf", tfhd)
        val moofSize = 8 + traf.size

        val mdatHeaderSize = 8
        val originalMdatPayloadOffset = ftyp.size + oldMoovSize + sidx.size + moofSize + mdatHeaderSize

        // Rebuild stco and tfhd with actual originalMdatPayloadOffset
        val stcoPayload = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(1)
            .putInt(originalMdatPayloadOffset)
            .array()
        val realMoov = box("moov", mvhd + box("trak", box("mdia", box("minf", box("stbl", fullBox("stco", 0, stcoPayload))))))

        val tfhdPayload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(1)
            .putLong(originalMdatPayloadOffset.toLong())
            .array()
        val realMoof = box("moof", box("traf", fullBox("tfhd", 0x000001, tfhdPayload)))
        val realMdat = box("mdat", mdatPayload)

        val file: File = tempFolder.newFile("sample.m4a")
        file.writeBytes(ftyp + realMoov + sidx + realMoof + realMdat)

        val fakeCover = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4)
        val ok = AudioMetadataTagger.embedMp4Metadata(
            file = file,
            title = "Midnight Drive",
            artist = "LowKey Artist",
            album = "After Hours",
            genre = "Synthwave",
            coverArtBytes = fakeCover
        )
        assertTrue(ok)

        val boxes = readTopLevel(file)
        assertEquals(listOf("ftyp", "moov", "sidx", "moof", "mdat"), boxes.map { it.first })

        val newMoovOffset = boxes[1].second
        val newMoovSize = boxes[1].third
        val delta = newMoovSize - realMoov.size.toLong()
        assertTrue("Expected moov to grow with metadata", delta > 0L)

        // Verify stco was shifted by delta
        val stcoOffsetInFile = findChildBoxOffset(file, newMoovOffset + 8, newMoovOffset + newMoovSize, "stco")
        assertTrue(stcoOffsetInFile > 0L)
        val shiftedStcoValue = readIntAt(file, stcoOffsetInFile + 16).toLong() and 0xFFFFFFFFL
        assertEquals(originalMdatPayloadOffset + delta, shiftedStcoValue)

        // Verify tfhd base_data_offset was shifted by delta
        val newMoofOffset = boxes[3].second
        val newMoofSize = boxes[3].third
        val tfhdOffsetInFile = findChildBoxOffset(file, newMoofOffset + 8, newMoofOffset + newMoofSize, "tfhd")
        assertTrue(tfhdOffsetInFile > 0L)
        val shiftedBaseDataOffset = readLongAt(file, tfhdOffsetInFile + 16)
        assertEquals(originalMdatPayloadOffset + delta, shiftedBaseDataOffset)

        // Verify mdat payload bytes are completely intact at the new offset
        val readMdatPayload = ByteArray(mdatPayload.size)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(shiftedBaseDataOffset)
            raf.readFully(readMdatPayload)
        }
        assertArrayEquals(mdatPayload, readMdatPayload)
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        DataOutputStream(out).use { dos ->
            dos.writeInt(8 + payload.size)
            dos.write(type.toByteArray(Charsets.ISO_8859_1), 0, 4)
            dos.write(payload)
        }
        return out.toByteArray()
    }

    private fun fullBox(type: String, flags: Int, body: ByteArray): ByteArray {
        val payload = ByteBuffer.allocate(4 + body.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(flags and 0x00FFFFFF)
            .put(body)
            .array()
        return box(type, payload)
    }

    private fun readTopLevel(file: File): List<Triple<String, Long, Long>> {
        val result = mutableListOf<Triple<String, Long, Long>>()
        val len = file.length()
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            val hdr = ByteArray(8)
            while (pos + 8L <= len) {
                raf.seek(pos)
                raf.readFully(hdr)
                val size = ByteBuffer.wrap(hdr, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
                result += Triple(type, pos, size)
                pos += size
            }
        }
        return result
    }

    private fun findChildBoxOffset(file: File, start: Long, end: Long, target: String): Long {
        RandomAccessFile(file, "r").use { raf ->
            var pos = start
            val hdr = ByteArray(8)
            while (pos + 8L <= end) {
                raf.seek(pos)
                raf.readFully(hdr)
                val size = ByteBuffer.wrap(hdr, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
                if (type == target) return pos
                if (type in setOf("trak", "mdia", "minf", "stbl", "traf")) {
                    val nested = findChildBoxOffset(file, pos + 8, pos + size, target)
                    if (nested > 0L) return nested
                }
                pos += size
            }
        }
        return -1L
    }

    private fun readIntAt(file: File, offset: Long): Int = RandomAccessFile(file, "r").use { raf ->
        raf.seek(offset)
        raf.readInt()
    }

    private fun readLongAt(file: File, offset: Long): Long = RandomAccessFile(file, "r").use { raf ->
        raf.seek(offset)
        raf.readLong()
    }
}

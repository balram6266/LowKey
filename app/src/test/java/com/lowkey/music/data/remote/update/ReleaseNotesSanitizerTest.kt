package com.lowkey.music.data.remote.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesSanitizerTest {

    @Test
    fun parse_extractsHeadingsBulletsImagesAndStripsHtml() {
        val raw = """
            ### Highlights
            - **Faster Downloads** with 4x parallel segments
            - Fixed `403` error &amp; added retry
            <img src="https://example.com/preview.png" alt="Preview" />
            Read [docs](https://example.com/docs)
        """.trimIndent()

        val blocks = ReleaseNotesSanitizer.parse(raw)
        assertEquals(5, blocks.size)
        assertEquals(ChangelogBlock.Heading("Highlights"), blocks[0])
        assertEquals(ChangelogBlock.Bullet("Faster Downloads with 4x parallel segments"), blocks[1])
        assertEquals(ChangelogBlock.Bullet("Fixed 403 error & added retry"), blocks[2])
        assertEquals(ChangelogBlock.Image("https://example.com/preview.png", "Preview"), blocks[3])
        assertEquals(ChangelogBlock.Paragraph("Read docs"), blocks[4])
    }

    @Test
    fun parse_blankInputReturnsEmptyList() {
        assertTrue(ReleaseNotesSanitizer.parse("   \n  ").isEmpty())
    }
}

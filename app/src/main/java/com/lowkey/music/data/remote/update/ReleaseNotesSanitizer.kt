package com.lowkey.music.data.remote.update

sealed interface ChangelogBlock {
    data class Heading(val text: String) : ChangelogBlock
    data class Bullet(val text: String) : ChangelogBlock
    data class Paragraph(val text: String) : ChangelogBlock
    data class Image(val url: String, val alt: String? = null) : ChangelogBlock
}

/**
 * Sanitizes GitHub Release markdown & HTML snippets into clean UI blocks:
 * - Converts <img ... src="..." /> and ![alt](url) into inline Coil image blocks
 * - Strips all remaining raw HTML tags & entities so HTML attributes never appear as text
 * - Formats headings and bullet points cleanly
 */
object ReleaseNotesSanitizer {

    private val htmlImgRegex = Regex(
        """<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val htmlAltRegex = Regex(
        """\balt\s*=\s*["']([^"']*)["']""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val mdImgRegex = Regex("""!\[([^\]]*)\]\((https?://[^)\s]+)\)""")
    private val mdLinkRegex = Regex("""\[([^\]]+)\]\((https?://[^)\s]+)\)""")
    private val anyHtmlTagRegex = Regex("""<[^>]+>""")

    fun parse(rawMarkdown: String): List<ChangelogBlock> {
        if (rawMarkdown.isBlank()) return emptyList()
        val blocks = mutableListOf<ChangelogBlock>()

        rawMarkdown
            .replace("\r\n", "\n")
            .lines()
            .forEach { rawLine ->
                var working = rawLine.trim()
                if (working.isBlank()) return@forEach

                // Extract <img ... src="..." /> tags into Image blocks
                htmlImgRegex.findAll(working).forEach { match ->
                    val url = match.groupValues[1].trim()
                    if (isValidHttpUrl(url)) {
                        val alt = htmlAltRegex.find(match.value)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                        blocks += ChangelogBlock.Image(url = url, alt = alt)
                    }
                }
                working = htmlImgRegex.replace(working, " ").trim()

                // Extract ![alt](url) markdown images into Image blocks
                mdImgRegex.findAll(working).forEach { match ->
                    val alt = match.groupValues[1].trim().takeIf { it.isNotBlank() }
                    val url = match.groupValues[2].trim()
                    if (isValidHttpUrl(url)) {
                        blocks += ChangelogBlock.Image(url = url, alt = alt)
                    }
                }
                working = mdImgRegex.replace(working, " ").trim()

                // Strip remaining HTML tags & decode entities
                working = anyHtmlTagRegex.replace(working, " ")
                working = decodeHtmlEntities(working)

                // Convert markdown links [label](url) -> label and strip emphasis markers
                working = mdLinkRegex.replace(working) { it.groupValues[1] }
                working = working
                    .replace("**", "")
                    .replace("__", "")
                    .replace("`", "")
                    .replace(Regex("""\s{2,}"""), " ")
                    .trim()

                if (working.isBlank() || working == "---" || working == "***") return@forEach

                when {
                    working.startsWith("#") -> {
                        val headingText = working.trimStart('#').trim()
                        if (headingText.isNotBlank() && !headingText.equals("Installation", ignoreCase = true)) {
                            blocks += ChangelogBlock.Heading(headingText)
                        }
                    }
                    working.startsWith("- ") || working.startsWith("* ") || working.startsWith("• ") -> {
                        val bulletText = working
                            .removePrefix("- ")
                            .removePrefix("* ")
                            .removePrefix("• ")
                            .trim()
                        if (bulletText.isNotBlank()) {
                            blocks += ChangelogBlock.Bullet(bulletText)
                        }
                    }
                    else -> {
                        if (!working.equals("Installation", ignoreCase = true)) {
                            blocks += ChangelogBlock.Paragraph(working)
                        }
                    }
                }
            }

        return blocks.take(36)
    }

    private fun isValidHttpUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

    private fun decodeHtmlEntities(text: String): String = text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
}

package app.e6reels.data

/**
 * e621 writes comments in DText (BBCode-like). The app shows them as plain text: a reply's quote
 * becomes its own block, links keep only their label, and formatting tags are dropped.
 */
sealed interface DPart {
    data class Text(val text: String) : DPart
    data class Quote(val author: String?, val text: String) : DPart
}

// Every literal ] and } is escaped: Android's regex engine (ICU) rejects them bare, unlike the JVM's.
private val QUOTE_OPEN = Regex("""\[quote\]""", RegexOption.IGNORE_CASE)
private val QUOTE_TOKEN = Regex("""\[(/?)quote\]""", RegexOption.IGNORE_CASE)
private val SAID = Regex("""^\s*"?([^"\n]+?)"?(?::/users/\d+)?\s+said:\s*""", RegexOption.IGNORE_CASE)
private val LINK = Regex(""""([^"\n]+)":(?:\[[^\]\s]+\]|\S+)""")
private val WIKI = Regex("""\[\[([^\]|]+)(?:\|([^\]]+))?\]\]""")
private val TAG_SEARCH = Regex("""\{\{([^\}]+)\}\}""")
private val HEADING = Regex("""(?m)^h[1-6]\.\s*""")
private val FORMAT = Regex("""\[/?(?:b|i|u|s|o|sup|sub|tn|spoiler|code|color(?:=[^\]]*)?|section(?:,expanded)?(?:=[^\]]*)?)\]""", RegexOption.IGNORE_CASE)

fun parseDText(body: String): List<DPart> {
    val parts = mutableListOf<DPart>()
    var rest = body.replace("\r\n", "\n")
    while (true) {
        val open = QUOTE_OPEN.find(rest) ?: break
        val close = matchingClose(rest, open.range.first) ?: break
        val before = cleanInline(rest.substring(0, open.range.first))
        if (before.isNotBlank()) parts += DPart.Text(before)
        val inner = rest.substring(open.range.last + 1, close.first)
        val said = SAID.find(inner)
        val author = said?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        val text = cleanInline(removeQuotes(if (said != null) inner.substring(said.range.last + 1) else inner))
        if (text.isNotBlank()) parts += DPart.Quote(author, text)
        rest = rest.substring(close.last + 1)
    }
    val tail = cleanInline(rest)
    if (tail.isNotBlank()) parts += DPart.Text(tail)
    return parts
}

/** The [/quote] that closes the [quote] at [from], counting nested quotes. */
private fun matchingClose(s: String, from: Int): IntRange? {
    var depth = 0
    for (m in QUOTE_TOKEN.findAll(s, from)) {
        depth += if (m.groupValues[1].isEmpty()) 1 else -1
        if (depth == 0) return m.range
    }
    return null
}

/** Drops quotes nested inside a quote: a reply to a reply shows only what it answers. */
private fun removeQuotes(s: String): String {
    var rest = s
    while (true) {
        val open = QUOTE_OPEN.find(rest) ?: return rest
        val close = matchingClose(rest, open.range.first) ?: return rest
        rest = rest.removeRange(open.range.first, close.last + 1)
    }
}

private fun cleanInline(s: String): String = s
    .replace(LINK) { it.groupValues[1] }
    .replace(WIKI) { m -> m.groupValues[2].ifEmpty { m.groupValues[1] } }
    .replace(TAG_SEARCH) { it.groupValues[1] }
    .replace(HEADING, "")
    .replace(FORMAT, "")
    .replace(Regex("""\n{3,}"""), "\n\n")
    .trim()

/** "now", "5m", "3h", "2d", "4w" for recent times, the date for older ones; [iso] as e621 sends it. */
fun relativeTime(iso: String, nowMs: Long = System.currentTimeMillis()): String {
    val then = try {
        java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
    } catch (e: Exception) {
        return iso.take(10)
    }
    val minutes = (nowMs - then).coerceAtLeast(0) / 60_000
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "${minutes}m"
        minutes < 60 * 24 -> "${minutes / 60}h"
        minutes < 60 * 24 * 7 -> "${minutes / (60 * 24)}d"
        minutes < 60 * 24 * 7 * 8 -> "${minutes / (60 * 24 * 7)}w"
        else -> iso.take(10)
    }
}

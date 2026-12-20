package app.e6reels.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DTextTest {
    @Test
    fun `plain text stays as it is`() {
        assertEquals(listOf(DPart.Text("Nice art!")), parseDText("  Nice art!  "))
    }

    @Test
    fun `a reply shows the quote apart, with its author`() {
        val body = "[quote]\"Gummy_Bear\":/users/635558 said:\nThe first pool is old[/quote]\n\nYes it is"
        assertEquals(
            listOf(DPart.Quote("Gummy_Bear", "The first pool is old"), DPart.Text("Yes it is")),
            parseDText(body),
        )
    }

    @Test
    fun `nested quotes keep only the outer one`() {
        val body = "[quote]A said:\n[quote]B said:\nfirst[/quote]\nsecond[/quote]third"
        assertEquals(listOf(DPart.Quote("A", "second"), DPart.Text("third")), parseDText(body))
    }

    @Test
    fun `links, wiki links and formatting keep only the words`() {
        val body = "[b]Source[/b]: \"the artist\":https://example.com/x and [[wolf|wolves]] {{fox}} [spoiler]boo[/spoiler]"
        assertEquals(listOf(DPart.Text("Source: the artist and wolves fox boo")), parseDText(body))
    }

    @Test
    fun `an unclosed quote is left as text`() {
        assertEquals(listOf(DPart.Text("[quote]hi")), parseDText("[quote]hi"))
    }

    @Test
    fun `times read like a feed`() {
        val now = java.time.OffsetDateTime.parse("2025-08-20T12:00:00-04:00").toInstant().toEpochMilli()
        assertEquals("now", relativeTime("2025-08-20T11:59:40.000-04:00", now))
        assertEquals("5m", relativeTime("2025-08-20T11:55:00.000-04:00", now))
        assertEquals("3h", relativeTime("2025-08-20T09:00:00.000-04:00", now))
        assertEquals("6d", relativeTime("2025-08-14T00:03:58.326-04:00", now))
        assertEquals("2w", relativeTime("2025-08-06T12:00:00.000-04:00", now))
        assertEquals("2024-01-02", relativeTime("2024-01-02T10:00:00.000-05:00", now))
        assertEquals("garbage", relativeTime("garbage", now))
    }
}

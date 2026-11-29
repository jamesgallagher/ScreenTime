package au.screentime.kid.messages

import java.time.Instant
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class KidMessagesTest {
    private val sydney = ZoneId.of("Australia/Sydney")

    // 8:47 pm on Monday 30 November 2026 in Sydney (UTC+11).
    private val now = Instant.parse("2026-11-30T09:47:00Z")

    private fun parent(
        id: String,
        at: String,
        body: String = "Night love",
        by: String = "Mum",
        question: Boolean = false,
        answer: String? = null,
        readAt: String? = null,
    ) = KidChatMessage(id, "parent", by, null, body, question, null, answer, at, null, readAt)

    private fun kid(id: String, at: String, body: String = "OK, thanks", seenBy: String? = null) =
        KidChatMessage(id, "kid", null, "Pixel 7", body, false, null, null, at, seenBy, null)

    @Test
    fun `the card shows the parent's message when it is the last one`() {
        val list = listOf(kid("k1", "2026-11-30T09:40:00Z"), parent("p1", "2026-11-30T09:46:00Z"))
        assertEquals("p1", cardMessage(list, emptySet())?.id)
    }

    @Test
    fun `no card once the kid has written back`() {
        val list = listOf(parent("p1", "2026-11-30T09:46:00Z"), kid("k1", "2026-11-30T09:47:00Z"))
        assertNull(cardMessage(list, emptySet()))
    }

    @Test
    fun `an open question stays on the card after the kid writes something else`() {
        val list = listOf(
            parent("q1", "2026-11-30T09:40:00Z", "Did you put the bins out?", question = true),
            kid("k1", "2026-11-30T09:41:00Z", "Night Mum"),
        )
        assertEquals("q1", cardMessage(list, emptySet())?.id)
    }

    @Test
    fun `an answered question leaves the card`() {
        val list = listOf(parent("q1", "2026-11-30T09:40:00Z", question = true, answer = "Yes"), kid("k1", "2026-11-30T09:41:00Z", "Yes"))
        assertNull(cardMessage(list, emptySet()))
    }

    @Test
    fun `a closed card stays closed, and the newer of a question and a last message wins`() {
        val list = listOf(
            parent("q1", "2026-11-30T09:40:00Z", question = true),
            parent("p2", "2026-11-30T09:45:00Z"),
        )
        assertEquals("p2", cardMessage(list, emptySet())?.id)
        assertEquals("q1", cardMessage(list, setOf("p2"))?.id)
        assertNull(cardMessage(list, setOf("p2", "q1")))
    }

    @Test
    fun `nothing at all is no card`() {
        assertNull(cardMessage(emptyList(), emptySet()))
    }

    @Test
    fun `Messages counts the parent messages not read yet`() {
        val list = listOf(
            parent("p1", "2026-11-30T09:40:00Z", readAt = "2026-11-30T09:41:00Z"),
            parent("p2", "2026-11-30T09:45:00Z"),
            kid("k1", "2026-11-30T09:46:00Z"),
        )
        assertEquals(1, unreadCount(list))
    }

    @Test
    fun `the lines under messages`() {
        assertEquals("Mum · 8:46 pm", kidMetaLine(parent("p1", "2026-11-30T09:46:00Z"), sydney))
        assertEquals("8:47 pm · Seen by Dad", kidMetaLine(kid("k1", "2026-11-30T09:47:00Z", seenBy = "Dad"), sydney))
        assertEquals("8:47 pm", kidMetaLine(kid("k1", "2026-11-30T09:47:00Z"), sydney))
    }

    @Test
    fun `the card says when, then the time after an hour`() {
        assertEquals("Dad · just now", cardWhen(parent("p1", "2026-11-30T09:46:40Z", by = "Dad"), now, sydney))
        assertEquals("Dad · 3 min ago", cardWhen(parent("p1", "2026-11-30T09:44:00Z", by = "Dad"), now, sydney))
        assertEquals("Dad · 7:30 pm", cardWhen(parent("p1", "2026-11-30T08:30:00Z", by = "Dad"), now, sydney))
    }

    @Test
    fun `a question is labelled with the parent's name, and an answer reads back`() {
        assertEquals("MUM IS ASKING", askingLabel("Mum"))
        assertEquals("You said Yes", answeredLine(parent("q1", "2026-11-30T09:40:00Z", question = true, answer = "Yes")))
        assertNull(answeredLine(parent("q1", "2026-11-30T09:40:00Z", question = true)))
    }

    @Test
    fun `parents get the avatar colours after the kids' first two, in the family's order`() {
        val parents = listOf("Mum", "Dad")
        assertEquals(2, parentColorIndex("Mum", parents))
        assertEquals(3, parentColorIndex("Dad", parents))
        assertEquals(2, parentColorIndex("Grandma", parents))
    }
}

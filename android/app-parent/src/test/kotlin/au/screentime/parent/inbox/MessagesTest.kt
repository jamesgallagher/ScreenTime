package au.screentime.parent.inbox

import java.time.Instant
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MessagesTest {
    private val sydney = ZoneId.of("Australia/Sydney")

    // 4:00 pm on Monday 30 November 2026 in Sydney (UTC+11).
    private val now = Instant.parse("2026-11-30T05:00:00Z")

    private fun kid(
        id: String = "m1",
        at: String = "2026-11-30T04:42:00Z",
        body: String = "Can you call me? Bus is late",
        presetId: String? = null,
        seenAt: String? = null,
    ) = ChatMessage(id, "k1", "Alex", "kid", "Pixel 7", null, body, presetId, false, null, null, at, seenAt, null, null)

    private fun parent(
        by: String = "Dad",
        body: String = "Calling now",
        at: String = "2026-11-30T04:44:00Z",
        readAt: String? = null,
        question: Boolean = false,
        answer: String? = null,
    ) = ChatMessage("p1", "k1", "Alex", "parent", null, by, body, null, question, null, answer, at, null, null, readAt)

    private fun conversation(kidId: String, at: String, unseen: Int) =
        Conversation(kidId, kidId, "kid", kid(at = at), unseen)

    @Test
    fun `a message is 1 to 160 characters after trimming`() {
        assertFalse(canSend("   "))
        assertTrue(canSend(" OK "))
        assertTrue(canSend("a".repeat(160)))
        assertFalse(canSend("a".repeat(161)))
    }

    @Test
    fun `the newest conversation comes first`() {
        val list = sortConversations(
            listOf(conversation("a", "2026-11-30T01:00:00Z", 0), conversation("b", "2026-11-30T04:00:00Z", 0)),
        )
        assertEquals(listOf("b", "a"), list.map { it.kidId })
    }

    @Test
    fun `the badge counts kids with unseen messages, not messages`() {
        assertEquals(1, unseenKids(listOf(conversation("a", "2026-11-30T01:00:00Z", 3), conversation("b", "2026-11-30T02:00:00Z", 0))))
    }

    @Test
    fun `the last line names the parent and says Seen once read`() {
        assertEquals("Can you call me? Bus is late", lastLine(kid()))
        assertEquals("Dad: Calling now", lastLine(parent()))
        assertEquals("Dad: Calling now · Seen", lastLine(parent(readAt = "2026-11-30T04:45:00Z")))
        assertEquals("Mum asked: Did you put the bins out?", lastLine(parent(by = "Mum", body = "Did you put the bins out?", question = true)))
    }

    @Test
    fun `the line under a kid's message has the time, the device and a preset`() {
        assertEquals("3:42 pm · Pixel 7", metaLine(kid(), "Dad", sydney))
        assertEquals("3:42 pm · Pixel 7 · from a preset", metaLine(kid(presetId = "x"), "Dad", sydney))
    }

    @Test
    fun `your own message says You and when it was seen, the other parent's has their name`() {
        assertEquals("You · 3:44 pm · Seen 3:45 pm", metaLine(parent(readAt = "2026-11-30T04:45:00Z"), "Dad", sydney))
        assertEquals("Mum · 3:12 pm", metaLine(parent(by = "Mum", at = "2026-11-30T04:12:00Z"), "Dad", sydney))
    }

    @Test
    fun `a question says what the kid answered, or that it waits`() {
        assertEquals("Alex said Yes", answerLine(parent(question = true, answer = "Yes"), "Alex"))
        assertEquals("Waiting for an answer", answerLine(parent(question = true), "Alex"))
        assertNull(answerLine(parent(), "Alex"))
    }

    @Test
    fun `day headings are Today, Yesterday, then the weekday and date, in the family time zone`() {
        assertEquals("Today", messageDay("2026-11-29T14:30:00Z", now, sydney)) // 1:30 am on the 30th in Sydney
        assertEquals("Yesterday", messageDay("2026-11-29T12:00:00Z", now, sydney)) // 11 pm on the 29th
        assertEquals("Mon 23 Nov", messageDay("2026-11-23T01:00:00Z", now, sydney))
    }

    @Test
    fun `the conversation has a heading before each day and the grants between the messages`() {
        val view = ConversationView(
            messages = listOf(kid(id = "m2"), kid(id = "m1", at = "2026-11-29T09:00:00Z", body = "Can I have more time?")),
            notes = listOf(ConversationNote("g1", "2026-11-30T04:31:00Z", "Mum added 15m of Phone")),
        )
        val keys = conversationItems(view, now, sydney).map {
            when (it) {
                is ConversationItem.Day -> it.text
                is ConversationItem.Note -> it.note.id
                is ConversationItem.Item -> it.message.id
            }
        }
        assertEquals(listOf("Yesterday", "m1", "Today", "g1", "m2"), keys)
    }

    @Test
    fun `an empty conversation has no lines`() {
        assertEquals(emptyList<ConversationItem>(), conversationItems(ConversationView(emptyList(), emptyList()), now, sydney))
    }

    @Test
    fun `a new family starts with six quick replies and shows three`() {
        assertEquals(listOf("OK", "Calling now", "On my way", "Dinner's ready", "Time to wrap up", "Love you"), DEFAULT_REPLY_PRESETS)
        assertEquals(3, QUICK_REPLIES_SHOWN)
    }

    @Test
    fun `a refresh keeps the older messages Show older loaded, and their cursor`() {
        val old1 = kid(id = "o1", at = "2026-11-29T01:00:00Z")
        val old2 = kid(id = "o2", at = "2026-11-29T02:00:00Z")
        val a = kid(id = "a", at = "2026-11-30T04:00:00Z")
        val b = kid(id = "b", at = "2026-11-30T04:10:00Z")
        val c = kid(id = "c", at = "2026-11-30T04:20:00Z")
        val shown = ConversationView(listOf(old1, old2, a, b), emptyList(), olderBefore = "o1")
        // The newest page slid on by one: c came in, a dropped off its bottom.
        val newest = ConversationView(listOf(b, c), emptyList(), olderBefore = "b")
        val merged = mergeNewest(shown, newest)
        assertEquals(listOf("o1", "o2", "a", "b", "c"), merged.messages.map { it.id })
        assertEquals("o1", merged.olderBefore)
    }

    @Test
    fun `with nothing older shown, a refresh is just the newest page`() {
        val newest = ConversationView(listOf(kid(id = "b")), emptyList(), olderBefore = "b")
        assertEquals(newest, mergeNewest(null, newest))
        assertEquals(newest, mergeNewest(ConversationView(listOf(kid(id = "b")), emptyList(), "b"), newest))
    }

    @Test
    fun `Show older puts the page above, without repeats, and takes its cursor`() {
        val b = kid(id = "b", at = "2026-11-30T04:10:00Z")
        val shown = ConversationView(listOf(b), emptyList(), olderBefore = "b")
        val older = ConversationView(listOf(kid(id = "o1", at = "2026-11-29T01:00:00Z"), b), emptyList(), null)
        val view = withOlder(shown, older)
        assertEquals(listOf("o1", "b"), view.messages.map { it.id })
        assertNull(view.olderBefore)
    }
}

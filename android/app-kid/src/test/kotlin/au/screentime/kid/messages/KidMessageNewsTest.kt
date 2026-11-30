package au.screentime.kid.messages

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Criteria 2 to 4 of CARD-077. Times are fixed instants; 09:40Z is 8:40 pm on 30 November 2026 in Australia/Sydney,
 * the family's zone, and the parents are Mum and Dad.
 */
class KidMessageNewsTest {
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
    fun `nothing is new at the first fetch after a start`() {
        val after = listOf(parent("p1", "2026-11-30T09:40:00Z"))
        assertEquals(emptyList<KidChatMessage>(), newParentMessages(emptyList(), after, firstFetch = true))
    }

    @Test
    fun `a new parent message is new`() {
        val before = listOf(parent("p1", "2026-11-30T09:30:00Z"))
        val added = parent("p2", "2026-11-30T09:40:00Z", body = "Dinner in 10 minutes", by = "Dad")
        assertEquals(listOf(added), newParentMessages(before, before + added, firstFetch = false))
    }

    @Test
    fun `a new kid message is not new`() {
        val before = listOf(parent("p1", "2026-11-30T09:30:00Z"))
        val after = before + kid("k1", "2026-11-30T09:40:00Z")
        assertEquals(emptyList<KidChatMessage>(), newParentMessages(before, after, firstFetch = false))
    }

    @Test
    fun `a parent message already in before is not new`() {
        val list = listOf(parent("p1", "2026-11-30T09:40:00Z"))
        assertEquals(emptyList<KidChatMessage>(), newParentMessages(list, list, firstFetch = false))
    }

    @Test
    fun `two new parent messages are both new, oldest first`() {
        val before = listOf(parent("p1", "2026-11-30T09:30:00Z"))
        val later = parent("p3", "2026-11-30T09:46:00Z", body = "Homework first", by = "Dad")
        val earlier = parent("p2", "2026-11-30T09:40:00Z")
        // The flow keeps oldest first, but the list answers from its order alone, not the clock.
        val after = before + later + earlier
        assertEquals(listOf(earlier, later), newParentMessages(before, after, firstFetch = false))
    }

    @Test
    fun `a locked phone with the screen on buzzes for one fresh message`() {
        val fresh = listOf(parent("p1", "2026-11-30T09:40:00Z"))
        assertTrue(shouldBuzz("phone", blocked = true, screenOn = true, fresh = fresh))
    }

    @Test
    fun `a tablet never buzzes`() {
        val fresh = listOf(parent("p1", "2026-11-30T09:40:00Z"))
        assertFalse(shouldBuzz("tablet", blocked = true, screenOn = true, fresh = fresh))
    }

    @Test
    fun `an unblocked phone does not buzz`() {
        val fresh = listOf(parent("p1", "2026-11-30T09:40:00Z"))
        assertFalse(shouldBuzz("phone", blocked = false, screenOn = true, fresh = fresh))
    }

    @Test
    fun `a phone with the screen off does not buzz`() {
        val fresh = listOf(parent("p1", "2026-11-30T09:40:00Z"))
        assertFalse(shouldBuzz("phone", blocked = true, screenOn = false, fresh = fresh))
    }

    @Test
    fun `no fresh message means no buzz`() {
        assertFalse(shouldBuzz("phone", blocked = true, screenOn = true, fresh = emptyList()))
    }

    @Test
    fun `a read parent message's notification is cancelled`() {
        val messages = listOf(parent("p1", "2026-11-30T09:40:00Z", readAt = "2026-11-30T09:41:00Z"))
        assertEquals(listOf("msg:p1"), notificationsToCancel(listOf("msg:p1"), messages))
    }

    @Test
    fun `a message no longer in the list has its notification cancelled`() {
        val messages = listOf(parent("p2", "2026-11-30T09:45:00Z"))
        assertEquals(listOf("msg:p1"), notificationsToCancel(listOf("msg:p1"), messages))
    }

    @Test
    fun `null and other tags are ignored`() {
        val messages = listOf(parent("p1", "2026-11-30T09:40:00Z", readAt = "2026-11-30T09:41:00Z"))
        val active = listOf(null, "waiting:grant", "grant", "msg:p1")
        assertEquals(listOf("msg:p1"), notificationsToCancel(active, messages))
    }

    @Test
    fun `nothing is cancelled while every tagged message is still unread`() {
        val messages = listOf(
            parent("p1", "2026-11-30T09:40:00Z"),
            parent("p2", "2026-11-30T09:45:00Z", by = "Dad"),
        )
        assertEquals(emptyList<String>(), notificationsToCancel(listOf("msg:p1", "msg:p2"), messages))
    }

    @Test
    fun `a start still shows unread parent messages from the last 12 hours that are not showing`() {
        val now = java.time.Instant.parse("2026-11-30T09:40:00Z")
        val after = listOf(
            parent("old", "2026-11-29T21:39:59Z"),
            parent("edge", "2026-11-29T21:40:00Z"),
            parent("read", "2026-11-30T09:00:00Z", readAt = "2026-11-30T09:01:00Z"),
            kid("k1", "2026-11-30T09:10:00Z"),
            parent("showing", "2026-11-30T09:20:00Z"),
            parent("p1", "2026-11-30T09:30:00Z"),
        )
        val missed = missedParentMessages(after, now, listOf("msg:showing", null, "grant"))
        assertEquals(listOf("edge", "p1"), missed.map { it.id })
        assertEquals(emptyList<KidChatMessage>(), missedParentMessages(emptyList(), now, emptyList()))
    }

    @Test
    fun `a notification reply went when it was sent or already stored`() {
        assertTrue(actionWent(au.screentime.kid.ask.SendResult.SENT))
        assertTrue(actionWent(au.screentime.kid.ask.SendResult.ALREADY_ASKED))
        assertFalse(actionWent(au.screentime.kid.ask.SendResult.OFFLINE))
        assertFalse(actionWent(au.screentime.kid.ask.SendResult.FAILED))
        assertEquals("Your reply “On my way” didn't send. Open Screen Time and try again.", notSentText("On my way"))
    }
}

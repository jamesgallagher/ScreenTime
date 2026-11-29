package au.screentime.parent.inbox

import au.screentime.core.model.api.Conversation as ApiConversation
import au.screentime.core.model.api.EventItem
import au.screentime.core.model.api.KidKind
import au.screentime.core.model.api.KidMessage
import au.screentime.core.model.api.MessageSender
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ServerMessagesTest {
    // ---- Criterion 22: the generated types map to Claude's ChatMessage and Conversation, every field. ----

    private fun kidMessage(
        id: String = "11111111-1111-4111-8111-111111111111",
        kidId: String = "22222222-2222-4222-8222-222222222222",
        kidName: String = "Alex",
        sender: MessageSender = MessageSender.KID,
        byName: String? = null,
        deviceId: String? = "33333333-3333-4333-8333-333333333333",
        deviceName: String? = "Pixel 7",
        body: String = "Can you call me? Bus is late",
        presetId: String? = null,
        question: Boolean = false,
        answerTo: String? = null,
        answer: String? = null,
        createdAt: String = "2026-11-30T04:42:00Z",
        seenAt: String? = "2026-11-30T04:45:00Z",
        seenByName: String? = "Dad",
        readAt: String? = null,
    ) = KidMessage(
        id = id,
        kidId = kidId,
        kidName = kidName,
        sender = sender,
        byName = byName,
        deviceId = deviceId,
        deviceName = deviceName,
        body = body,
        presetId = presetId,
        question = question,
        answerTo = answerTo,
        answer = answer,
        createdAt = createdAt,
        seenAt = seenAt,
        seenByName = seenByName,
        readAt = readAt,
    )

    private fun pid(id: String) = "00000000-0000-4000-8000-$id"

    @Test
    fun `chatMessageFrom maps a kid message with every field`() {
        val message = kidMessage()

        assertEquals(
            ChatMessage(
                id = "11111111-1111-4111-8111-111111111111",
                kidId = "22222222-2222-4222-8222-222222222222",
                kidName = "Alex",
                sender = "kid",
                deviceName = "Pixel 7",
                byName = null,
                body = "Can you call me? Bus is late",
                presetId = null,
                question = false,
                answerTo = null,
                answer = null,
                createdAt = "2026-11-30T04:42:00Z",
                seenAt = "2026-11-30T04:45:00Z",
                seenByName = "Dad",
                readAt = null,
            ),
            chatMessageFrom(message),
        )
    }

    @Test
    fun `chatMessageFrom maps a parent question with every field`() {
        val question = kidMessage(
            id = pid("aaaaaaaaaaaa"),
            sender = MessageSender.PARENT,
            byName = "Dad",
            deviceId = null,
            deviceName = null,
            body = "Did you put the bins out?",
            question = true,
            answer = "Yes",
            createdAt = "2026-11-30T04:50:00Z",
            seenAt = null,
            seenByName = null,
            readAt = "2026-11-30T04:52:00Z",
        )

        assertEquals(
            ChatMessage(
                id = pid("aaaaaaaaaaaa"),
                kidId = "22222222-2222-4222-8222-222222222222",
                kidName = "Alex",
                sender = "parent",
                deviceName = null,
                byName = "Dad",
                body = "Did you put the bins out?",
                presetId = null,
                question = true,
                answerTo = null,
                answer = "Yes",
                createdAt = "2026-11-30T04:50:00Z",
                seenAt = null,
                seenByName = null,
                readAt = "2026-11-30T04:52:00Z",
            ),
            chatMessageFrom(question),
        )
    }

    @Test
    fun `conversationFrom maps a shared device's conversation with every field`() {
        val last = kidMessage(
            id = pid("bbbbbbbbbbbb"),
            kidId = "44444444-4444-4444-8444-444444444444",
            kidName = "Study PC",
            deviceId = "55555555-5555-4555-8555-555555555555",
            deviceName = "Study PC",
            body = "I'm on the PC",
            createdAt = "2026-11-30T05:00:00Z",
        )
        val conversation = ApiConversation(
            kidId = "44444444-4444-4444-8444-444444444444",
            kidName = "Study PC",
            kidKind = KidKind.SHARED,
            last = last,
            unseen = 2,
        )

        assertEquals(
            Conversation(
                kidId = "44444444-4444-4444-8444-444444444444",
                kidName = "Study PC",
                kidKind = "shared",
                last = chatMessageFrom(last),
                unseen = 2,
            ),
            conversationFrom(conversation),
        )
    }

    // ---- Criterion 23: a grant.added event reads as a note in the web's words. ----

    private fun grant(
        id: String = "e1",
        at: String = "2026-11-30T04:30:00Z",
        byName: String = "Mum",
        minutes: Int = 15,
        pool: String? = "phone",
        lockNow: Boolean = false,
    ) = EventItem(
        id = id,
        kind = "grant.added",
        at = at,
        kidId = "22222222-2222-4222-8222-222222222222",
        kidName = "Alex",
        deviceId = "33333333-3333-4333-8333-333333333333",
        deviceName = "Pixel 7",
        payload = buildJsonObject {
            put("byName", byName)
            put("minutes", minutes)
            if (pool != null) put("pool", pool)
            put("lockNow", lockNow)
        },
    )

    @Test
    fun `grantNote says who added how much of which pool`() {
        val note = grantNote(grant(byName = "Mum", minutes = 15, pool = "phone"))!!
        assertEquals("Mum added 15m of Phone", note.text)
        assertEquals("e1", note.id)
        assertEquals("2026-11-30T04:30:00Z", note.at)
    }

    @Test
    fun `grantNote says who took time away`() {
        assertEquals("Dad took away 30m of Screens", grantNote(grant(byName = "Dad", minutes = -30, pool = "screens"))!!.text)
    }

    @Test
    fun `grantNote says who locked the device`() {
        assertEquals("Mum locked Phone", grantNote(grant(byName = "Mum", minutes = -30, pool = "phone", lockNow = true))!!.text)
    }

    @Test
    fun `grantNote says Time for a shared device and writes an hour in hours and minutes`() {
        assertEquals("Mum added 1h 00m of Time", grantNote(grant(byName = "Mum", minutes = 60, pool = null))!!.text)
        assertEquals("Mum added 15m of Time", grantNote(grant(byName = "Mum", minutes = 15, pool = null))!!.text)
    }

    @Test
    fun `grantNote is null for an event of another kind`() {
        assertNull(grantNote(grant().copy(kind = "kid_message")))
    }
}

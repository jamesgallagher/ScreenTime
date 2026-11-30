package au.screentime.parent.inbox

import au.screentime.core.model.api.Conversation as ApiConversation
import au.screentime.core.model.api.EventItem
import au.screentime.core.model.api.KidMessage
import au.screentime.core.model.api.ParentMessageCreate
import au.screentime.core.model.api.ReplyPresetsPut
import au.screentime.core.model.api.ReplyPresetsPutPresetsItem
import au.screentime.parent.auth.Session
import java.time.Instant
import kotlin.math.abs
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The real [MessagesSource] (docs/SPEC.md §12.13): the family's conversations from
 * `GET /v1/conversations` and `GET /v1/messages`, a parent's message from `POST /v1/messages`, seen from
 * `POST /v1/kids/{kidId}/messages/seen`, and the quick replies from `GET` / `PUT /v1/family/reply-presets`.
 * [session] is set once in [au.screentime.parent.ParentApp] after sign-in. Errors are not caught here.
 */
object ServerMessages : MessagesSource {
    @Volatile
    var session: Session? = null

    private fun session(): Session = session ?: error("Not signed in")

    override suspend fun conversations(): List<Conversation> =
        session().call { getConversations().conversations.map(::conversationFrom) }

    override suspend fun conversation(kidId: String): ConversationView {
        val s = session()
        val page = s.call { getMessages(kidId = kidId, limit = 100) }
        // The server's newest-first order reversed, so two messages in one instant keep their order.
        val messages = page.messages.map(::chatMessageFrom).reversed()
        val oldest = messages.firstOrNull()?.createdAt
        val notes = if (oldest == null) {
            emptyList()
        } else {
            s.call { getEvents(kidId = kidId, kind = "grant.added", limit = 50) }.events
                .filter { Instant.parse(it.at) >= Instant.parse(oldest) }
                .mapNotNull(::grantNote)
                .sortedBy { Instant.parse(it.at) }
        }
        return ConversationView(messages, notes, page.nextBefore)
    }

    override suspend fun older(kidId: String, before: String): ConversationView {
        val page = session().call { getMessages(kidId = kidId, before = before, limit = 100) }
        return ConversationView(page.messages.map(::chatMessageFrom).reversed(), emptyList(), page.nextBefore)
    }

    override suspend fun send(id: String, kidId: String, body: String, question: Boolean): ChatMessage =
        session().call {
            postMessages(ParentMessageCreate(id = id, kidId = kidId, body = body.trim(), question = question))
        }.let(::chatMessageFrom)

    override suspend fun markSeen(kidId: String): Int =
        session().call { postKidsMessagesSeen(kidId) }.seen

    override suspend fun replyPresets(): List<String> =
        session().call { getFamilyReplyPresets() }.map { it.text }

    override suspend fun saveReplyPresets(texts: List<String>): List<String> =
        session().call {
            putFamilyReplyPresets(ReplyPresetsPut(presets = texts.map { ReplyPresetsPutPresetsItem(it) }))
        }.map { it.text }
}

/** Maps one message from the API to the conversation's [ChatMessage]. */
fun chatMessageFrom(m: KidMessage): ChatMessage = ChatMessage(
    id = m.id,
    kidId = m.kidId,
    kidName = m.kidName,
    sender = m.sender.wire,
    deviceName = m.deviceName,
    byName = m.byName,
    body = m.body,
    presetId = m.presetId,
    question = m.question,
    answerTo = m.answerTo,
    answer = m.answer,
    createdAt = m.createdAt,
    seenAt = m.seenAt,
    seenByName = m.seenByName,
    readAt = m.readAt,
)

/** Maps one row of `GET /v1/conversations` to the Messages tab's [Conversation]. */
fun conversationFrom(c: ApiConversation): Conversation = Conversation(
    kidId = c.kidId,
    kidName = c.kidName,
    kidKind = c.kidKind.wire,
    last = chatMessageFrom(c.last),
    unseen = c.unseen,
)

/**
 * A `grant.added` event as a note between the messages, in the web's words: "Mum added 15m of Phone",
 * "Dad took away 30m of Screens", "Mum locked Phone". Null for an event of another kind.
 */
fun grantNote(e: EventItem): ConversationNote? {
    if (e.kind != "grant.added") return null
    val by = e.payload["byName"]?.jsonPrimitive?.contentOrNull ?: "A parent"
    val minutes = e.payload["minutes"]?.jsonPrimitive?.intOrNull ?: 0
    val label = when (e.payload["pool"]?.jsonPrimitive?.contentOrNull) {
        "phone" -> "Phone"
        "screens" -> "Screens"
        else -> "Time"
    }
    val text = if (e.payload["lockNow"]?.jsonPrimitive?.booleanOrNull == true) {
        "$by locked $label"
    } else {
        val size = abs(minutes)
        val amount = if (size >= 60) "${size / 60}h ${"%02d".format(size % 60)}m" else "${size}m"
        if (minutes >= 0) "$by added $amount of $label" else "$by took away $amount of $label"
    }
    return ConversationNote(e.id, e.at, text)
}

package au.screentime.parent.inbox

import au.screentime.core.model.api.KidKind
import au.screentime.core.model.api.TodayKid
import au.screentime.parent.kids.poolLabel
import au.screentime.parent.kids.poolsShown
import au.screentime.parent.today.poolView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Messages both ways (docs/SPEC.md §12.13, Q45): one conversation per kid or shared device, shared by every parent.
 * Kids write from any of their devices, locked or not; parents reply from Waiting for you, the notification or the
 * conversation, start a message from Today, or ask a Yes / No question.
 */

// ---- The seam: the types and where they come from. The card moves the types to the generated client (the shape of
// GET /v1/messages, GET /v1/conversations) and gives Messages.source a real MessagesSource. ----

/** One message, either way. The shape of `GET /v1/messages` (docs/SPEC.md §9.2). */
data class ChatMessage(
    val id: String,
    val kidId: String,
    val kidName: String,
    /** `kid` or `parent`. */
    val sender: String,
    /** The kid's device; null for a parent's message. */
    val deviceName: String?,
    /** The parent who wrote it; null for a kid's message. */
    val byName: String?,
    val body: String,
    val presetId: String?,
    /** A parent's Yes / No question. */
    val question: Boolean,
    /** The question a kid's "Yes" or "No" answers. */
    val answerTo: String?,
    /** On a question: the kid's answer, or null while it is open. */
    val answer: String?,
    val createdAt: String,
    /** A kid message: when a parent saw it. */
    val seenAt: String?,
    val seenByName: String?,
    /** A parent message: when one of the kid's devices showed it. */
    val readAt: String?,
) {
    val fromKid: Boolean get() = sender == "kid"
}

/** One row of the Messages tab. The shape of `GET /v1/conversations`. */
data class Conversation(
    val kidId: String,
    val kidName: String,
    /** `kid` or `shared`. */
    val kidKind: String,
    val last: ChatMessage,
    /** The kid's messages no parent has seen yet. */
    val unseen: Int,
)

/** A grant or lock-now shown between the messages, read from the events. */
data class ConversationNote(val id: String, val at: String, val text: String)

/**
 * One kid's conversation, oldest first, with the grants of the same days. [olderBefore] is the cursor for the page
 * before the oldest message shown; null when nothing older is left.
 */
data class ConversationView(
    val messages: List<ChatMessage>,
    val notes: List<ConversationNote>,
    val olderBefore: String? = null,
)

/**
 * Where messages come from. The real one calls `GET /v1/conversations`, `GET /v1/messages?kidId=` (and the kid's
 * `grant.added` events), `POST /v1/messages`, `POST /v1/kids/{kidId}/messages/seen` and `GET / PUT
 * /v1/family/reply-presets`. Each call throws when the server or the network fails.
 */
interface MessagesSource {
    suspend fun conversations(): List<Conversation>

    suspend fun conversation(kidId: String): ConversationView

    /** The page before [before] (a message id), oldest first, with no notes: Show older. */
    suspend fun older(kidId: String, before: String): ConversationView

    /** Sends a parent's message; [id] is made once per attempt, so a retry is not sent twice. */
    suspend fun send(id: String, kidId: String, body: String, question: Boolean): ChatMessage

    /** Every unseen message of [kidId] is seen, for the whole family. Returns how many it marked. */
    suspend fun markSeen(kidId: String): Int

    suspend fun replyPresets(): List<String>

    suspend fun saveReplyPresets(texts: List<String>): List<String>
}

/** The app's one [MessagesSource]. */
object Messages {
    var source: MessagesSource = ServerMessages
}

// ---- Pure helpers, kept when the fake goes. ----

/**
 * The newest page fetched again, with the older messages already shown kept above it (docs/SPEC.md §12.13): a refresh
 * never throws away what Show older loaded, and the cursor stays at the oldest message loaded.
 */
fun mergeNewest(current: ConversationView?, newest: ConversationView): ConversationView {
    if (current == null || current.messages.isEmpty()) return newest
    val oldestNew = newest.messages.firstOrNull()?.let { Instant.parse(it.createdAt) } ?: return current.copy(notes = newest.notes)
    val ids = newest.messages.mapTo(HashSet()) { it.id }
    val kept = current.messages.filter { it.id !in ids && Instant.parse(it.createdAt) <= oldestNew }
    if (kept.isEmpty()) return newest
    return ConversationView(kept + newest.messages, newest.notes, current.olderBefore)
}

/** [older] (a page from Show older) put above what is shown, with its cursor. */
fun withOlder(current: ConversationView, older: ConversationView): ConversationView {
    val ids = current.messages.mapTo(HashSet()) { it.id }
    return current.copy(
        messages = older.messages.filter { it.id !in ids } + current.messages,
        olderBefore = older.olderBefore,
    )
}

/** Parents' quick replies a new family starts with (docs/SPEC.md §6.1 reply_presets). */
val DEFAULT_REPLY_PRESETS = listOf("OK", "Calling now", "On my way", "Dinner's ready", "Time to wrap up", "Love you")

/** Waiting for you and the notification offer this many quick replies. */
const val QUICK_REPLIES_SHOWN = 3

/** A message is 1 to 160 characters after trimming, both ways. */
const val MESSAGE_MAX_LENGTH = 160

/** Whether [body] can be sent. */
fun canSend(body: String): Boolean = body.trim().length in 1..MESSAGE_MAX_LENGTH

/** Newest message first. */
fun sortConversations(list: List<Conversation>): List<Conversation> =
    list.sortedByDescending { Instant.parse(it.last.createdAt) }

/** How many kids have messages no parent has seen: the Messages tab's count and the Inbox badge. */
fun unseenKids(list: List<Conversation>): Int = list.count { it.unseen > 0 }

/** "Dad: Calling now · Seen", "Can you call me? Bus is late", "Mum asked: Did you put the bins out?". */
fun lastLine(m: ChatMessage): String {
    if (m.fromKid) return m.body
    val who = m.byName ?: "A parent"
    val text = if (m.question) "$who asked: ${m.body}" else "$who: ${m.body}"
    return if (m.readAt != null) "$text · Seen" else text
}

/** The conversation's day headings: "Today", "Yesterday", then "Mon 23 Nov", in the family time zone. */
fun messageDay(at: String, now: Instant, zone: ZoneId): String {
    val day = Instant.parse(at).atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    return when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH).format(day)
    }
}

/** One line of the conversation: a day heading, a message or a grant. */
sealed interface ConversationItem {
    val key: String

    data class Day(val text: String) : ConversationItem {
        override val key get() = "day-$text"
    }

    data class Item(val message: ChatMessage) : ConversationItem {
        override val key get() = message.id
    }

    data class Note(val note: ConversationNote) : ConversationItem {
        override val key get() = "note-${note.id}"
    }
}

/** The conversation in time order, a heading before each new day, grants between the messages. */
fun conversationItems(view: ConversationView, now: Instant, zone: ZoneId): List<ConversationItem> {
    val merged = view.messages.map { Instant.parse(it.createdAt) to ConversationItem.Item(it) } +
        view.notes.map { Instant.parse(it.at) to ConversationItem.Note(it) }
    val out = mutableListOf<ConversationItem>()
    var lastDay: String? = null
    for ((at, item) in merged.sortedBy { it.first }) {
        val day = messageDay(at.toString(), now, zone)
        if (day != lastDay) {
            out += ConversationItem.Day(day)
            lastDay = day
        }
        out += item
    }
    return out
}

/**
 * The small line under a message (docs/SPEC.md §12.13): a kid's "3:42 pm · Pixel 7", a parent's
 * "You · 3:44 pm · Seen 3:44 pm" or "Mum · 3:12 pm". [me] is the signed-in parent's name.
 */
fun metaLine(m: ChatMessage, me: String, zone: ZoneId): String {
    val time = timeOfDay(Instant.parse(m.createdAt), zone)
    if (m.fromKid) {
        return listOfNotNull(time, m.deviceName, if (m.presetId != null) "from a preset" else null).joinToString(" · ")
    }
    val who = if (m.byName == me) "You" else m.byName ?: "A parent"
    val seen = m.readAt?.let { "Seen ${timeOfDay(Instant.parse(it), zone)}" }
    return listOfNotNull(who, time, seen).joinToString(" · ")
}

/** "Alex said Yes", "Waiting for an answer", or null for a plain message. */
fun answerLine(m: ChatMessage, kidName: String): String? = when {
    !m.question -> null
    m.answer != null -> "$kidName said ${m.answer}"
    else -> "Waiting for an answer"
}

/** The conversation's status line, in Today's words: "Phone locked · Screens 45m left"; null before Today loads. */
fun kidStatusLine(kid: TodayKid?): String? {
    kid ?: return null
    val shared = kid.kind == KidKind.SHARED
    return poolsShown(kid.pools, shared).joinToString(" · ") { pool ->
        val name = poolLabel(pool.pool, shared)
        if (pool.locked) "$name locked" else "$name ${poolView(pool).status}"
    }
}

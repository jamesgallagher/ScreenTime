package au.screentime.kid.messages

import android.content.Context
import au.screentime.kid.ask.SendResult
import au.screentime.kid.ask.Sender
import au.screentime.kid.ask.withApi
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/*
 * Messages both ways on the kid's device (docs/SPEC.md §12.13, Q45): one conversation with Mum and Dad, on every
 * device of the kid, locked or not. A parent's newest unread message shows as a card on the main screen and the
 * block screen; **Messages** opens the whole conversation.
 */

// ---- The seam: the type and where it comes from. The card moves the type to the generated client (the shape of
// GET /v1/device/messages) and gives KidMessages.source a real KidMessagesSource. ----

/** One message, either way. The shape of `GET /v1/device/messages` (docs/SPEC.md §9.3). */
data class KidChatMessage(
    val id: String,
    /** `kid` or `parent`. */
    val sender: String,
    /** The parent who wrote it; null for the kid's own. */
    val byName: String?,
    /** The kid's device it was sent from; null for a parent's. */
    val deviceName: String?,
    val body: String,
    /** A parent's Yes / No question. */
    val question: Boolean,
    /** The question this "Yes" or "No" answers. */
    val answerTo: String?,
    /** On a question: the kid's answer ("Yes" or "No"), or null while it is open. */
    val answer: String?,
    val createdAt: String,
    /** The kid's message: the parent who saw it. */
    val seenByName: String?,
    /** A parent's message: when one of the kid's devices showed it. */
    val readAt: String?,
) {
    val fromParent: Boolean get() = sender == "parent"
}

/**
 * Where the kid's conversation comes from. The real one keeps [messages] from `GET /v1/device/messages` (fetched on
 * `messages_changed` and when the snapshot's `unreadMessages` changes), sends with `POST /v1/device/messages`, and
 * calls `POST /v1/device/messages/read` and `POST /v1/device/messages/{id}/answer`.
 */
interface KidMessagesSource {
    /** The whole conversation, oldest first. */
    val messages: StateFlow<List<KidChatMessage>>

    /** The kid's own words or a preset. [id] is made once per attempt, so a retry is not sent twice. */
    suspend fun send(context: Context, id: String, body: String, presetId: String?): SendResult

    /** These parent messages were on screen. */
    suspend fun read(context: Context, ids: List<String>)

    /** One tap on Yes or No under a question. */
    suspend fun answer(context: Context, questionId: String, id: String, yes: Boolean): SendResult
}

/** The app's one [KidMessagesSource]. Until the card wires it, it is [FakeKidMessages]. */
object KidMessages {
    var source: KidMessagesSource = FakeKidMessages
}

/**
 * The made-up [KidMessagesSource] (docs/SPEC.md §12.13). The kid's own messages really go to the parents, through
 * the route CARD-035 built; what parents send, reading and answering stay on this device. It starts with a short
 * example conversation from the family's first parent, so the card and the screens have something to show.
 */
object FakeKidMessages : KidMessagesSource {
    private val list = MutableStateFlow<List<KidChatMessage>>(emptyList())
    override val messages: StateFlow<List<KidChatMessage>> = list.asStateFlow()
    private var seeded = false

    /** Adds the example conversation once, with the family's parents' names. */
    fun seed(parentNames: List<String>) {
        if (seeded || parentNames.isEmpty()) return
        seeded = true
        val first = parentNames.first()
        val now = Instant.now()
        fun ago(minutes: Long) = now.minusSeconds(minutes * 60).toString()
        list.value = listOf(
            KidChatMessage("ex-1", "kid", null, "Phone", "Can I have more time?", false, null, null, ago(70), first, null),
            KidChatMessage("ex-2", "parent", first, null, "Homework first, then yes", false, null, null, ago(68), null, ago(67)),
            KidChatMessage("ex-3", "parent", first, null, "Did you put the bins out?", true, null, null, ago(9), null, null),
            KidChatMessage("ex-4", "parent", first, null, "Dinner in 10 minutes x", false, null, null, ago(2), null, null),
        )
    }

    override suspend fun send(context: Context, id: String, body: String, presetId: String?): SendResult {
        val result = withApi(context, SendResult.FAILED) { Sender(it).message(id, body, presetId) }
        if (result == SendResult.SENT && list.value.none { it.id == id }) {
            list.value = list.value + KidChatMessage(id, "kid", null, null, body.trim(), false, null, null, Instant.now().toString(), null, null)
        }
        return result
    }

    override suspend fun read(context: Context, ids: List<String>) {
        val now = Instant.now().toString()
        list.value = list.value.map { if (it.id in ids && it.fromParent && it.readAt == null) it.copy(readAt = now) else it }
    }

    override suspend fun answer(context: Context, questionId: String, id: String, yes: Boolean): SendResult {
        val word = if (yes) "Yes" else "No"
        val question = list.value.find { it.id == questionId } ?: return SendResult.FAILED
        if (question.answer != null) return SendResult.SENT
        val now = Instant.now().toString()
        list.value = list.value.map { if (it.id == questionId) it.copy(answer = word, readAt = it.readAt ?: now) else it } +
            KidChatMessage(id, "kid", null, null, word, false, questionId, null, now, null, null)
        return SendResult.SENT
    }
}

// ---- Pure helpers, kept when the fake goes. ----

/** The kid's one-tap answer to a parent's message (docs/SPEC.md §12.13). */
const val OK_THANKS = "OK, thanks"

/**
 * The parent message on the card on the main screen and the block screen: the newest question nobody answered, or
 * the last message of the conversation when a parent wrote it, whichever is newer; never one the kid closed
 * ([closed]). Being on the card counts as read, but it stays until the kid answers, opens Messages or closes it.
 */
fun cardMessage(messages: List<KidChatMessage>, closed: Set<String>): KidChatMessage? {
    val open = messages.lastOrNull { it.fromParent && it.question && it.answer == null && it.id !in closed }
    val last = messages.lastOrNull()?.takeIf { it.fromParent && it.id !in closed }
    return listOfNotNull(open, last).maxByOrNull { Instant.parse(it.createdAt) }
}

/** The cards the kid closed (×, **OK, thanks**, or opening Messages), for as long as the app runs. */
object ClosedCards {
    val ids = MutableStateFlow<Set<String>>(emptySet())

    fun close(vararg id: String) {
        ids.value = ids.value + id
    }
}

/** Parent messages not read yet: the number on **Messages**. */
fun unreadCount(messages: List<KidChatMessage>): Int = messages.count { it.fromParent && it.readAt == null }

/** "MUM IS ASKING". */
fun askingLabel(byName: String?): String = "${(byName ?: "Mum or Dad").uppercase(Locale.ENGLISH)} IS ASKING"

/** The small line under a message on the kid's device: "Mum · 8:46 pm", "8:47 pm · Seen by Dad". */
fun kidMetaLine(m: KidChatMessage, zone: ZoneId): String {
    val time = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH).format(Instant.parse(m.createdAt).atZone(zone)).lowercase()
    return if (m.fromParent) {
        "${m.byName ?: "Mum or Dad"} · $time"
    } else {
        listOfNotNull(time, m.seenByName?.let { "Seen by $it" }).joinToString(" · ")
    }
}

/** "You said Yes" under an answered question. */
fun answeredLine(m: KidChatMessage): String? = if (m.question && m.answer != null) "You said ${m.answer}" else null

/** "Dad · just now", "Dad · 3 min ago", then the time, for the reply card. */
fun cardWhen(m: KidChatMessage, now: Instant, zone: ZoneId): String {
    val minutes = (now.epochSecond - Instant.parse(m.createdAt).epochSecond) / 60
    val ago = when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        else -> DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH).format(Instant.parse(m.createdAt).atZone(zone)).lowercase()
    }
    return "${m.byName ?: "Mum or Dad"} · $ago"
}

/** Which avatar colour a parent gets: their place in the family's list, after teal and violet (the kids' first two). */
fun parentColorIndex(name: String?, parentNames: List<String>): Int {
    val i = parentNames.indexOf(name)
    return 2 + (if (i < 0) 0 else i) % 6
}

/** Asks the screen's **Messages** to open: the card's Reply, or a tapped notification. */
object OpenMessages {
    val asked = MutableStateFlow(0)

    fun open() {
        asked.value += 1
    }
}

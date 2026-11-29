package au.screentime.parent.inbox

import au.screentime.core.model.api.KidKind
import au.screentime.parent.auth.Session
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The made-up [MessagesSource] until the card wires the real one (docs/SPEC.md §12.13). It reads the family's real
 * kids and their real messages (read only), keeps what a parent sends in memory (nothing reaches the server or a
 * kid), and adds a short example conversation for the first kid so every screen has something to show.
 * [session] and [me] are set by [MessagesViewModel] once the parent is signed in.
 */
object FakeMessages : MessagesSource {
    var session: Session? = null
    var me: String = "You"

    private val lock = Mutex()
    private var loaded = false
    private val kids = mutableListOf<Triple<String, String, String>>() // id, name, kind
    private val messages = mutableListOf<ChatMessage>()
    private var presets = DEFAULT_REPLY_PRESETS

    private suspend fun ensure() {
        if (loaded) return
        val s = session ?: error("Not signed in")
        val list = s.call { getKids() }
        val real = runCatching { s.call { getMessages(limit = 100) }.messages }.getOrDefault(emptyList())
        kids.clear()
        list.forEach { kids += Triple(it.id, it.name, if (it.kind == KidKind.SHARED) "shared" else "kid") }
        messages.clear()
        messages += example()
        messages += real.map {
            ChatMessage(
                id = it.id,
                kidId = it.kidId,
                kidName = it.kidName,
                sender = "kid",
                deviceName = it.deviceName,
                byName = null,
                body = it.body,
                presetId = it.presetId,
                question = false,
                answerTo = null,
                answer = null,
                createdAt = it.createdAt,
                seenAt = it.seenAt,
                seenByName = it.seenByName,
                readAt = null,
            )
        }
        loaded = true
    }

    private fun example(): List<ChatMessage> {
        val kid = kids.firstOrNull { it.third == "kid" } ?: kids.firstOrNull() ?: return emptyList()
        val other = if (me == "Mum") "Dad" else "Mum"
        val now = Instant.now()
        fun ago(minutes: Long) = now.minusSeconds(minutes * 60).toString()
        fun kidSays(n: Int, minutes: Long, body: String, seenBy: String?, answerTo: String? = null) = ChatMessage(
            id = "00000000-0000-4000-8000-00000000a00$n",
            kidId = kid.first,
            kidName = kid.second,
            sender = "kid",
            deviceName = "Phone",
            byName = null,
            body = body,
            presetId = null,
            question = false,
            answerTo = answerTo,
            answer = null,
            createdAt = ago(minutes),
            seenAt = seenBy?.let { ago(minutes - 1) },
            seenByName = seenBy,
            readAt = null,
        )
        fun parentSays(n: Int, minutes: Long, by: String, body: String, question: Boolean = false, answer: String? = null) =
            ChatMessage(
                id = "00000000-0000-4000-8000-00000000a00$n",
                kidId = kid.first,
                kidName = kid.second,
                sender = "parent",
                deviceName = null,
                byName = by,
                body = body,
                presetId = null,
                question = question,
                answerTo = null,
                answer = answer,
                createdAt = ago(minutes),
                seenAt = null,
                seenByName = null,
                readAt = ago(minutes - 1),
            )
        return listOf(
            kidSays(1, 70, "Can I have more time?", other),
            parentSays(2, 68, other, "Homework first, then yes"),
            parentSays(3, 40, me, "Did you put the bins out?", question = true, answer = "Yes"),
            kidSays(4, 38, "Yes", me, answerTo = "00000000-0000-4000-8000-00000000a003"),
            kidSays(5, 6, "Can you call me? Bus is late", null),
        )
    }

    override suspend fun conversations(): List<Conversation> = lock.withLock {
        ensure()
        val list = kids.mapNotNull { (id, name, kind) ->
            val mine = messages.filter { it.kidId == id }.sortedBy { Instant.parse(it.createdAt) }
            val last = mine.lastOrNull() ?: return@mapNotNull null
            Conversation(id, name, kind, last, mine.count { it.fromKid && it.seenAt == null })
        }
        sortConversations(list)
    }

    override suspend fun conversation(kidId: String): ConversationView = lock.withLock {
        ensure()
        val mine = messages.filter { it.kidId == kidId }.sortedBy { Instant.parse(it.createdAt) }
        ConversationView(mine, emptyList())
    }

    override suspend fun send(id: String, kidId: String, body: String, question: Boolean): ChatMessage = lock.withLock {
        ensure()
        messages.find { it.id == id }?.let { return@withLock it }
        val name = kids.find { it.first == kidId }?.second ?: "Kid"
        val m = ChatMessage(
            id = id,
            kidId = kidId,
            kidName = name,
            sender = "parent",
            deviceName = null,
            byName = me,
            body = body.trim(),
            presetId = null,
            question = question,
            answerTo = null,
            answer = null,
            createdAt = Instant.now().toString(),
            seenAt = null,
            seenByName = null,
            readAt = null,
        )
        messages += m
        seenLocked(kidId)
        m
    }

    override suspend fun markSeen(kidId: String): Int = lock.withLock {
        ensure()
        seenLocked(kidId)
    }

    private fun seenLocked(kidId: String): Int {
        val now = Instant.now().toString()
        var count = 0
        messages.replaceAll {
            if (it.kidId == kidId && it.fromKid && it.seenAt == null) {
                count++
                it.copy(seenAt = now, seenByName = me)
            } else {
                it
            }
        }
        return count
    }

    override suspend fun replyPresets(): List<String> = presets

    override suspend fun saveReplyPresets(texts: List<String>): List<String> {
        presets = texts.map { it.trim() }
        return presets
    }

    /** After a sign-out: forget everything. */
    fun clear() {
        loaded = false
        kids.clear()
        messages.clear()
        presets = DEFAULT_REPLY_PRESETS
        session = null
    }

    /** A new id for a message the parent is about to send. */
    fun newId(): String = UUID.randomUUID().toString()
}

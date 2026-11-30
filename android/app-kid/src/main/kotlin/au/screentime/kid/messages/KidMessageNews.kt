package au.screentime.kid.messages

import au.screentime.kid.ask.SendResult
import java.time.Duration
import java.time.Instant

/*
 * What a fetch changed (docs/SPEC.md §12.13): which parent messages are new, whether the phone should buzz for them,
 * and which of the notifications already shown are finished. Pure, so the rules can be tested without a device.
 */

/**
 * The parent messages in [after] that were not in [before] (by id), oldest first. Empty at the first fetch after a
 * start, so a notification and a buzz never fire for the whole conversation the app opens with.
 */
fun newParentMessages(
    before: List<KidChatMessage>,
    after: List<KidChatMessage>,
    firstFetch: Boolean,
): List<KidChatMessage> {
    if (firstFetch) return emptyList()
    val seen = before.mapTo(HashSet()) { it.id }
    return after.filter { it.fromParent && it.id !in seen }.sortedBy { Instant.parse(it.createdAt) }
}

/** How far back a start still shows a parent's unread message as a notification (docs/SPEC.md §12.13). */
val MISSED_WINDOW: Duration = Duration.ofHours(12)

/**
 * The parent messages a start should still show: unread, from the last [MISSED_WINDOW] before [now], and not already on
 * screen as a notification (by its `msg:<id>` tag in [activeTags]), oldest first. A message sent while the phone was
 * off or the app was stopped is not lost; one already showing is not shown again.
 */
fun missedParentMessages(after: List<KidChatMessage>, now: Instant, activeTags: List<String?>): List<KidChatMessage> {
    val showing = activeTags.filterNotNull().toSet()
    val since = now.minus(MISSED_WINDOW)
    return after
        .filter { it.fromParent && it.readAt == null && "msg:${it.id}" !in showing && Instant.parse(it.createdAt) >= since }
        .sortedBy { Instant.parse(it.createdAt) }
}

/** A Reply, Yes or No from a notification went: sent, or already stored. Anything else tells the kid it did not. */
fun actionWent(result: SendResult): Boolean = result == SendResult.SENT || result == SendResult.ALREADY_ASKED

/** The words of the notification that says a reply from a notification did not go. */
fun notSentText(words: String): String = "Your reply “$words” didn't send. Open Screen Time and try again."

/**
 * A locked phone buzzes once for a parent's new message. Only a phone, only while blocked, and only when the screen
 * is on (a tablet, an unlocked device and a sleeping screen stay quiet; the notification or the card shows instead).
 */
fun shouldBuzz(form: String, blocked: Boolean, screenOn: Boolean, fresh: List<KidChatMessage>): Boolean =
    form == "phone" && blocked && screenOn && fresh.isNotEmpty()

/**
 * The `msg:<id>` notification tags to cancel: the message has `readAt` set (read here, on another device, or
 * answered) or is no longer in the conversation. Nulls and every other tag (`waiting:…`, `grant`) are ignored.
 */
fun notificationsToCancel(active: List<String?>, messages: List<KidChatMessage>): List<String> {
    val byId = messages.associateBy { it.id }
    return active.filterNotNull().mapNotNull { tag ->
        if (!tag.startsWith("msg:")) return@mapNotNull null
        val message = byId[tag.removePrefix("msg:")]
        if (message == null || message.readAt != null) tag else null
    }
}

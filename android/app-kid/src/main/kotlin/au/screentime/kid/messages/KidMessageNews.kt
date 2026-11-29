package au.screentime.kid.messages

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

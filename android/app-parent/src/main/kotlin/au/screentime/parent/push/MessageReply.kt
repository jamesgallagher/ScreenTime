package au.screentime.parent.push

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import au.screentime.core.model.api.EventItem
import au.screentime.parent.ParentApp
import au.screentime.parent.R
import au.screentime.parent.inbox.FakeMessages
import au.screentime.parent.inbox.InboxNews
import au.screentime.parent.inbox.Messages
import au.screentime.parent.inbox.QUICK_REPLIES_SHOWN
import java.util.UUID
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The extra a tapped message notification carries to the app, so it opens that kid's conversation. */
const val EXTRA_OPEN_KID = "au.screentime.parent.OPEN_KID"

private const val ACTION_REPLY = "au.screentime.parent.MESSAGE_REPLY"
private const val ACTION_GOT_IT = "au.screentime.parent.MESSAGE_GOT_IT"
private const val EXTRA_TAG = "au.screentime.parent.TAG"
private const val EXTRA_KID_ID = "au.screentime.parent.KID_ID"
private const val EXTRA_MESSAGE_ID = "au.screentime.parent.MESSAGE_ID"
private const val KEY_REPLY = "reply"

/** The quick replies offered in the notification: the family's first three, kept from the last load. */
object ReplyChoices {
    @Volatile
    var presets: List<String> = au.screentime.parent.inbox.DEFAULT_REPLY_PRESETS
}

/**
 * A kid's message notification gets Reply (Android's inline reply, the first three quick replies as its choices)
 * and Got it (docs/SPEC.md §12.13, P4). An Android notification shows at most three actions, so the quick replies
 * are the reply's choices, never buttons. Both need the phone unlocked.
 */
fun addMessageActions(context: Context, builder: Notification.Builder, e: EventItem, tag: String) {
    val kidId = e.kidId ?: return
    val messageId = (e.payload["messageId"] as? JsonPrimitive)?.content ?: return
    fun intent(action: String) = Intent(context, MessageReplyReceiver::class.java)
        .setAction(action)
        .putExtra(EXTRA_TAG, tag)
        .putExtra(EXTRA_KID_ID, kidId)
        .putExtra(EXTRA_MESSAGE_ID, messageId)
    val remote = RemoteInput.Builder(KEY_REPLY)
        .setLabel("Reply to ${e.kidName ?: "your kid"}")
        .setChoices(ReplyChoices.presets.take(QUICK_REPLIES_SHOWN).toTypedArray())
        .build()
    // Mutable, so Android can put the typed words in; the receiver is the app's own and not exported.
    val reply = PendingIntent.getBroadcast(
        context,
        tag.hashCode(),
        intent(ACTION_REPLY),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val gotIt = PendingIntent.getBroadcast(
        context,
        tag.hashCode() + 1,
        intent(ACTION_GOT_IT),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val icon = Icon.createWithResource(context, R.drawable.ic_send)
    builder.addAction(
        Notification.Action.Builder(icon, "Reply", reply)
            .addRemoteInput(remote)
            .setAuthenticationRequired(true)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .build(),
    )
    builder.addAction(
        Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_inbox), "Got it", gotIt)
            .setAuthenticationRequired(true)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .build(),
    )
}

/** Sends a reply typed or picked in a message notification, or says Got it, then updates the notification. */
class MessageReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val tag = intent.getStringExtra(EXTRA_TAG) ?: return
        val kidId = intent.getStringExtra(EXTRA_KID_ID) ?: return
        val messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()?.trim()
        val manager = context.getSystemService(NotificationManager::class.java)
        val id = tag.removePrefix("waiting:").hashCode()
        val session = (context.applicationContext as ParentApp).session
        val pending = goAsync()
        scope.launch {
            try {
                FakeMessages.session = session
                val words = when (intent.action) {
                    ACTION_REPLY -> {
                        if (text.isNullOrEmpty()) return@launch
                        Messages.source.send(UUID.randomUUID().toString(), kidId, text.take(160), question = false)
                        "Replied · $text"
                    }
                    ACTION_GOT_IT -> {
                        session.call { postMessagesSeen(messageId) }
                        null
                    }
                    else -> null
                }
                InboxNews.bump()
                if (words == null) {
                    manager.cancel(tag, id)
                } else {
                    // Android wants the notification updated after an inline reply, or it keeps spinning.
                    val done = Notification.Builder(context, CHANNEL_REQUESTS)
                        .setSmallIcon(R.drawable.ic_inbox)
                        .setContentTitle(words)
                        .setOnlyAlertOnce(true)
                        .setTimeoutAfter(4_000)
                        .build()
                    manager.notify(tag, id, done)
                    delay(4_000)
                    manager.cancel(tag, id)
                }
            } catch (e: Exception) {
                val failed = Notification.Builder(context, CHANNEL_REQUESTS)
                    .setSmallIcon(R.drawable.ic_inbox)
                    .setContentTitle("That didn't send")
                    .setContentText("Open Screen Time and try again.")
                    .setOnlyAlertOnce(true)
                    .build()
                manager.notify(tag, id, failed)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

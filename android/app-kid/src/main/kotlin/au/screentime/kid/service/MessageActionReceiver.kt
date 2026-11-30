package au.screentime.kid.service

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import au.screentime.kid.ask.MAX_TEXT
import au.screentime.kid.ask.SendResult
import au.screentime.kid.messages.KidMessages
import au.screentime.kid.messages.actionWent
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The extra a message notification's action carries: its tag (`msg:<id>`), so the notification can be cancelled. */
const val EXTRA_TAG = "au.screentime.kid.MESSAGE_TAG"

/** The extra a message notification's action carries: the message it answers. */
const val EXTRA_MESSAGE_ID = "au.screentime.kid.MESSAGE_ID"

/**
 * Reply, **Yes** and **No** in a parent message's notification (docs/SPEC.md §12.13). The parent message counts as
 * read, and the words go through the same [KidMessages.source] as the screens. The receiver is the app's own and not
 * exported: only its notification sends these.
 */
class MessageActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val tag = intent.getStringExtra(EXTRA_TAG) ?: return
        val messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: return
        val pending = goAsync()
        scope.launch {
            try {
                KidMessages.source.read(context, listOf(messageId))
                var words = ""
                val result = when (intent.action) {
                    ACTION_REPLY -> {
                        val text = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(KEY_REPLY)?.toString()?.trim()
                        if (text.isNullOrEmpty()) return@launch
                        words = text.take(MAX_TEXT)
                        KidMessages.source.send(context, UUID.randomUUID().toString(), words, null)
                    }
                    ACTION_YES, ACTION_NO -> {
                        words = if (intent.action == ACTION_YES) "Yes" else "No"
                        KidMessages.source.answer(
                            context,
                            messageId,
                            UUID.randomUUID().toString(),
                            yes = intent.action == ACTION_YES,
                        )
                    }
                    else -> SendResult.SENT
                }
                // A reply that did not go must not vanish: the notification says so, in place of the message's
                // (docs/SPEC.md §12.13). Android also wants an inline reply's notification updated, never left spinning.
                if (actionWent(result)) {
                    Notifier(context).cancelMessage(tag)
                } else {
                    Log.w(TAG, "Message action ${intent.action} did not go: $result")
                    Notifier(context).showNotSent(tag, words)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Message action ${intent.action} failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REPLY = "au.screentime.kid.MESSAGE_REPLY"
        const val ACTION_YES = "au.screentime.kid.MESSAGE_YES"
        const val ACTION_NO = "au.screentime.kid.MESSAGE_NO"

        /** The key Android puts the typed words under. */
        const val KEY_REPLY = "reply"

        private const val TAG = "MessageAction"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

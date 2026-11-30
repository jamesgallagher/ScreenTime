package au.screentime.parent.inbox

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import au.screentime.core.model.api.ApiException
import au.screentime.core.model.api.Kid
import au.screentime.parent.ParentApp
import au.screentime.parent.auth.SignedOutException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** The Messages tab's state. [conversations] is null until the first answer; [open] is the conversation on screen. */
data class MessagesState(
    val conversations: List<Conversation>? = null,
    /** Every kid and shared device that is not archived, for the avatars and New message. */
    val kids: List<Kid> = emptyList(),
    val open: String? = null,
    val view: ConversationView? = null,
    val presets: List<String> = DEFAULT_REPLY_PRESETS,
    val sending: Boolean = false,
    /** Show older is fetching the page before the oldest message. */
    val loadingOlder: Boolean = false,
    val error: String? = null,
    /** A send that did not work, under the field. */
    val sendError: String? = null,
)

/** Something asked for a conversation to open: Today's message button, Waiting for you, a notification. */
object MessagesNews {
    /** The kid to open, with a counter so the same kid twice still opens. */
    val open = MutableStateFlow<Pair<Int, String>?>(null)

    fun open(kidId: String) {
        open.value = (open.value?.first ?: 0) + 1 to kidId
    }
}

/** Inbox › Messages and the conversation (docs/SPEC.md §12.13). */
class MessagesViewModel(app: Application) : AndroidViewModel(app) {
    private val session = getApplication<ParentApp>().session

    var state by mutableStateOf(MessagesState())
        private set

    /** One id per attempt, so a retry after an error is not sent twice; a new body gets a new id. */
    private var attemptId = UUID.randomUUID().toString()
    private var attemptBody: String? = null

    /**
     * The kid whose conversation is on screen right now (the Inbox tab showing it, the app resumed), or null. Only then
     * does a refresh mark the kid's messages seen: a conversation left open behind another tab, or with the app in the
     * background, must not say "Seen" for messages nobody looked at (docs/SPEC.md §12.13).
     */
    private var showing: String? = null

    /** The signed-in parent's name, for "You" under your own messages. */
    var me: String = "You"

    /** Load the conversation list, and the open conversation if there is one. */
    suspend fun load() {
        try {
            val kids = session.call { getKids() }
            val list = Messages.source.conversations()
            val presets = runCatching { Messages.source.replyPresets() }.getOrDefault(state.presets)
            state = state.copy(conversations = list, kids = kids, presets = presets, error = null)
            au.screentime.parent.push.ReplyChoices.presets = presets
            state.open?.let { loadOpen(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOutException) {
            // Back to sign-in.
        } catch (e: Exception) {
            state = state.copy(error = loadError(e))
        }
    }

    /** Open [kidId]'s conversation. Its messages are seen once it is on screen ([shown]). */
    fun open(kidId: String) {
        state = state.copy(open = kidId, view = if (state.open == kidId) state.view else null, sendError = null)
        viewModelScope.launch {
            loadOpen(kidId)
            runCatching { Messages.source.conversations() }.onSuccess { state = state.copy(conversations = it) }
        }
    }

    fun close() {
        state = state.copy(open = null, view = null, sendError = null)
    }

    /** [kidId]'s conversation came on screen: every message in it is now seen, for the whole family. */
    fun shown(kidId: String) {
        showing = kidId
        viewModelScope.launch {
            loadOpen(kidId)
            runCatching { Messages.source.conversations() }.onSuccess { state = state.copy(conversations = it) }
        }
    }

    /** [kidId]'s conversation left the screen (another tab, the app in the background). */
    fun hidden(kidId: String) {
        if (showing == kidId) showing = null
    }

    /** Show older: the page before the oldest message shown, kept above it. */
    fun loadOlder() {
        val kidId = state.open ?: return
        val before = state.view?.olderBefore ?: return
        if (state.loadingOlder) return
        state = state.copy(loadingOlder = true)
        viewModelScope.launch {
            try {
                val older = Messages.source.older(kidId, before)
                val view = state.view
                if (state.open == kidId && view != null) state = state.copy(view = withOlder(view, older))
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOutException) {
                // Back to sign-in.
            } catch (e: Exception) {
                state = state.copy(error = loadError(e))
            }
            state = state.copy(loadingOlder = false)
        }
    }

    private suspend fun loadOpen(kidId: String) {
        try {
            if (showing == kidId && Messages.source.markSeen(kidId) > 0) InboxNews.bump()
            val view = Messages.source.conversation(kidId)
            if (state.open == kidId) state = state.copy(view = mergeNewest(state.view, view), error = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOutException) {
            // Back to sign-in.
        } catch (e: Exception) {
            state = state.copy(error = loadError(e))
        }
    }

    /**
     * Send [body] to [kidId], from the conversation, Waiting for you or a quick reply. Returns true when it was sent.
     * Sending also marks the kid's messages seen, so Waiting for you drops them.
     */
    suspend fun send(kidId: String, body: String, question: Boolean = false): Boolean {
        if (state.sending || !canSend(body)) return false
        if (attemptBody != body) {
            attemptId = UUID.randomUUID().toString()
            attemptBody = body
        }
        state = state.copy(sending = true, sendError = null)
        var ok = false
        viewModelScope.launch {
            try {
                Messages.source.send(attemptId, kidId, body.trim(), question)
                ok = true
                attemptBody = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOutException) {
                // Back to sign-in.
            } catch (e: Exception) {
                state = state.copy(sendError = sendError(e))
            }
            state = state.copy(sending = false)
            if (ok) {
                InboxNews.bump()
                load()
            }
        }.join()
        return ok
    }

    /** Settings › Quick replies. Throws when it did not save. */
    suspend fun savePresets(texts: List<String>) {
        val saved = Messages.source.saveReplyPresets(texts)
        state = state.copy(presets = saved)
    }

    fun clear() {
        state = MessagesState()
    }

    private fun loadError(e: Exception): String =
        if (e is ApiException) "Something went wrong on the server. Pull down to try again." else "Can't reach Screen Time. Check the internet connection."

    private fun sendError(e: Exception): String = when {
        e is ApiException && e.status == 404 -> "This kid is no longer in the family."
        e is ApiException -> "That didn't send. Try again."
        else -> "Can't reach Screen Time. Check the internet connection and send again."
    }
}

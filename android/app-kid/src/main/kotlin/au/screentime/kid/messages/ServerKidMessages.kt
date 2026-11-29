package au.screentime.kid.messages

import android.content.Context
import au.screentime.core.model.api.ApiClient
import au.screentime.core.model.api.ApiException
import au.screentime.core.model.api.DeviceMessage
import au.screentime.core.model.api.MessageAnswer
import au.screentime.core.model.api.MessageAnswerAnswer
import au.screentime.core.model.api.MessagesRead
import au.screentime.kid.ask.SendResult
import au.screentime.kid.ask.Sender
import au.screentime.kid.ask.withApi
import au.screentime.kid.service.Notifier
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

/** How many messages one fetch asks for (docs/SPEC.md §12.13). */
private const val PAGE = 100

/**
 * The kid's real conversation (docs/SPEC.md §12.13): the newest page of `GET /v1/device/messages`, kept oldest
 * first; sends with `POST /v1/device/messages`; sends reads with `POST /v1/device/messages/read` and answers with
 * `POST /v1/device/messages/{id}/answer`. Every call uses this device's own token, the way [withApi] does.
 */
object ServerKidMessages : KidMessagesSource {
    private val list = MutableStateFlow<List<KidChatMessage>>(emptyList())
    override val messages: StateFlow<List<KidChatMessage>> = list.asStateFlow()

    /** One fetch at a time; a fetch asked for while one runs runs once more after it. */
    private val fetchLock = Mutex()
    private var again = false

    /** Fetches the newest page. The service calls this at start, on `messages_changed` and on a new `unreadMessages`. */
    suspend fun refresh(context: Context) {
        withApi(context, Unit) { api -> fetch(api) }
    }

    override suspend fun send(context: Context, id: String, body: String, presetId: String?): SendResult =
        withApi(context, SendResult.FAILED) { api -> sendWith(api, id, body, presetId) }

    override suspend fun read(context: Context, ids: List<String>) {
        withApi(context, Unit) { api -> readWith(api, ids) }
        // Read here: the message's notification goes now, not at the next fetch (docs/SPEC.md §12.13).
        val notifier = Notifier(context)
        notificationsToCancel(notifier.messageTags(), list.value).forEach(notifier::cancelMessage)
    }

    override suspend fun answer(context: Context, questionId: String, id: String, yes: Boolean): SendResult =
        withApi(context, SendResult.FAILED) { api -> answerWith(api, questionId, id, yes) }

    /** Runs one fetch, or queues a single extra one when a fetch is already running. */
    internal suspend fun fetch(api: ApiClient) {
        if (!fetchLock.tryLock()) {
            again = true
            return
        }
        try {
            do {
                again = false
                refreshWith(api)
            } while (again)
        } finally {
            fetchLock.unlock()
        }
    }

    /** The newest page of the conversation, kept oldest first. A failed fetch keeps what is on screen. */
    internal suspend fun refreshWith(api: ApiClient) {
        val page = try {
            api.getDeviceMessages(limit = PAGE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        list.value = page.messages.map(::kidChatMessageFrom).sortedBy { Instant.parse(it.createdAt) }
    }

    /** Sends the kid's words, then fetches so the sheet shows them; a fetch that fails does not change the result. */
    internal suspend fun sendWith(api: ApiClient, id: String, body: String, presetId: String?): SendResult {
        val result = Sender(api).message(id, body, presetId)
        if (result == SendResult.SENT) refreshWith(api)
        return result
    }

    /**
     * Shows these messages read at once, then tells the server. A read that does not reach it is sent again with the
     * next fetch; the local `readAt` stays.
     */
    internal suspend fun readWith(api: ApiClient, ids: List<String>) {
        if (ids.isEmpty()) return
        val now = Instant.now().toString()
        list.value = list.value.map {
            if (it.id in ids && it.fromParent && it.readAt == null) it.copy(readAt = now) else it
        }
        try {
            api.postDeviceMessagesRead(MessagesRead(ids = ids))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Retried at the next fetch.
        }
    }

    /** One tap on Yes or No: 409 means another device answered, which counts as done. */
    internal suspend fun answerWith(api: ApiClient, questionId: String, id: String, yes: Boolean): SendResult = try {
        // The question is the path; the answer message's own id is the body (docs/SPEC.md §9.3).
        api.postDeviceMessagesAnswer(
            questionId,
            MessageAnswer(id = id, answer = if (yes) MessageAnswerAnswer.YES else MessageAnswerAnswer.NO),
        )
        refreshWith(api)
        SendResult.SENT
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        if (e.status == 409) {
            refreshWith(api)
            SendResult.SENT
        } else {
            SendResult.FAILED
        }
    } catch (e: IOException) {
        SendResult.OFFLINE
    } catch (e: Exception) {
        SendResult.FAILED
    }
}

/** One `GET /v1/device/messages` row as the screens see it. */
internal fun kidChatMessageFrom(m: DeviceMessage): KidChatMessage = KidChatMessage(
    id = m.id,
    sender = m.sender.wire,
    byName = m.byName,
    deviceName = m.deviceName,
    body = m.body,
    question = m.question,
    answerTo = m.answerTo,
    answer = m.answer,
    createdAt = m.createdAt,
    seenByName = m.seenByName,
    readAt = m.readAt,
)

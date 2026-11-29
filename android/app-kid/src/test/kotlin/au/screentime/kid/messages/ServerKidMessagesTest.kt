package au.screentime.kid.messages

import au.screentime.core.model.api.ApiClient
import au.screentime.kid.ask.SendResult
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Criterion 5 of CARD-077: the real conversation against a fake engine, as the sync tests do. Times are fixed
 * instants; 09:40Z is 8:40 pm on 30 November 2026 in Australia/Sydney, the family's zone.
 */
class ServerKidMessagesTest {
    private val requests = mutableListOf<HttpRequestData>()

    private fun api(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) = ApiClient(
        "https://api.example",
        MockEngine { request ->
            requests += request
            handler(request)
        },
        token = { "device-token" },
    )

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun HttpRequestData.bodyText() = (body as OutgoingContent.ByteArrayContent).bytes().decodeToString()

    private fun message(
        id: String,
        createdAt: String,
        sender: String = "parent",
        body: String = "Dinner in 10 minutes",
        question: Boolean = false,
        readAt: String? = null,
    ) = """{"id":"$id","sender":"$sender","byName":"Mum","deviceName":null,"body":"$body","question":$question,""" +
        """"answerTo":null,"answer":null,"createdAt":"$createdAt","seenByName":null,""" +
        """"readAt":${readAt?.let { "\"$it\"" } ?: "null"}}"""

    private fun page(vararg messages: String, nextBefore: String? = null) =
        """{"messages":[${messages.joinToString(",")}],""" +
            """"nextBefore":${nextBefore?.let { "\"$it\"" } ?: "null"}}"""

    private val conflict = """{"error":{"code":"conflict","message":"Already answered."}}"""

    @Test
    fun aRefreshPutsTheNewestFirstPageInTheFlowOldestFirst() = runBlocking {
        val client = api {
            json(
                page(
                    message("p2", "2026-11-30T09:46:00Z", body = "Night love"),
                    message("p1", "2026-11-30T09:40:00Z"),
                ),
            )
        }

        ServerKidMessages.refreshWith(client)

        assertEquals(listOf("p1", "p2"), ServerKidMessages.messages.value.map { it.id })
        assertEquals("/v1/device/messages", requests.single().url.encodedPath)
        assertEquals("100", requests.single().url.parameters["limit"])
    }

    @Test
    fun aReadShowsTheMessageReadBeforeTheServerAnswers() = runBlocking {
        // The POST hangs until the test has looked at the flow: the read state cannot have come from the answer.
        val readStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = api { request ->
            if (request.url.encodedPath == "/v1/device/messages/read") {
                readStarted.complete(Unit)
                release.await()
                json("")
            } else {
                json(page(message("p1", "2026-11-30T09:40:00Z")))
            }
        }
        ServerKidMessages.refreshWith(client)
        assertNull(ServerKidMessages.messages.value.single().readAt)

        val read = launch(Dispatchers.Default) { ServerKidMessages.readWith(client, listOf("p1")) }
        readStarted.await()

        // The server has not answered yet (release is still uncompleted), and the flow already shows p1 read.
        assertNotNull(ServerKidMessages.messages.value.single().readAt)
        release.complete(Unit)
        read.join()
        assertEquals("""{"ids":["p1"]}""", requests.last().bodyText())
    }

    @Test
    fun aReadThatDoesNotReachTheServerIsSentAgainWithTheNextFetch() = runBlocking {
        var readPosts = 0
        var serverDown = true
        val client = api { request ->
            if (request.url.encodedPath == "/v1/device/messages/read") {
                readPosts++
                if (serverDown) respond("", HttpStatusCode.InternalServerError) else json("")
            } else {
                json(page(message("p1", "2026-11-30T09:40:00Z")))
            }
        }
        ServerKidMessages.refreshWith(client)
        ServerKidMessages.readWith(client, listOf("p1"))
        assertEquals(1, readPosts)

        serverDown = false
        ServerKidMessages.refreshWith(client)

        assertEquals(2, readPosts)
        assertEquals("""{"ids":["p1"]}""", requests.last().bodyText())
        assertNotNull(ServerKidMessages.messages.value.single().readAt)
    }

    @Test
    fun anAnswerThatGets409ReturnsSentAndRefreshes() = runBlocking {
        val client = api { request ->
            when (request.url.encodedPath) {
                "/v1/device/messages/p1/answer" -> json(conflict, HttpStatusCode.Conflict)
                "/v1/device/messages" -> json(
                    page(
                        message("p1", "2026-11-30T09:46:00Z", question = true),
                        message("a1", "2026-11-30T09:50:00Z", sender = "kid", body = "Yes"),
                    ),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        ServerKidMessages.refreshWith(client)
        val getsBefore = requests.count { it.url.encodedPath == "/v1/device/messages" }

        val result = ServerKidMessages.answerWith(client, "p1", "a1", true)

        assertEquals(SendResult.SENT, result)
        // The question is the path; the answer message's own id is the body.
        assertEquals("/v1/device/messages/p1/answer", requests[requests.size - 2].url.encodedPath)
        assertEquals("""{"id":"a1","answer":"yes"}""", requests[requests.size - 2].bodyText())
        val getsAfter = requests.count { it.url.encodedPath == "/v1/device/messages" }
        assertEquals(getsBefore + 1, getsAfter)
        assertEquals(listOf("p1", "a1"), ServerKidMessages.messages.value.map { it.id })
    }
}

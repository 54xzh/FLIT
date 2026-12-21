package me.rerere.common.http.sse

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RealEventSourceTest {

    private data class RecordedEvent(
        val id: String?,
        val type: String?,
        val data: String,
    )

    private class RecordingListener(
        private val onEventHook: ((EventSource, RecordedEvent) -> Unit)? = null,
    ) : EventSourceListener() {
        var openResponse: Response? = null
        val events = mutableListOf<RecordedEvent>()
        var closed = false
        var failureThrowable: Throwable? = null
        var failureResponse: Response? = null
        val doneLatch = CountDownLatch(1)

        override fun onOpen(eventSource: EventSource, response: Response) {
            openResponse = response
        }

        override fun onEvent(
            eventSource: EventSource,
            id: String?,
            type: String?,
            data: String,
        ) {
            val event = RecordedEvent(id = id, type = type, data = data)
            events += event
            onEventHook?.invoke(eventSource, event)
        }

        override fun onClosed(eventSource: EventSource) {
            closed = true
            doneLatch.countDown()
        }

        override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
            failureThrowable = t
            failureResponse = response
            doneLatch.countDown()
        }
    }

    private fun buildResponse(
        request: Request,
        code: Int = 200,
        body: String = "",
        contentType: String? = "text/event-stream",
    ): Response {
        val mediaType = contentType?.toMediaType()
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody(mediaType))
            .build()
    }

    @Test
    fun `accepts 200 response with text event stream content type`() {
        val request = Request.Builder().url("https://example.com/sse").build()
        val listener = RecordingListener()
        val source = RealEventSource(request, listener)
        val ssePayload = buildString {
            append("id: 1\n")
            append("event: message\n")
            append("data: hello\n")
            append("data: world\n")
            append("\n")
            append("data: [DONE]\n")
            append("\n")
        }

        source.processResponse(buildResponse(request, body = ssePayload, contentType = "text/event-stream; charset=utf-8"))

        assertNotNull(listener.openResponse)
        assertTrue(listener.closed)
        assertNull(listener.failureThrowable)
        assertEquals(
            listOf(
                RecordedEvent(id = "1", type = "message", data = "hello\nworld"),
                RecordedEvent(id = "1", type = null, data = "[DONE]"),
            ),
            listener.events,
        )
    }

    @Test
    fun `accepts 200 response when Content-Type header is omitted`() {
        val request = Request.Builder().url("https://example.com/sse").build()
        val listener = RecordingListener()
        val source = RealEventSource(request, listener)
        val ssePayload = "data: {\"text\":\"hi\"}\n\n"

        source.processResponse(buildResponse(request, body = ssePayload, contentType = null))

        assertNotNull(listener.openResponse)
        assertTrue(listener.closed)
        assertNull(listener.failureThrowable)
        assertEquals(
            listOf(RecordedEvent(id = null, type = null, data = "{\"text\":\"hi\"}")),
            listener.events,
        )
    }

    @Test
    fun `rejects 200 response with explicit non event stream Content-Type`() {
        val request = Request.Builder().url("https://example.com/sse").build()
        val listener = RecordingListener()
        val source = RealEventSource(request, listener)

        source.processResponse(
            buildResponse(
                request,
                body = "{\"error\":\"bad gateway\"}",
                contentType = "application/json",
            ),
        )

        assertNull(listener.openResponse)
        assertFalse(listener.closed)
        assertTrue(listener.failureThrowable is IllegalStateException)
        assertTrue(listener.failureThrowable?.message.orEmpty().contains("Invalid content-type"))
        assertNotNull(listener.failureResponse)
    }

    @Test
    fun `rejects non 2xx response via onFailure`() {
        val request = Request.Builder().url("https://example.com/sse").build()
        val listener = RecordingListener()
        val source = RealEventSource(request, listener)

        source.processResponse(
            buildResponse(
                request,
                code = 502,
                body = "bad gateway",
                contentType = "text/plain",
            ),
        )

        assertNull(listener.openResponse)
        assertFalse(listener.closed)
        assertNull(listener.failureThrowable)
        assertEquals(502, listener.failureResponse?.code)
    }

    @Test
    fun `newEventSource injects Accept header only when absent`() {
        var capturedMissingAccept: Request? = null
        val clientMissing = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedMissingAccept = req
                buildResponse(req, body = "data: ok\n\n", contentType = null)
            }
            .build()
        val listener1 = RecordingListener()
        clientMissing.newEventSource(
            Request.Builder().url("https://example.com/sse").build(),
            listener1,
        )
        assertTrue(listener1.doneLatch.await(5, TimeUnit.SECONDS))
        assertEquals("text/event-stream", capturedMissingAccept?.header("Accept"))
        assertEquals(1, listener1.events.size)
        assertEquals("ok", listener1.events.first().data)
        assertTrue(listener1.closed)

        var capturedCustomAccept: Request? = null
        val clientCustom = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedCustomAccept = req
                buildResponse(req, body = "data: ok\n\n", contentType = "text/event-stream")
            }
            .build()
        val listener2 = RecordingListener()
        clientCustom.newEventSource(
            Request.Builder().url("https://example.com/sse").header("Accept", "*/*").build(),
            listener2,
        )
        assertTrue(listener2.doneLatch.await(5, TimeUnit.SECONDS))
        assertEquals("*/*", capturedCustomAccept?.header("Accept"))
        assertTrue(listener2.closed)
    }

    @Test
    fun `cancel stops reading subsequent events and reports canceled IOException`() {
        val request = Request.Builder().url("https://example.com/sse").build()
        val listener = RecordingListener(
            onEventHook = { eventSource, _ -> eventSource.cancel() },
        )
        val source = RealEventSource(request, listener)
        val ssePayload = "data: first\n\ndata: second\n\n"

        source.processResponse(buildResponse(request, body = ssePayload, contentType = null))

        assertEquals(1, listener.events.size)
        assertEquals("first", listener.events.first().data)
        assertFalse(listener.closed)
        assertTrue(listener.failureThrowable is IOException)
        assertEquals("canceled", listener.failureThrowable?.message)
    }

    @Test
    fun `onOpen receives stripped unreadable response body`() {
        val request = Request.Builder().url("https://example.com/sse").build()
        val listener = RecordingListener()
        val source = RealEventSource(request, listener)

        source.processResponse(buildResponse(request, body = "data: ping\n\n", contentType = "text/event-stream"))

        val opened = listener.openResponse
        assertNotNull(opened)
        assertEquals("text", opened?.body?.contentType()?.type)
        assertEquals("event-stream", opened?.body?.contentType()?.subtype)
        try {
            opened?.body?.string()
            fail("Expected stripped ResponseBody to throw IllegalStateException on read")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("Unreadable ResponseBody"))
        }
    }

    @Test
    fun `cancel before connect cancels newly created call without enqueueing`() {
        val request = Request.Builder().url("https://example.com/sse").build()
        val listener = RecordingListener()
        val source = RealEventSource(request, listener)
        var enqueued = false
        var callCanceled = false

        val fakeCall = object : Call {
            override fun request(): Request = request
            override fun execute(): Response = throw UnsupportedOperationException()
            override fun enqueue(responseCallback: Callback) {
                enqueued = true
            }

            override fun cancel() {
                callCanceled = true
            }

            override fun isExecuted(): Boolean = false
            override fun isCanceled(): Boolean = callCanceled
            override fun timeout(): Timeout = Timeout.NONE
            override fun clone(): Call = this
        }

        source.cancel()
        source.connect(Call.Factory { fakeCall })

        assertTrue(callCanceled)
        assertFalse(enqueued)
    }
}

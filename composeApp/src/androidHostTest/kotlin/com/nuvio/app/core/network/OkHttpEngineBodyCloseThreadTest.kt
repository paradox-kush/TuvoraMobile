package com.nuvio.app.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.BufferedSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotEquals

/**
 * Regression (Phone 1.25.1 crash, Mi 9 SE): Coil cancels an image request on the main thread when the
 * picture leaves the screen. Ktor's OkHttp engine (<= 3.5.x) closed the OkHttp response body inside that
 * cancellation, on the cancelling thread; closing an HTTP/1.1 body with unread bytes drains the socket, and
 * on Android's main thread that is a NetworkOnMainThreadException that kills the app.
 *
 * Fixed by Ktor 3.6.0 (the engine closes the body on its own dispatcher). This pins that behaviour: a
 * request cancelled from a stand-in UI thread must not have its body closed on that thread.
 */
class OkHttpEngineBodyCloseThreadTest {
    private val server = MockWebServer()
    private val ui = Executors.newSingleThreadExecutor { Thread(it, UI_THREAD) }.asCoroutineDispatcher()

    @AfterTest
    fun tearDown() {
        server.shutdown()
        ui.close()
    }

    @Test
    fun `a request cancelled on the UI thread does not close its response body there`() = runBlocking {
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(BODY_BYTES))))
        server.start()

        val closedOn = CompletableDeferred<String>()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                response.newBuilder().body(CloseRecordingBody(response.body!!, closedOn)).build()
            }
            .build()
        val client = HttpClient(OkHttp) { engine { preconfigured = okHttp } }

        val started = CompletableDeferred<Unit>()
        // The request runs in a job owned by the UI thread and is still alive (decoding, say) when it is
        // cancelled; the engine's call context stays open until then.
        val request = launch(ui, start = CoroutineStart.UNDISPATCHED) {
            client.get(server.url("/poster.jpg").toString())
            started.complete(Unit)
            awaitCancellation()
        }
        withTimeout(10_000) { started.await() }

        // Coil's AsyncImagePainter cancels from the main thread when the image leaves composition.
        withContext(ui) { request.cancel() }

        val thread = withTimeout(10_000) { closedOn.await() }
        client.close()
        assertNotEquals(UI_THREAD, thread, "the response body was closed on the thread that cancelled the request")
    }

    private class CloseRecordingBody(
        private val delegate: ResponseBody,
        private val closedOn: CompletableDeferred<String>,
    ) : ResponseBody() {
        override fun contentType(): MediaType? = delegate.contentType()
        override fun contentLength(): Long = delegate.contentLength()
        override fun source(): BufferedSource = delegate.source()
        override fun close() {
            // Coroutine debug mode appends " @coroutine#N" to the thread name; compare the thread itself.
            closedOn.complete(Thread.currentThread().name.substringBefore(" @"))
            delegate.close()
        }
    }

    private companion object {
        const val UI_THREAD = "fake-ui-thread"
        const val BODY_BYTES = 256 * 1024
    }
}

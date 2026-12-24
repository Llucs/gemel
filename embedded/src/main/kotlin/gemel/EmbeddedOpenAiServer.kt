package gemel

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveStream
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private const val MAX_TCP_PORT = 65_535
private const val MAX_LISTENER_WORKERS = 32
private const val STREAM_BUFFER_BYTES = 8192
private const val SERVER_BUSY_JSON =
    """{"error":{"message":"Server busy","type":"upstream_error","param":null,"code":null}}"""

/**
 * Authenticated HTTP/1.1 listener included in the Android artifact. Binds only to IPv4 loopback.
 *
 * @param policy HTTP policy with at least one valid local adapter API key.
 * @param backend Model backend used by this listener.
 * @param port TCP port, or zero to allocate a free port at start.
 * @param workers Maximum concurrent exchanges, from 1 through 32; excess requests receive HTTP 503.
 * @throws IllegalArgumentException for an invalid port, worker count, or authentication policy.
 */
class EmbeddedOpenAiServer(
    policy: OpenAiPolicy,
    backend: GeminiBackend = GeminiGuest(),
    port: Int = 0,
    workers: Int = 4,
) : AutoCloseable {
    init {
        require(port in 0..MAX_TCP_PORT && workers in 1..MAX_LISTENER_WORKERS)
    }

    private val adapter = OpenAiAdapter(backend, policy, requireAuth = true)
    private val permits = Semaphore(workers)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val listener =
        embeddedServer(CIO, host = "127.0.0.1", port = port) {
            routing {
                route("/{...}") {
                    handle {
                        if (!permits.tryAcquire()) {
                            call.respondText(
                                SERVER_BUSY_JSON,
                                ContentType.Application.Json,
                                HttpStatusCode.ServiceUnavailable)
                        } else
                            try {
                                bridge(call, adapter)
                            } finally {
                                permits.release()
                            }
                    }
                }
            }
        }

    /**
     * Starts serving without blocking for the server lifetime and returns this listener.
     *
     * @throws IllegalStateException if the listener was closed.
     */
    @Synchronized
    fun start(): EmbeddedOpenAiServer {
        check(!closed.get()) { "server is closed" }
        if (started.compareAndSet(false, true)) {
            var listening = false
            try {
                listener.start(wait = false)
                listening = true
            } finally {
                if (!listening) started.set(false)
            }
        }
        return this
    }

    /**
     * Actual port after [start], including any allocated port.
     *
     * @throws IllegalStateException if the listener is not running.
     */
    val port: Int
        get() {
            check(started.get() && !closed.get()) { "server is not running" }
            return runBlocking { listener.engine.resolvedConnectors().single().port }
        }

    /** Stops the listener and releases its resources. A closed listener cannot be restarted. */
    @Synchronized
    override fun close() {
        if (closed.compareAndSet(false, true) && started.get())
            listener.stop(gracePeriodMillis = 0, timeoutMillis = 2000)
    }
}

private data class ResponseHead(val status: Int, val length: Long, val headers: Map<String, String>)

private suspend fun bridge(call: ApplicationCall, adapter: OpenAiAdapter) = coroutineScope {
    val method = call.request.httpMethod.value
    val target = call.request.uri
    val path = target.substringBefore('?')
    val incoming = if (method == "POST") call.receiveStream() else ByteArrayInputStream(byteArrayOf())
    val head = CompletableDeferred<ResponseHead>()
    val channel = ByteChannel(autoFlush = true)
    val output =
        object : OutputStream() {
            override fun write(value: Int) = write(byteArrayOf(value.toByte()))

            override fun write(bytes: ByteArray, offset: Int, size: Int) {
                runBlocking { channel.writeFully(bytes, offset, size) }
            }

            override fun flush() {
                runBlocking { channel.flush() }
            }

            override fun close() {
                channel.close()
            }
        }
    val exchange =
        object : AdapterExchange {
            override val requestMethod: String = method
            override val rawPath: String = path
            override val requestBody: InputStream = incoming
            override val responseBody: OutputStream = output
            override var status: Int = -1
                private set

            private val headers = linkedMapOf<String, String>()

            override fun requestHeader(name: String) = call.request.headers[name]

            override fun responseHeader(name: String, value: String) {
                headers[name] = value
            }

            override fun begin(status: Int, length: Long) {
                check(this.status == -1)
                this.status = status
                head.complete(ResponseHead(status, length, headers.toMap()))
            }

            override fun close() {
                try {
                    output.close()
                } finally {
                    incoming.close()
                }
            }
        }
    val worker =
        launch(Dispatchers.IO) {
            try {
                adapter.dispatch(exchange, target.substringAfter('?', ""))
            } finally {
                if (!head.isCompleted) head.complete(ResponseHead(HttpStatusCode.BadGateway.value, -1, emptyMap()))
                runCatching { exchange.close() }
            }
        }
    try {
        val meta = head.await()
        val code = HttpStatusCode.fromValue(meta.status)
        meta.headers
            .filterKeys { !it.equals(HttpHeaders.ContentType, true) && !it.equals(HttpHeaders.ContentLength, true) }
            .forEach { (name, value) -> call.response.headers.append(name, value) }
        if (meta.length == -1L) call.respond(code)
        else
            call.respond(
                object : OutgoingContent.WriteChannelContent() {
                    override val status = code
                    override val contentType = meta.headers[HttpHeaders.ContentType]?.let(ContentType::parse)
                    override val contentLength = meta.length.takeIf { it > 0 }

                    override suspend fun writeTo(target: ByteWriteChannel) {
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        while (true) {
                            val count = channel.readAvailable(buffer)
                            if (count < 0) break
                            if (count > 0) {
                                target.writeFully(buffer, 0, count)
                                if (meta.length == 0L) target.flush()
                            }
                        }
                    }
                })
    } finally {
        channel.cancel(null)
        worker.cancel()
    }
}

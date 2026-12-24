package gemel

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val MAX_TCP_PORT = 65_535
private const val MAX_SERVER_WORKERS = 128
private const val SOCKET_BACKLOG_PER_WORKER = 4
private const val QUEUE_CAPACITY_PER_WORKER = 8

/**
 * OpenAI-compatible JVM listener. The constructor binds the socket; call [start] to accept requests.
 *
 * @property backend Model backend used by the listener.
 * @param host Bind address. Anything other than a numeric loopback literal requires local keys.
 * @param port Port to bind, or zero to allocate one.
 * @param policy Local keys and HTTP policy. Do not use upstream credentials here.
 * @param requireAuth Require an adapter key even on loopback.
 * @param workers Concurrent request workers, from 1 through 128.
 */
class OpenAiServer
@JvmOverloads
constructor(
    val backend: GeminiBackend = GeminiGuest(),
    host: String = "127.0.0.1",
    port: Int = 8000,
    policy: OpenAiPolicy = OpenAiPolicy(apiKeys = System.getenv("GEMINI_API_KEYS")?.split(',') ?: emptyList()),
    requireAuth: Boolean = System.getenv("GEMINI_REQUIRE_AUTH")?.lowercase() in setOf("1", "true", "yes", "on"),
    workers: Int = 8,
) : AutoCloseable {
    /** The in-process adapter used by this listener, with the same backend and policy. */
    val adapter: OpenAiAdapter
    private val server: HttpServer
    private val executor: ThreadPoolExecutor
    private val started = AtomicBoolean()
    private val closed = AtomicBoolean()
    /** Actual bind address, including the allocated port when zero was requested. */
    val address: InetSocketAddress
        get() = server.address

    init {
        require(port in 0..MAX_TCP_PORT && workers in 1..MAX_SERVER_WORKERS)
        require(host.isNotBlank())
        val addr = InetAddress.getByName(host)
        val loopbackLiteral = (host.matches(Regex("[0-9.]+")) || ':' in host) && addr.isLoopbackAddress
        adapter = OpenAiAdapter(backend, policy, requireAuth || !loopbackLiteral)
        server = HttpServer.create(InetSocketAddress(addr, port), workers * SOCKET_BACKLOG_PER_WORKER)
        executor =
            ThreadPoolExecutor(
                workers,
                workers,
                0,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(workers * QUEUE_CAPACITY_PER_WORKER),
                ThreadPoolExecutor.CallerRunsPolicy())
        server.executor = executor
        server.createContext("/") { exchange ->
            adapter.dispatch(JdkExchange(exchange), exchange.requestURI.rawQuery)
        }
    }

    /**
     * Starts serving and returns this server. Calling again while open leaves it running.
     *
     * @throws IllegalStateException if the server was closed.
     */
    fun start(): OpenAiServer {
        check(!closed.get()) { "server is closed" }
        if (started.compareAndSet(false, true)) server.start()
        return this
    }

    /** Stops serving and shuts down listener workers. A closed server cannot be restarted. */
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}

private class JdkExchange(private val exchange: HttpExchange) : AdapterExchange {
    override val requestMethod
        get() = exchange.requestMethod

    override val rawPath
        get() = exchange.requestURI.rawPath

    override val requestBody
        get() = exchange.requestBody

    override val responseBody
        get() = exchange.responseBody

    override val status
        get() = exchange.responseCode

    override fun requestHeader(name: String): String? = exchange.requestHeaders.getFirst(name)

    override fun responseHeader(name: String, value: String) {
        exchange.responseHeaders.set(name, value)
    }

    override fun begin(status: Int, length: Long) {
        exchange.sendResponseHeaders(status, length)
    }

    override fun close() {
        exchange.close()
    }
}

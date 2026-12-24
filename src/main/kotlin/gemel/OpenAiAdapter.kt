package gemel

import com.google.gson.JsonElement
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection.HTTP_BAD_GATEWAY
import java.net.HttpURLConnection.HTTP_BAD_METHOD
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_NO_CONTENT
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.ceil

/** A transport supplies one request and an output stream that becomes writable after [begin]. */
interface AdapterExchange : AutoCloseable {
    /** HTTP verb as received by the transport. */
    val requestMethod: String
    /** Undecoded URL path without the query string. */
    val rawPath: String
    /** Readable body for this request. The adapter closes the exchange when done. */
    val requestBody: InputStream
    /** Output sink made writable by [begin]. Flush streaming writes promptly. */
    val responseBody: OutputStream
    /** -1 before response headers have been committed. */
    val status: Int

    /** Reads an HTTP request header by a case-insensitive [name]. */
    fun requestHeader(name: String): String?

    /** Sets one response header before [begin]. */
    fun responseHeader(name: String, value: String)

    /** length: -1 for no body; 0 for transport-streamed body; positive for a fixed-size response. */
    fun begin(status: Int, length: Long)
}

/**
 * Buffered result of an in-process request.
 *
 * @property status HTTP status code.
 * @property headers Response headers.
 * @property body Response bytes. For SSE this holds the whole buffered stream.
 */
data class AdapterResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
    /** Decodes the returned response [body] as UTF-8. */
    fun text(): String = body.toString(Charsets.UTF_8)
}

private class BufferedExchange(
    override val requestMethod: String,
    override val rawPath: String,
    body: ByteArray,
    private val inputHeaders: Map<String, String>,
) : AdapterExchange {
    override val requestBody: InputStream = body.inputStream()
    val output = ByteArrayOutputStream()
    override val responseBody: OutputStream
        get() = output

    val headers = linkedMapOf<String, String>()
    override var status: Int = -1
        private set

    override fun requestHeader(name: String) =
        inputHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override fun responseHeader(name: String, value: String) {
        headers[name] = value
    }

    override fun begin(status: Int, length: Long) {
        check(this.status == -1)
        this.status = status
    }

    override fun close() {
        requestBody.close()
    }
}

private val dispatchLog = Logger.getLogger(OpenAiAdapter::class.java.name)

private const val HTTP_TEMPORARY_REDIRECT = 307
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val MAX_RATE_LIMIT_IDENTITIES = 10_000
internal const val HTTP_NANOS_PER_SECOND = 1_000_000_000L

internal fun epochSeconds() = Instant.now().epochSecond

internal fun equalHttpIdentity(a: String, b: String) =
    MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

private const val UNSIGNED_BYTE_MASK = 0xFF

private fun recordDispatchFailure(phase: String, failure: Throwable) {
    dispatchLog.log(Level.FINE, "OpenAI adapter {0}: {1}", arrayOf(phase, failure.javaClass.simpleName))
}

private fun fingerprint(s: String) =
    MessageDigest.getInstance("SHA-256").digest(("gemini-http-owner:" + s).toByteArray(Charsets.UTF_8)).joinToString(
        "") {
            "%02x".format(it.toInt() and UNSIGNED_BYTE_MASK)
        }

internal enum class AdapterRoute(val primaryMethod: String, val secondMethod: String? = null) {
    HEALTH("GET"),
    MODELS("GET"),
    COMPLETIONS("POST"),
    CONVERSATIONS("POST"),
    CONVERSATION("GET", "DELETE"),
    CONVERSATION_MESSAGES("POST");

    fun accepts(method: String) = method == primaryMethod || method == secondMethod
}

internal data class RouteMatch(val route: AdapterRoute, val conversationId: String? = null)

private val conversationRoute = Regex("conversations/([^/]+)(/messages)?")

private fun routeMatch(raw: String): RouteMatch? =
    when {
        !raw.startsWith('/') || raw.any(::invalidRouteCharacter) -> null
        raw == "/healthz" -> RouteMatch(AdapterRoute.HEALTH)
        else -> matchApiPath(raw)
    }

private fun invalidRouteCharacter(c: Char): Boolean = c <= ' ' || c == '\u007f' || c == '\\'

private fun matchApiPath(raw: String): RouteMatch? {
    val path = if (raw.startsWith("/v1/")) raw.removePrefix("/v1/") else raw.removePrefix("/")
    return when (path) {
        "models" -> RouteMatch(AdapterRoute.MODELS)
        "chat/completions" -> RouteMatch(AdapterRoute.COMPLETIONS)
        "conversations" -> RouteMatch(AdapterRoute.CONVERSATIONS)
        else ->
            conversationRoute.matchEntire(path)?.let {
                RouteMatch(
                    if (it.groupValues[2].isEmpty()) AdapterRoute.CONVERSATION
                    else AdapterRoute.CONVERSATION_MESSAGES,
                    it.groupValues[1])
            }
    }
}

/**
 * OpenAI-compatible routing and session state without an HTTP listener.
 *
 * @property backend Model backend used for generation and the catalog.
 * @param policy Body size, local keys, rate limits and allowed browser origins.
 * @param requireAuth Force authentication, even if the policy has no keys.
 * @throws IllegalArgumentException when policy settings are invalid or authentication has no keys.
 */
class OpenAiAdapter
@JvmOverloads
constructor(
    val backend: GeminiBackend = GeminiGuest(),
    policy: OpenAiPolicy = OpenAiPolicy(),
    requireAuth: Boolean = false,
) {
    private val keys = policy.apiKeys.map(String::trim)
    private val origins = policy.allowedOrigins.toSet()
    private val maxBodyBytes = policy.maxBodyBytes
    private val rate = policy.rateLimit?.let { RateLimit(it.requests, it.window) }
    private val catalog = OpenAiModelCatalog(backend)
    private val conversations = OpenAiConversationRoutes(backend, maxBodyBytes)
    private val completions = OpenAiCompletions(backend)
    private val authRequired = requireAuth || keys.isNotEmpty()

    init {
        require(maxBodyBytes in 1..(Int.MAX_VALUE - 1))
        require(keys.none { it.isEmpty() || it.any(Char::isWhitespace) } && keys.distinct().size == keys.size) {
            "empty, invalid or duplicate API key"
        }
        require(!authRequired || keys.isNotEmpty()) {
            "authentication is required for this bind; configure at least one API key"
        }
        require("*" !in origins || authRequired) { "wildcard CORS requires authentication" }
    }

    /**
     * Routes one in-process request and buffers the result. Use [dispatch] for live SSE writes.
     *
     * @param method HTTP verb, such as `GET` or `POST`.
     * @param path Origin-relative path, optionally with a query string.
     * @param body Request bytes, typically UTF-8 JSON.
     * @param headers Optional request headers, including local authorization if enabled.
     */
    fun request(
        method: String,
        path: String,
        body: ByteArray = byteArrayOf(),
        headers: Map<String, String> = emptyMap()
    ): AdapterResponse {
        val exchange = BufferedExchange(method, path.substringBefore('?'), body, headers.toMap())
        dispatch(exchange, path.substringAfter('?', ""))
        return AdapterResponse(exchange.status, exchange.headers.toMap(), exchange.output.toByteArray())
    }

    private fun identity(x: AdapterExchange): String {
        if (!authRequired) return "__public__"
        val authorization = x.requestHeader("Authorization").orEmpty()
        val supplied =
            if (authorization.startsWith("Bearer ")) authorization.removePrefix("Bearer ")
            else x.requestHeader("X-API-Key").orEmpty()
        var valid = false
        for (key in keys) valid = valid or equalHttpIdentity(supplied, key)
        if (!valid) throw HttpProblem(HTTP_UNAUTHORIZED, "Invalid or missing API key", "authentication_error")
        return fingerprint(supplied)
    }

    /** Routes, writes and closes the exchange, without a separate query string. */
    fun dispatch(x: AdapterExchange) = dispatch(x, null)

    /**
     * Routes and closes [x] after writing the response. An SSE body can be written incrementally.
     * @param rawQuery Optional undecoded query string without the leading question mark.
     */
    fun dispatch(x: AdapterExchange, rawQuery: String?) {
        try {
            dispatchRequest(x, rawQuery)
        } catch (e: HttpProblem) {
            e.extra.forEach { (k, v) -> x.responseHeader(k, v) }
            if (x.status == -1) respondHttp(x, e.status, httpError(e.message.orEmpty(), e.type))
        } catch (e: IllegalArgumentException) {
            if (x.status == -1) respondHttp(x, HTTP_BAD_REQUEST, httpError(e.message.orEmpty()))
        } catch (e: IOException) {
            recordDispatchFailure("request I/O", e)
            if (x.status == -1) {
                runCatching { respondHttp(x, HTTP_BAD_GATEWAY, httpError("request I/O failed", "upstream_error")) }
                    .onFailure { recordDispatchFailure("I/O error response", it) }
            }
        } catch (e: Exception) {
            recordDispatchFailure("unexpected dispatch failure", e)
            if (x.status == -1) respondHttp(x, HTTP_BAD_GATEWAY, httpError("upstream request failed", "upstream_error"))
        } finally {
            x.close()
        }
    }

    private fun dispatchRequest(x: AdapterExchange, rawQuery: String?) {
        if (respondToPreflight(x)) return
        val method = x.requestMethod
        val matched = routeMatch(x.rawPath)
        when {
            matched == null -> {
                if (!redirectToCanonicalPath(x, rawQuery))
                    respondHttp(x, HTTP_NOT_FOUND, mapOf("detail" to "Not Found"))
            }
            !matched.route.accepts(method) -> {
                // Starlette reports the first matching method for separately registered routes.
                x.responseHeader("Allow", matched.route.primaryMethod)
                respondHttp(x, HTTP_BAD_METHOD, mapOf("detail" to "Method Not Allowed"))
            }
            matched.route == AdapterRoute.HEALTH -> respondHttp(x, HTTP_OK, mapOf("status" to "ok"))
            else -> dispatchAuthorizedRoute(x, matched, method)
        }
    }

    private fun dispatchAuthorizedRoute(x: AdapterExchange, matched: RouteMatch, method: String) {
        val owner = identity(x)
        rate
            ?.allow(owner)
            ?.takeIf { it > 0 }
            ?.let {
                throw HttpProblem(
                    HTTP_TOO_MANY_REQUESTS,
                    "Rate limit exceeded",
                    "rate_limit_error",
                    mapOf("Retry-After" to it.toString()))
            }
        when (matched.route) {
            AdapterRoute.MODELS -> catalog.respond(x)
            AdapterRoute.COMPLETIONS -> completions.respond(x, readHttpBody(x, maxBodyBytes))
            AdapterRoute.CONVERSATIONS -> conversations.create(x, owner)
            AdapterRoute.CONVERSATION,
            AdapterRoute.CONVERSATION_MESSAGES -> conversations.dispatch(x, matched, method, owner)
            AdapterRoute.HEALTH -> kotlin.error("health route was already handled")
        }
    }

    private fun respondToPreflight(x: AdapterExchange): Boolean {
        val origin = x.requestHeader("Origin")
        if (origin != null && (origin in origins || "*" in origins)) {
            x.responseHeader("Access-Control-Allow-Origin", if ("*" in origins) "*" else origin)
            x.responseHeader("Vary", "Origin")
            x.responseHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
            x.responseHeader("Access-Control-Allow-Headers", "Authorization, X-API-Key, Content-Type")
        }
        if (x.requestMethod == "OPTIONS" && origin != null) {
            if (origin !in origins && "*" !in origins)
                throw HttpProblem(HTTP_FORBIDDEN, "Origin not allowed", "permission_error")
            respondHttp(x, HTTP_NO_CONTENT, null)
            return true
        }
        return false
    }

    private fun redirectToCanonicalPath(x: AdapterExchange, rawQuery: String?): Boolean {
        val canonical = x.rawPath.trimEnd('/')
        if (canonical != x.rawPath && routeMatch(canonical) != null) {
            // Keep the redirect origin-relative and do not run the operation.
            // An in-process transport may not have validated URI/header characters.
            val query = rawQuery?.takeIf { it.isNotEmpty() && it.all { c -> c in '!'..'~' && c != '#' && c != '\\' } }
            x.responseHeader("Location", if (query == null) canonical else "$canonical?$query")
            x.begin(HTTP_TEMPORARY_REDIRECT, -1)
            return true
        }
        return false
    }
}

internal fun truth(value: JsonElement?): Boolean =
    when {
        value == null || value.isJsonNull -> false
        value.isJsonObject -> value.asJsonObject.size() != 0
        value.isJsonArray -> value.asJsonArray.size() != 0
        value.bool() != null -> value.bool() == true
        value.str() != null -> value.str().orEmpty().isNotEmpty()
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> value.asDouble != 0.0
        else -> true
    }

private class RateLimit(private val requests: Int, window: Duration) {
    private val windowNanos = window.toNanos()
    private val events = mutableMapOf<String, ArrayDeque<Long>>()

    init {
        require(requests > 0 && windowNanos > 0)
    }

    private fun retrySeconds(nanos: Long) = ceil(nanos / HTTP_NANOS_PER_SECOND.toDouble()).toLong().coerceAtLeast(1)

    @Synchronized
    fun allow(identity: String): Long {
        val n = System.nanoTime()
        for (q in events.values) while (q.peek()?.let { it <= n - windowNanos } == true) q.remove()
        events.values.removeIf { it.isEmpty() }
        if (identity !in events && events.size >= MAX_RATE_LIMIT_IDENTITIES) {
            return retrySeconds(windowNanos)
        }
        val q = events.getOrPut(identity) { ArrayDeque() }
        return if (q.size >= requests) retrySeconds(q.first + windowNanos - n) else {
            q.add(n)
            0
        }
    }
}

package gemel

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.InputStream
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val MAX_TIMING_RECORDS = 128
private const val HTTP_TOO_MANY_REQUESTS = 429

private class GuestCookies : CookieJar {
    private val records = linkedMapOf<Triple<String, String, String>, Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        for (c in cookies) {
            val key = Triple(c.name, c.domain, c.path)
            if (c.expiresAt <= System.currentTimeMillis()) records.remove(key)
            else records[key] = c
        }
        while (records.size > MAX_TIMING_RECORDS) records.remove(records.keys.first())
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        records.values.removeIf { it.expiresAt <= System.currentTimeMillis() }
        return records.values.filter { it.matches(url) }.sortedByDescending { it.path.length }
    }
}

internal class GuestTransport(
    timeout: Duration,
    private val language: String,
    private val reportDiagnostic: (Map<String, Any?>) -> Unit,
) {
    val jar: CookieJar = GuestCookies()
    private val requestsClosed = CountDownLatch(1)
    private val bootstrapBackoff = BootstrapBackoff()

    private val http =
        OkHttpClient.Builder()
            .cookieJar(jar)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .eventListener(
                object : okhttp3.EventListener() {
                    override fun callStart(call: okhttp3.Call) {
                        if (requestsClosed.count == 0L) call.cancel()
                    }
                }
            )
            .callTimeout(timeout.toMillis().coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .connectTimeout(timeout.toMillis().coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .readTimeout(timeout.toMillis().coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .writeTimeout(timeout.toMillis().coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .build()
    fun cancelRequests() {
        requestsClosed.countDown()
        http.dispatcher.cancelAll()
    }

    private val timings = ThreadLocal<(GuestTiming) -> Unit>()
    val measuring: Boolean get() = timings.get() != null

    fun <T> measureCalls(observer: (GuestTiming) -> Unit, block: () -> T): T {
        val previous = timings.get()
        timings.set(observer)
        return try {
            block()
        } finally {
            if (previous == null) timings.remove() else timings.set(previous)
        }
    }

    fun record(operation: GuestOperation, stage: GuestStage, atNanos: Long = 0) {
        val observer = timings.get() ?: return
        val event = GuestTiming(operation, stage, if (atNanos == 0L) System.nanoTime() else atNanos)
        try {
            observer(event)
        } catch (_: Exception) {
            /* Metrics must not change a call's result. */
        }
    }

    fun <T> receive(
        request: Request,
        operation: GuestOperation,
        consume: (InputStream) -> T,
    ): T {
        if (timings.get() == null) return open(request, operation).use { consume(it.stream()) }
        record(operation, GuestStage.REQUEST_START)
        try {
            return open(request, operation).use { response ->
                record(operation, GuestStage.RESPONSE_HEADERS)
                consume(
                    TimingInput(response.stream()) {
                        record(operation, GuestStage.FIRST_BODY_BYTES)
                    }
                )
            }
        } finally {
            record(operation, GuestStage.RESPONSE_CLOSED)
        }
    }

    fun request(uri: String) =
        Request.Builder().url(uri).header("Accept-Language", language)

    fun networkFailure(host: String, stage: String, failure: Throwable) {
        reportDiagnostic(
            mapOf(
                "operation" to "network",
                "stage" to stage,
                "host" to host,
                "failure" to failure.javaClass.simpleName,
            )
        )
    }

    private fun open(req: Request, operation: GuestOperation): Response {
        if (requestsClosed.count == 0L) throw RequestFailed("Guest client requests were cancelled")
        return executeRequest(req, operation).also { reply ->
            if (reply.code != HTTP_OK) rejectStatus(req.url.host, reply)
        }
    }

    private fun executeRequest(req: Request, operation: GuestOperation): Response =
        try {
            if (permitsBootstrapRetry(operation, req.method)) {
                val budget = TimeUnit.MILLISECONDS.toNanos(http.callTimeoutMillis.toLong())
                bootstrapBackoff.read(budget, { requestsClosed.await(it, TimeUnit.NANOSECONDS) }) { remaining ->
                    if (requestsClosed.count == 0L) throw RequestFailed("Guest client requests were cancelled")
                    http.newCall(req).apply { timeout().timeout(remaining, TimeUnit.NANOSECONDS) }.execute()
                }
            } else http.newCall(req).execute()
        } catch (e: UnknownHostException) {
            connectionFailure(req.url.host, "dns", e)
        } catch (e: java.io.IOException) {
            connectionFailure(req.url.host, "transport", e)
        }

    private fun connectionFailure(host: String, stage: String, cause: java.io.IOException): Nothing {
        networkFailure(host, stage, cause)
        throw RequestFailed("Gemini connection failed (${cause.javaClass.simpleName})", cause)
    }

    private fun rejectStatus(host: String, reply: Response): Nothing {
        val status = reply.code
        reportDiagnostic(mapOf("operation" to "network", "stage" to "status", "host" to host, "status" to status))
        reply.close()
        throw when (status) {
            HTTP_TOO_MANY_REQUESTS -> UsageLimitExceeded("Gemini returned HTTP 429")
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> TemporarilyBlocked("Gemini returned HTTP $status")
            else -> RequestFailed("Gemini returned HTTP $status")
        }
    }
}

private fun Response.stream() =
    body?.byteStream() ?: throw RequestFailed("Gemini returned no response body")

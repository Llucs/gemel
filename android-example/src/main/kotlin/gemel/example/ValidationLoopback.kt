package gemel.example

import gemel.EmbeddedOpenAiServer
import gemel.GeminiGuest
import gemel.OpenAiPolicy
import java.net.HttpURLConnection
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

private const val LOOPBACK_CONNECT_TIMEOUT_MS = 5000
private const val LOOPBACK_READ_TIMEOUT_MS = 55_000
private const val HTTP_TOO_MANY_REQUESTS = 429

internal data class ValidationReply(val code: Int, val body: String, val contentType: String?)

internal class ValidationLoopback(private val checkRunning: () -> Unit) : AutoCloseable {
    private val localHttp = AtomicReference<HttpURLConnection?>()
    val key: String = UUID.randomUUID().toString()
    val auth = mapOf("Authorization" to "Bearer $key")
    var confirmedPort: Int? = null
    private var server: EmbeddedOpenAiServer? = null

    fun disconnect() {
        localHttp.get()?.disconnect()
    }

    fun start(policy: OpenAiPolicy, guest: GeminiGuest): EmbeddedOpenAiServer =
        EmbeddedOpenAiServer(policy, guest).start().also { server = it }

    override fun close() {
        server?.close()
    }

    fun probe(port: Int): Boolean =
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), LOOPBACK_CONNECT_TIMEOUT_MS)
            socket.soTimeout = LOOPBACK_CONNECT_TIMEOUT_MS
            socket.getOutputStream().apply {
                write(
                    "GET /healthz HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII))
                flush()
            }
            socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty().startsWith("HTTP/1.1 200")
        }

    fun request(
        port: Int,
        path: String,
        method: String = "GET",
        body: String? = null,
        sendKey: Boolean = true
    ): ValidationReply {
        checkRunning()
        val c = URL("http://127.0.0.1:$port$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        localHttp.set(c)
        try {
            checkRunning()
            c.instanceFollowRedirects = false
            c.connectTimeout = LOOPBACK_CONNECT_TIMEOUT_MS
            c.readTimeout = LOOPBACK_READ_TIMEOUT_MS
            c.requestMethod = method
            if (sendKey) c.setRequestProperty("Authorization", auth.getValue("Authorization"))
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            val stream = if (status < HTTP_BAD_REQUEST) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return ValidationReply(status, text, c.contentType)
        } finally {
            localHttp.compareAndSet(c, null)
            c.disconnect()
        }
    }
}

internal fun expectValidation(condition: Boolean, message: String) {
    check(condition) { message }
}

internal fun requireValidationSuccess(reply: ValidationReply) {
    if (reply.code in setOf(HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS))
        throw ValidationRestricted("HTTP ${reply.code}")
    expectValidation(reply.code == HTTP_OK, "HTTP ${reply.code}, expected 200")
}

internal fun validationCodeIn(text: String, code: Int) = Regex("\\b$code\\b").containsMatchIn(text)

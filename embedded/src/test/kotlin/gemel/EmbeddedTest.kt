package gemel

import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private val http =
    HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5))
        .build()

private class SequentialTestBackend(private val gate: CountDownLatch) : GeminiBackend {
    override fun listModels() = listOf(Model("auto", 0, "", "Auto", "auto", "synthetic-auto"))

    override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput {
        if (prompt in setOf("falha inicial", "falha parcial")) {
            if (prompt == "falha parcial") onDelta?.invoke("trecho entregue")
            throw java.io.IOException("controlled upstream I/O failure")
        }
        if (onDelta != null) {
            onDelta("primeiro")
            check(gate.await(10, TimeUnit.SECONDS)) {
                "first delta was not delivered before generation finished"
            }
            onDelta(" segundo")
        }
        return ModelOutput(
            "c_1",
            "r_1",
            "rc_1",
            "Auto",
            listOf(Candidate("rc_1", 0, "primeiro segundo", done = true)),
        )
    }
}

private fun restartAndProbe(backend: GeminiBackend) {
    val key = "key-test"
    repeat(5) {
        EmbeddedOpenAiServer(OpenAiPolicy(apiKeys = listOf(key), maxBodyBytes = 4096), backend).start().use { server ->
            val port = server.port
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 3000)
                socket.soTimeout = 3000
                socket
                    .getOutputStream()
                    .write(
                        "GET /healthz HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.US_ASCII)
                    )
                socket.getOutputStream().flush()
                check(
                    socket.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 200")
                )
            }
            val url = URL("http://127.0.0.1:$port/healthz")
            val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.connectTimeout = 3000
                connection.readTimeout = 3000
                check(
                    connection.responseCode == 200 &&
                        connection.inputStream.bufferedReader().use { r -> r.readText() } ==
                            "{\"status\":\"ok\"}"
                )
            } finally {
                connection.disconnect()
            }
        }
    }
    println(
        "PASS embedded JVM lifecycle: five independent listener starts and stops, raw TCP and URLConnection " +
            "verified on each port"
    )
}

fun main(args: Array<String>) {
    val gate = CountDownLatch(1)
    val live = args.firstOrNull() == "live"
    val guest = if (live) GeminiGuest(Duration.ofSeconds(60), "pt-BR") else null
    val backend = testBackend(guest, gate)
    check(
        runCatching { EmbeddedOpenAiServer(OpenAiPolicy(), backend).start() }.exceptionOrNull()
            is IllegalArgumentException
    )
    EmbeddedOpenAiServer(OpenAiPolicy(apiKeys = listOf("key-test"), maxBodyBytes = 160), backend).start().use { s ->
        val probe = ListenerProbe(s.port)
        probe.checkCatalog(live)
        if (!live) probe.checkConversationRoutes()
        probe.checkLimits()
        if (!live) probe.checkInterruptedStreams()
        probe.checkProgressiveStream(live, gate)
    }
    if (!live) restartAndProbe(backend)
    println(
        if (live) "PASS embedded Ktor listener: live guest catalog and live SSE reply"
        else
            "PASS embedded Ktor listener: actual JVM loopback socket, required auth, body limit and progressively " +
                "delivered SSE against controlled upstream"
    )
}

private fun testBackend(guest: GeminiGuest?, gate: CountDownLatch): GeminiBackend {
    return if (guest == null) SequentialTestBackend(gate)
    else
        object : GeminiBackend by guest {
            override fun generate(
                prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?
            ): ModelOutput =
                try {
                    guest.generate(prompt, options, onDelta)
                } catch (e: GeminiError) {
                    System.err.println(
                        "LIVE generation failed: ${e.javaClass.simpleName};" +
                            " ${e.cause?.javaClass?.simpleName ?: "no nested cause"}"
                    )
                    throw e
                }
        }
}

private class ListenerProbe(private val port: Int) {
    private fun request(
        path: String,
        method: String = "GET",
        body: String? = null,
        key: String? = null,
        seconds: Long = 15,
    ): HttpRequest {
        val b =
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
                .timeout(Duration.ofSeconds(seconds))
        if (key != null) b.header("Authorization", "Bearer $key")
        if (body != null) b.header("Content-Type", "application/json")
        return b.method(
                method,
                if (body == null) HttpRequest.BodyPublishers.noBody()
                else HttpRequest.BodyPublishers.ofString(body),
            )
            .build()
    }

    private fun string(
        path: String,
        method: String = "GET",
        body: String? = null,
        key: String? = "key-test",
        seconds: Long = 15,
    ) =
        http.send(
            request(path, method, body, key, seconds),
            HttpResponse.BodyHandlers.ofString(),
        )

    fun checkCatalog(live: Boolean) {
        val health = string("/healthz", key = null)
        check(health.statusCode() == 200 && health.body() == "{\"status\":\"ok\"}") {
            "health failed: ${health.statusCode()}"
        }
        check(string("/v1/models", key = null).statusCode() == 401)
        val models = string("/v1/models", seconds = if (live) 65 else 15)
        check(
            models.statusCode() == 200 && Regex("\"id\":\"auto\"").containsMatchIn(models.body())
        ) {
            "models failed: ${models.statusCode()}"
        }
        if (live) println("PASS embedded live catalog: HTTP 200; auto offered")
    }

    fun checkConversationRoutes() {
        val created = string("/conversations", "POST", """{"model":"auto"}""")
        check(created.statusCode() == 201)
        val id =
            checkNotNull(Regex("\"id\":\"(conv_[0-9a-f]{32})\"").find(created.body()))
                .groupValues[1]
        val canonical = "/conversations/$id"
        val redirected = string("$canonical/", "DELETE")
        check(
            redirected.statusCode() == 307 &&
                redirected.body().isEmpty() &&
                redirected.headers().firstValue("Location").orElse(null) == canonical
        )
        val query = "trace=%E2%9C%93&flag=1&flag=a+b&empty="
        val redirectWithQuery =
            string("$canonical/messages/?$query", "POST", """{"content":"must not generate"}""")
        val status = redirectWithQuery.statusCode()
        val bodyLength = redirectWithQuery.body().length
        val location = redirectWithQuery.headers().firstValue("Location").orElse(null)
        val expectedLocation = "$canonical/messages?$query"
        check(status == 307 && bodyLength == 0 && location == expectedLocation) {
            "POST redirect: status=$status (expected 307), bodyLength=$bodyLength (expected 0), " +
                "location=$location (expected $expectedLocation)"
        }
        println(
            "PASS embedded POST redirect contract: status=$status bodyLength=$bodyLength location=$location"
        )
        check(string("$canonical?$query").statusCode() == 200)
        val getMessages = string("$canonical/messages", key = null)
        check(
            getMessages.statusCode() == 405 &&
                getMessages.headers().firstValue("Allow").orElse(null) == "POST"
        )
        check(string(canonical, key = null).statusCode() == 401)
        val unchanged = string(canonical)
        check(unchanged.statusCode() == 200 && "\"turns\":0" in unchanged.body())
        check(
            string(canonical, "DELETE").statusCode() == 204 && string(canonical).statusCode() == 404
        )
        println(
            "PASS embedded conversation routing: redirect did not delete; exact route remained authenticated"
        )
    }

    fun checkLimits() {
        check(string("/v1/chat/completions", "POST", "!".repeat(180)).statusCode() == 413)
        check(string("/v1/chat/completions", "POST", "{").statusCode() == 400)
    }

    fun checkInterruptedStreams() {
        for (text in listOf("falha inicial", "falha parcial")) {
            val req =
                """{"model":"auto","stream":true,"messages":[{"role":"user","content":"$text"}]}"""
            val interrupted = string("/v1/chat/completions", "POST", req)
            check(interrupted.statusCode() == 200)
            val frames =
                interrupted.body().lineSequence().filter { it.startsWith("data: ") }.toList()
            val last = frames.lastIndex
            check(
                frames[last] == "data: [DONE]" &&
                    frames[last - 1] ==
                        """data: {"error":{"message":"upstream request """ +
                            """failed","type":"upstream_error","param":null,"code":null}}"""
            )
            if (text == "falha parcial") check(last == 2 && "trecho entregue" in frames[0])
            else check(last == 1)
            check(frames.none { "\"finish_reason\":\"stop\"" in it })
        }
    }

    fun checkProgressiveStream(live: Boolean, gate: CountDownLatch) {
        val body =
            "{\"model\":\"auto\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"Responda apenas " +
                "com o código 5179.\"}]}"
        val response =
            http.send(
                request(
                    "/v1/chat/completions",
                    "POST",
                    body,
                    "key-test",
                    if (live) 70 else 15,
                ),
                HttpResponse.BodyHandlers.ofInputStream(),
            )
        check(response.statusCode() == 200)
        response.body().bufferedReader().use { reader ->
            val line = reader.readLine()
            if (live) {
                val reply = line + "\n" + reader.readText()
                val gotCode = Regex("\\b5179\\b").containsMatchIn(reply)
                val terminated = "data: [DONE]" in reply
                val err =
                    Regex("\"type\":\"(permission_error|rate_limit_error|upstream_error)\"")
                        .find(reply)
                        ?.groupValues
                        ?.get(1)
                check(gotCode && terminated && err == null) {
                    "live SSE: code=$gotCode, DONE=$terminated, error=${err ?: "none"}"
                }
            } else {
                check(line.contains("primeiro")) {
                    "first SSE frame did not reach the reader before the controlled upstream completed"
                }
                gate.countDown()
                val rest = reader.readText()
                check(" segundo" in rest && "data: [DONE]" in rest)
            }
        }
    }
}

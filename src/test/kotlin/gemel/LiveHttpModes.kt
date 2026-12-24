package gemel

import com.google.gson.JsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

internal fun liveHttpModes(mode: String): Int {
    val guest = GeminiGuest(Duration.ofSeconds(60), "pt-BR", diagnostics = true)
    val http =
        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(6)).build()
    val key = UUID.randomUUID().toString()
    OpenAiServer(guest, port = 0, policy = OpenAiPolicy(apiKeys = listOf(key))).start().use { listener ->
        fun send(method: String, path: String, body: Any? = null): HttpResponse<String> {
            val request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:${listener.address.port}$path"))
                    .timeout(Duration.ofSeconds(72))
                    .header("Authorization", "Bearer $key")
            if (body != null) request.header("Content-Type", "application/json")
            return http.send(
                request
                    .method(
                        method,
                        if (body == null) HttpRequest.BodyPublishers.noBody()
                        else HttpRequest.BodyPublishers.ofString(json(body)))
                    .build(),
                HttpResponse.BodyHandlers.ofString())
        }
        fun status(r: HttpResponse<String>, expect: Int) {
            check(r.statusCode() == expect) { "HTTP ${r.statusCode()} instead of $expect" }
        }
        if (mode == "json") {
            val messages =
                listOf(
                    mapOf(
                        "role" to "user",
                        "content" to
                            "Reply with a JSON object whose only key is marcador and whose value is the number 62549."))
            val result =
                send(
                    "POST",
                    "/v1/chat/completions",
                    mapOf(
                        "model" to "auto",
                        "messages" to messages,
                        "response_format" to mapOf("type" to "json_object")))
            status(result, 200)
            val text = parse(result.body()).prop("choices").at(0).prop("message").prop("content").str()!!
            val parsed = parse(text) as JsonObject
            check(parsed.prop("marcador").int() == 62549) { "response did not include marker as a JSON number" }
            println("PASS LIVE JSON mode: a real request returned the expected JSON object through loopback HTTP")
            return 2
        }
        val entry = send("POST", "/v1/conversations", mapOf("model" to "auto", "temporary" to false))
        status(entry, 201)
        val id = parse(entry.body()).prop("id").str()!!
        check(Regex("conv_[0-9a-f]{32}").matches(id)) { "unexpected session ID" }
        val path = "/v1/conversations/$id"
        val msg = send("POST", "$path/messages", mapOf("content" to "Reply only with the code 15391."))
        status(msg, 200)
        val payload = parse(msg.body())
        check(
            payload.prop("conversation_id").str() == id &&
                Regex("\\b15391\\b").containsMatchIn(payload.prop("content").str().orEmpty())) {
                "missing or incorrect conversation message"
            }
        val state = send("GET", path)
        status(state, 200)
        check(parse(state.body()).prop("turns").int() == 1) { "conversation did not record the completed turn" }
        status(send("DELETE", path), 204)
        status(send("GET", path), 404)
        println(
            "PASS LIVE conversation routes: created entry, sent a real Gemini message, confirmed turn, deleted entry")
        return 8
    }
}

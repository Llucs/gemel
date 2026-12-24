package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.net.HttpURLConnection.HTTP_BAD_METHOD
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_CREATED
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_NO_CONTENT
import java.net.HttpURLConnection.HTTP_OK
import java.time.Duration

private const val DEFAULT_CONVERSATION_TTL_SECONDS = 1800.0
private const val MAX_CONVERSATION_TTL_SECONDS = 86_400.0
private const val MAX_CONVERSATIONS = 1000

internal class OpenAiConversationRoutes(private val backend: GeminiBackend, private val maxBodyBytes: Int) {
    private val conversations = ConversationRegistry(backend)

    fun create(x: AdapterExchange, owner: String) {
        val req = readHttpBody(x, maxBodyBytes)
        val ttl = conversationTtl(req.prop("ttl"))
        val model = model(req)
        val temporary = truth(req.prop("temporary"))
        withMappedUpstream(UpstreamFailure.CREATE_CONVERSATION) {
            backend.resolveModel(model)
            respondHttp(x, HTTP_CREATED, conversations.create(owner, model, temporary, ttl).summary())
        }
    }

    private fun conversationTtl(value: JsonElement?): Double {
        if (value == null || value.isJsonNull) return DEFAULT_CONVERSATION_TTL_SECONDS
        val seconds = (value as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble
        return seconds?.takeIf { it.isFinite() && it > 0 && it <= MAX_CONVERSATION_TTL_SECONDS }
            ?: throw HttpProblem(HTTP_BAD_REQUEST, "ttl must be positive and at most 86400 seconds")
    }

    fun dispatch(x: AdapterExchange, matched: RouteMatch, method: String, owner: String) {
        val id = requireNotNull(matched.conversationId)
        val item = conversations.get(id, owner) ?: throw HttpProblem(HTTP_NOT_FOUND, "Conversation not found")
        when {
            matched.route == AdapterRoute.CONVERSATION && method == "GET" -> respondHttp(x, HTTP_OK, item.summary())
            matched.route == AdapterRoute.CONVERSATION && method == "DELETE" -> removeConversation(x, id, owner)
            matched.route == AdapterRoute.CONVERSATION_MESSAGES && method == "POST" ->
                sendConversationMessage(x, id, item.chat)
            else -> throw HttpProblem(HTTP_BAD_METHOD, "Method not allowed")
        }
    }

    private fun removeConversation(x: AdapterExchange, id: String, owner: String) {
        if (!conversations.delete(id, owner)) throw HttpProblem(HTTP_NOT_FOUND, "Conversation not found")
        respondHttp(x, HTTP_NO_CONTENT, null)
    }

    private fun sendConversationMessage(x: AdapterExchange, id: String, chat: ChatSession) {
        val req = readHttpBody(x, maxBodyBytes)
        val content = req.prop("content") ?: req.prop("prompt")
        val rawModel = req.prop("model")
        if (content !is JsonArray && content.str() == null)
            throw HttpProblem(HTTP_BAD_REQUEST, "content must be a string or message parts")
        val response = withMappedUpstream {
            val override =
                if (!truth(rawModel)) chat.model
                else rawModel.str() ?: throw InvalidModel("Model name must be a non-empty string")
            if (content is JsonArray) {
                val msg =
                    JsonArray().apply {
                        add(
                            JsonObject().apply {
                                addProperty("role", "user")
                                add("content", content)
                            })
                    }
                val prepared = prepareMessages(msg, allowLocal = false)
                chat.generate(prepared.prompt, override, prepared.attachments)
            } else chat.generate(content.str().orEmpty(), override)
        }
        respondHttp(
            x,
            HTTP_OK,
            mapOf(
                "id" to "msg_${uid()}",
                "object" to "conversation.message",
                "conversation_id" to id,
                "model" to response.backendModel,
                "content" to response.text,
                "response" to response.toMap()))
    }

    private fun model(req: JsonObject) =
        if (req.has("model")) req.prop("model").str() ?: throw HttpProblem(HTTP_BAD_REQUEST, "model must be a string")
        else DEFAULT_MODEL
}

private class ConversationRegistry(private val backend: GeminiBackend) {
    data class Entry(val id: String, val owner: String, val chat: ChatSession, val created: Long, val expiry: Long) {
        fun summary(): Map<String, Any> =
            mapOf(
                "id" to id,
                "object" to "conversation",
                "model" to chat.model,
                "created" to created,
                "expires_in" to ((expiry - System.nanoTime()) / HTTP_NANOS_PER_SECOND).coerceAtLeast(0),
                "turns" to chat.turn.index)
    }

    private val items = mutableMapOf<String, Entry>()

    private fun purge() {
        val time = System.nanoTime()
        items.values.removeIf { it.expiry <= time }
    }

    @Synchronized
    fun create(owner: String, model: String, temporary: Boolean, ttl: Double): Entry {
        purge()
        require(items.size < MAX_CONVERSATIONS) { "conversation limit reached" }
        val span = (ttl * HTTP_NANOS_PER_SECOND).toLong().coerceAtLeast(1)
        val x =
            Entry(
                "conv_${uid()}",
                owner,
                backend.newChat(model, temporary, ttl = Duration.ofNanos(span)),
                epochSeconds(),
                System.nanoTime() + span)
        items[x.id] = x
        return x
    }

    @Synchronized
    fun get(id: String, owner: String): Entry? {
        purge()
        return items[id]?.takeIf { equalHttpIdentity(it.owner, owner) }
    }

    @Synchronized
    fun delete(id: String, owner: String): Boolean {
        if (get(id, owner) == null) return false
        return items.remove(id) != null
    }
}

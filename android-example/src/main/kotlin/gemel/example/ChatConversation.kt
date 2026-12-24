package gemel.example

import gemel.ChatSession
import gemel.GeminiGuest
import gemel.InvalidModel
import gemel.ProtocolMismatch
import gemel.TemporarilyBlocked
import gemel.UsageLimitExceeded
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration

private const val CHAT_TIMEOUT_SECONDS = 60L
internal const val MAX_RESTORED_MESSAGE_CHARS = 4000
private const val MAX_ERROR_CAUSE_DEPTH = 8

internal data class ChatMessage(val user: Boolean, val text: String, val display: String = text)

internal class ChatConversation {
    val guest = GeminiGuest(Duration.ofSeconds(CHAT_TIMEOUT_SECONDS), "pt-BR", diagnostics = true)
    var chat: ChatSession? = null
    var currentModel = ""
        private set

    fun openChat(): ChatSession {
        val models = guest.listModels()
        currentModel =
            models.firstOrNull { it.id == "auto" }?.id
                ?: models.firstOrNull()?.id
                ?: throw InvalidModel("empty live catalog")
        return guest.newChat(currentModel).also { chat = it }
    }
}

internal fun restoredChatHistory(old: List<ChatMessage>, current: String) =
    JsonArray().apply {
        fun addMessage(user: Boolean, text: String) =
            add(
                JsonObject().apply {
                    addProperty("role", if (user) "user" else "assistant")
                    addProperty("content", text)
                })
        old.forEach { addMessage(it.user, it.text.take(MAX_RESTORED_MESSAGE_CHARS)) }
        addMessage(true, current)
    }

internal fun chatErrorLabel(error: Throwable, lastHost: Any?): Int {
    if (error is UsageLimitExceeded || error is TemporarilyBlocked) {
        return if (error is UsageLimitExceeded) R.string.chat_rate else R.string.chat_refused
    }
    val chain = generateSequence(error) { it.cause }.take(MAX_ERROR_CAUSE_DEPTH).toList()
    return when {
        chain.any { it is UnknownHostException } -> R.string.chat_dns
        chain.any { it is SocketTimeoutException } -> R.string.chat_timeout
        chain.any { it is SocketException } -> R.string.chat_socket
        error is ProtocolMismatch -> R.string.chat_protocol
        error is InvalidModel -> R.string.chat_model_unavailable
        lastHost == "content-push.googleapis.com" -> R.string.chat_upload_failed
        else -> R.string.chat_network_error
    }
}

internal fun presentReply(view: ReplyText, text: String, timer: TurnTiming) {
    if (timer.assigned == null && text.isNotBlank()) {
        timer.assigned = System.nanoTime()
        view.afterDraw = { timer.drawn = System.nanoTime() }
    }
    view.text = text
}

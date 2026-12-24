package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import java.net.URLEncoder
import java.time.Duration
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

const val DEFAULT_MODEL = "3.5-flash-lite"

open class GeminiError(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class InvalidModel(message: String) : GeminiError(message)

class EmptyPrompt(message: String = "Prompt is empty") : GeminiError(message)

class UsageLimitExceeded(message: String) : GeminiError(message)

class TemporarilyBlocked(message: String) : GeminiError(message)

open class RequestFailed(message: String, cause: Throwable? = null) : GeminiError(message, cause)

class ProtocolMismatch(
    val operation: String,
    detail: String,
    val classification: String = "incompatible",
) : RequestFailed("$operation protocol $classification: $detail")

internal class StreamInterrupted(message: String, cause: Throwable) : RequestFailed(message, cause)

class InvalidToolEnvelopeJSON(message: String, cause: Throwable? = null) :
    RequestFailed(message, cause)

internal fun uid() = UUID.randomUUID().toString().replace("-", "")

internal const val MAX_PROMPT = 200_000

private const val DEFAULT_CHAT_TTL_MINUTES = 30L
private const val DEFAULT_GUEST_TIMEOUT_SECONDS = 60L
private const val MAX_LANGUAGE_TAG_CHARS = 32
private const val MAX_TURN_INDEX = 1000
private const val CATALOG_FRESH_MINUTES = 10L

data class Citation(val url: String, val title: String) {
    internal fun toWire() = mapOf("url" to url, "title" to title)
}

data class Candidate(
    val rcid: String,
    val index: Int,
    val text: String,
    val thoughts: String = "",
    val done: Boolean = false,
    val citations: List<Citation> = emptyList(),
    val images: List<String> = emptyList(),
    val artifacts: List<Map<String, Any?>> = emptyList(),
) {
    init {
        require(index >= 0) { "candidate index must be a non-negative integer" }
    }

    fun toMap(): Map<String, Any?> =
        mapOf(
            "index" to index,
            "rcid" to rcid,
            "text" to text,
            "thoughts" to thoughts,
            "done" to done,
            "citations" to citations.map(Citation::toWire),
            "images" to images.toList(),
            "artifacts" to artifacts.toList(),
        )
}

data class ModelOutput(
    val cid: String,
    val rid: String,
    val rcid: String,
    val model: String,
    val candidates: List<Candidate>,
    @Volatile var chosen: Int = 0,
    val requested: String = model,
    val backendModel: String = model,
) {
    val selected
        get() = candidates.getOrNull(chosen)

    val text
        get() = selected?.text.orEmpty()

    val thoughts
        get() = selected?.thoughts.orEmpty()

    fun toMap(): Map<String, Any?> =
        mapOf(
            "cid" to cid,
            "rid" to rid,
            "rcid" to rcid,
            "model" to model,
            "requested" to requested,
            "backend_model" to backendModel,
            "chosen" to chosen,
            "candidates" to candidates.map(Candidate::toMap),
        )

    override fun toString() = text
}

data class Model(
    val id: String,
    val mode: Int,
    val description: String,
    val display: String,
    val short: String,
    val internalId: String,
    val verified: Boolean = true,
    val source: String = "live-catalog (otAQ7b)",
) {
    val backendModel: String
        get() = display

    fun toMap(): Map<String, Any> =
        mapOf(
            "id" to id,
            "mode" to mode,
            "description" to description,
            "display" to display,
            "short" to short,
            "internal_id" to internalId,
            "verified" to verified,
            "source" to source,
            "backend_model" to backendModel,
        )
}

data class Turn(
    val cid: String = "",
    val rid: String = "",
    val rcid: String = "",
    val index: Int = if (cid.isEmpty()) 0 else 1,
)

private fun modelLookupKey(name: String): String =
    when {
        name.isBlank() -> throw InvalidModel("Model name must be a non-empty string")
        "@think=" in name -> throw InvalidModel("Thinking control is not supported by guest backend: $name")
        else -> name.trim().lowercase(Locale.ROOT)
    }

interface GeminiBackend {
    fun listModels(): List<Model>

    fun resolveModel(name: String): Model {
        val key = modelLookupKey(name)
        val models = listModels()
        return models.firstOrNull { entry ->
            listOf(entry.id, entry.display, entry.short, entry.internalId).any {
                key == it.lowercase(Locale.ROOT) ||
                    key.removePrefix("gemini-") == it.lowercase(Locale.ROOT)
            }
        }
            ?: throw InvalidModel(
                "Unknown model: $name. Available (live): ${models.joinToString(", ") { it.id }}"
            )
    }

    fun generate(
        prompt: String,
        options: GenerationOptions = GenerationOptions(),
        onDelta: ((String) -> Unit)? = null,
    ): ModelOutput

    fun newChat(
        model: String = DEFAULT_MODEL,
        temporary: Boolean? = null,
        metadata: List<String>? = null,
        ttl: Duration? = Duration.ofMinutes(DEFAULT_CHAT_TTL_MINUTES),
        maxTurns: Int? = 100,
    ) = ChatSession(this, model, temporary, metadata, ttl, maxTurns)
}

/**
 * Unofficial client for the publicly offered web guest session. Auth, blocks and quotas are never
 * retried.
 */
class GeminiGuest
@JvmOverloads
constructor(
    val timeout: Duration = Duration.ofSeconds(DEFAULT_GUEST_TIMEOUT_SECONDS),
    val language: String = "en",
    val temporary: Boolean = false,
    val diagnostics: Boolean = false,
    val debug: Boolean = false,
) : GeminiBackend {
    init {
        require(!timeout.isNegative && !timeout.isZero)
        require(language.isNotBlank() && language.length <= MAX_LANGUAGE_TAG_CHARS)
    }

    private val wire = GuestRequestWire(language)
    private val transport = GuestTransport(timeout, language) { lastDiagnostic = it }
    private val requests = GuestRequests(this, language, transport) { lastDiagnostic = it }

    /** Cancels active HTTP calls and prevents new requests on this guest instance. */
    fun cancelRequests() = transport.cancelRequests()

    private var cached: List<Model> = emptyList()
    private var cachedAt = 0L
    @Volatile
    var lastDiagnostic: Map<String, Any?>? = null
        private set

    /** Observes synchronous calls made in [block], on the current thread only. */
    fun <T> measureCalls(observer: (GuestTiming) -> Unit, block: () -> T): T =
        transport.measureCalls(observer, block)

    fun init(): GeminiGuest {
        requests.ensure()
        return this
    }

    @Synchronized
    override fun listModels(): List<Model> {
        if (
            cached.isNotEmpty() &&
                System.nanoTime() - cachedAt < TimeUnit.MINUTES.toNanos(CATALOG_FRESH_MINUTES)
        ) {
            return cached.toList()
        }
        return requests.fetchCatalog()
            .also {
                cached = it
                cachedAt = System.nanoTime()
            }
            .toList()
    }

    override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput {
        val turn = options.turn
        validatePrompt(prompt)
        require(turn.index in 0..MAX_TURN_INDEX) { "turn_index must be between 0 and 1000" }
        val prepared = prepareAttachments(options.attachments)
        val selected = resolveModel(options.model)
        val upload = prepared.map(requests::upload).ifEmpty { null }
        val inner =
            wire.build(prompt, turn, upload, options.temporary ?: temporary, selected.mode)
        val measuring = transport.measuring
        var lineReadyAt = 0L
        val observedDelta =
            if (!measuring || onDelta == null) onDelta
            else {
                var first = true
                val callback: (String) -> Unit = { text ->
                    if (first && text.isNotBlank()) {
                        first = false
                        transport.record(
                            GuestOperation.GENERATE,
                            GuestStage.FIRST_TEXT_FRAME_READY,
                            lineReadyAt,
                        )
                        transport.record(GuestOperation.GENERATE, GuestStage.FIRST_USEFUL_DELTA)
                    }
                    onDelta(text)
                }
                callback
            }
        val state = StreamState(turn, selected.id, observedDelta, diagnostics)
        try {
            val req =
                requests.post(
                    GENERATE_PATH,
                    listOf(null, json(inner)),
                )
            transport.receive(req, GuestOperation.GENERATE) { body ->
                if (onDelta == null) readBound(body).lineSequence().forEach { state.consume(it) }
                else
                    lines(body) { line, tail ->
                        if (measuring) lineReadyAt = System.nanoTime()
                        state.consume(line, tail)
                    }
            }
        } catch (e: java.io.IOException) {
            transport.networkFailure("gemini.google.com", "response_body", e)
            if (onDelta != null)
                throw StreamInterrupted("Gemini stream failed after response started", e)
            throw RequestFailed("Gemini response read failed (${e.javaClass.simpleName})", e)
        }
        if (debug && state.rejected != 0)
            java.util.logging.Logger.getLogger(GeminiGuest::class.java.name)
                .warning("Gemini stream rejected ${state.rejected} malformed frame(s)")
        lastDiagnostic = state.summary()
        return state.finish().also {
            transport.record(GuestOperation.GENERATE, GuestStage.GENERATION_COMPLETE)
        }
    }

    fun ask(
        prompt: String,
        model: String = DEFAULT_MODEL,
        attachments: List<Attachment> = emptyList(),
    ) = generate(prompt, GenerationOptions(model, attachments = attachments))

    fun ask(messages: JsonArray, model: String = DEFAULT_MODEL) = ask(messages, model, Turn())

    fun ask(
        prompt: String,
        model: String,
        turn: Turn,
        temporary: Boolean? = null,
        attachments: List<Attachment> = emptyList(),
    ) = generate(prompt, GenerationOptions(model, turn, temporary, attachments))

    fun ask(messages: JsonArray, model: String, turn: Turn, temporary: Boolean? = null) =
        prepareMessages(messages, allowLocal = true).let {
            generate(it.prompt, GenerationOptions(model, turn, temporary, it.attachments))
        }

    fun streamText(prompt: String, options: GenerationOptions = GenerationOptions(), onDelta: (String) -> Unit) =
        generate(prompt, options, onDelta)

    fun streamText(
        messages: JsonArray,
        model: String = DEFAULT_MODEL,
        turn: Turn = Turn(),
        temporary: Boolean? = null,
        onDelta: (String) -> Unit,
    ) =
        prepareMessages(messages, allowLocal = true).let {
            generate(it.prompt, GenerationOptions(model, turn, temporary, it.attachments), onDelta)
        }

    override fun newChat(
        model: String,
        temporary: Boolean?,
        metadata: List<String>?,
        ttl: Duration?,
        maxTurns: Int?,
    ): ChatSession = super.newChat(model, temporary ?: this.temporary, metadata, ttl, maxTurns)

    companion object {
        private const val GENERATE_PATH = "/_/BardChatUi/data/assistant.lamda.BardFrontendService/StreamGenerate"
    }
}

internal fun encode(s: String) = URLEncoder.encode(s, "UTF-8")

internal fun validatePrompt(s: String): String {
    if (s.isBlank()) throw EmptyPrompt()
    if (s.codePointCount(0, s.length) > MAX_PROMPT)
        throw EmptyPrompt("Prompt exceeds maximum length of $MAX_PROMPT characters")
    return s
}

internal fun parseGuestResponse(
    raw: String,
    model: String,
    turn: Turn = Turn(),
    onDelta: ((String) -> Unit)? = null,
): ModelOutput {
    val state = StreamState(turn, model, onDelta)
    // This internal regression hook exercises the bounded streaming reader.
    lines(raw.byteInputStream()) { line, tail -> state.consume(line, tail) }
    return state.finish(requireFrames = true)
}

internal fun diagnoseGuestResponse(raw: String): Map<String, Any?> {
    val state = StreamState(Turn(), "auto", null, diagnostics = true)
    raw.lineSequence().forEach { state.consume(it) }
    return state.snapshot()
}

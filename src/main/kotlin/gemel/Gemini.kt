package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import java.net.URLEncoder
import java.time.Duration
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Default requested guest model ID. Check [GeminiBackend.listModels] for availability. */
const val DEFAULT_MODEL = "3.5-flash-lite"

/** Base failure for library-level model operations and session state. */
open class GeminiError(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** The requested model is invalid, unavailable, or uses an unsupported selector. */
class InvalidModel(message: String) : GeminiError(message)

/** The prompt is blank or exceeds the guest text limit. */
class EmptyPrompt(message: String = "Prompt is empty") : GeminiError(message)

/** The guest backend reported a usage limit. Gemel does not retry around the limit. */
class UsageLimitExceeded(message: String) : GeminiError(message)

/** The guest backend reported a temporary restriction. Gemel stops the request. */
class TemporarilyBlocked(message: String) : GeminiError(message)

/** A request could not complete or its response could not be used. Inspect its cause when present. */
open class RequestFailed(message: String, cause: Throwable? = null) : GeminiError(message, cause)

/**
 * The response did not match the expected guest protocol.
 *
 * @property operation Operation where the mismatch occurred.
 * @property classification Mismatch category, such as `incompatible`.
 * @param detail Problem description used in the exception message.
 */
class ProtocolMismatch(
    val operation: String,
    detail: String,
    val classification: String = "incompatible",
) : RequestFailed("$operation protocol $classification: $detail")

internal class StreamInterrupted(message: String, cause: Throwable) : RequestFailed(message, cause)

/** An explicit tool envelope contains invalid JSON, rather than an ordinary text reply. */
class InvalidToolEnvelopeJSON(message: String, cause: Throwable? = null) :
    RequestFailed(message, cause)

internal fun uid() = UUID.randomUUID().toString().replace("-", "")

internal const val MAX_PROMPT = 200_000

private const val DEFAULT_CHAT_TTL_MINUTES = 30L
private const val DEFAULT_GUEST_TIMEOUT_SECONDS = 60L
private const val MAX_LANGUAGE_TAG_CHARS = 32
private const val MAX_TURN_INDEX = 1000
private const val CATALOG_FRESH_MINUTES = 10L

/**
 * Source metadata supplied with an answer. Gemel does not verify or fetch the source.
 *
 * @property url Source address supplied by the model.
 * @property title Source title, which may be empty.
 */
data class Citation(val url: String, val title: String) {
    internal fun toWire() = mapOf("url" to url, "title" to title)
}

/**
 * One alternative in a model response. Text and artifact data are untrusted.
 *
 * @property rcid Opaque backend candidate identifier.
 * @property index Nonnegative candidate index reported by the decoder.
 * @property text Raw answer text, including provider markup.
 * @property thoughts Separate model-supplied text, if present.
 * @property done Whether the candidate carried a completion marker.
 * @property citations Source metadata, if supplied.
 * @property images Image references, not automatically downloaded by the parser.
 * @property artifacts Parsed metadata such as images and suggestions.
 */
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

    /** Exports this value as a map using Gemel response field names. */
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

/**
 * Final result with raw text, guest turn identifiers and candidate metadata.
 *
 * @property cid Opaque conversation identifier.
 * @property rid Opaque response identifier.
 * @property rcid Opaque result candidate identifier.
 * @property model Model ID or label reported for the output.
 * @property candidates Candidate list in decoded order.
 * @property chosen Position in [candidates], not [Candidate.index]. Changing it alone does not update a session.
 * @property requested Requested model reported for this output.
 * @property backendModel Backend model label, when supplied.
 */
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
    /** Candidate at [chosen], or `null` if that position is outside [candidates]. */
    val selected
        get() = candidates.getOrNull(chosen)

    /** Raw text from [selected], or an empty string if there is no selection. */
    val text
        get() = selected?.text.orEmpty()

    /** Separate model-supplied text from [selected], or an empty string. */
    val thoughts
        get() = selected?.thoughts.orEmpty()

    /** Exports this value as a map using Gemel response field names. */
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

    /** Returns the selected raw [text]. Avoid logging it if the response is private. */
    override fun toString() = text
}

/**
 * An entry from a backend model catalog. IDs and availability can change.
 *
 * @property id Catalog ID to pass to generation.
 * @property mode Backend mode code, not an ordinal for UI sorting.
 * @property description Catalog description.
 * @property display Display label.
 * @property short Short model alias.
 * @property internalId Opaque provider identifier.
 * @property verified Whether the entry is marked verified.
 * @property source Catalog source label.
 */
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
    /** Display label for this catalog entry, equivalent to [display]. */
    val backendModel: String
        get() = display

    /** Exports this catalog entry using Gemel model field names. */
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

/**
 * Opaque continuation state for callers not using [ChatSession]. Call [Turn] with no arguments for a new turn.
 *
 * @property cid Conversation identifier.
 * @property rid Response identifier.
 * @property rcid Candidate identifier.
 * @property index Turn index; guest generation accepts 0 through 1000.
 */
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

/** Synchronous model backend used by [ChatSession] and the OpenAI-compatible adapters. */
interface GeminiBackend {
    /** Returns the catalog. It can use the network; an entry is not a quota guarantee. */
    fun listModels(): List<Model>

    /**
     * Resolves a catalog ID, display label, short alias or internal ID without case sensitivity.
     *
     * @throws InvalidModel if [name] is blank, unsupported or absent from the catalog.
     */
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

    /**
     * Produces a final [ModelOutput] with optional incremental text on the calling thread.
     *
     * @param prompt User text to send.
     * @param options Model, continuation, temporary mode and attachments.
     * @param onDelta Optional synchronous callback. A partial stream can be followed by failure.
     * @throws GeminiError if the backend cannot complete the request.
     */
    fun generate(
        prompt: String,
        options: GenerationOptions = GenerationOptions(),
        onDelta: ((String) -> Unit)? = null,
    ): ModelOutput

    /**
     * Creates a session without calling the model. Use one session per conversation.
     *
     * @param model Default model ID.
     * @param temporary Temporary-mode override; `null` leaves backend defaults.
     * @param metadata Optional conversation, response and candidate IDs, in that order.
     * @param ttl Positive idle lifetime; `null` disables expiry.
     * @param maxTurns Positive turn limit; `null` disables it.
     */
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
 * retried. Run blocking calls off Android's main thread.
 *
 * @property timeout Positive HTTP timeout used by guest transport.
 * @property language Nonblank language tag of up to 32 characters.
 * @property temporary Default temporary-conversation setting.
 * @property diagnostics Whether to include additional diagnostic detail.
 * @property debug Whether to log how many response frames were rejected.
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
    /** Last diagnostic summary, or `null`. Its shape is not a stable wire contract. */
    @Volatile
    var lastDiagnostic: Map<String, Any?>? = null
        private set

    /** Observes synchronous calls made in [block], on the current thread only. */
    fun <T> measureCalls(observer: (GuestTiming) -> Unit, block: () -> T): T =
        transport.measureCalls(observer, block)

    /** Initializes the guest session and returns this client. It can make a blocking web request. */
    fun init(): GeminiGuest {
        requests.ensure()
        return this
    }

    /** Returns a snapshot of the guest catalog, using the client cache while it is fresh. */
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

    /**
     * Sends a validated guest request; blocks until completion or failure.
     *
     * @throws EmptyPrompt for blank or oversized input.
     * @throws IllegalArgumentException for invalid options or attachments.
     * @throws InvalidModel if the catalog does not support the requested model.
     * @throws RequestFailed if transport or protocol handling cannot complete.
     */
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

    /** Generates one reply from a new [Turn]. Use [newChat] to retain state across replies. */
    fun ask(
        prompt: String,
        model: String = DEFAULT_MODEL,
        attachments: List<Attachment> = emptyList(),
    ) = generate(prompt, GenerationOptions(model, attachments = attachments))

    /** Generates from a JSON message array in a new turn. Only pass trusted local paths. */
    fun ask(messages: JsonArray, model: String = DEFAULT_MODEL) = ask(messages, model, Turn())

    /** Generates with caller-owned continuation state and an optional temporary override. */
    fun ask(
        prompt: String,
        model: String,
        turn: Turn,
        temporary: Boolean? = null,
        attachments: List<Attachment> = emptyList(),
    ) = generate(prompt, GenerationOptions(model, turn, temporary, attachments))

    /** Generates from JSON messages and continuation state. Only pass trusted local paths. */
    fun ask(messages: JsonArray, model: String, turn: Turn, temporary: Boolean? = null) =
        prepareMessages(messages, allowLocal = true).let {
            generate(it.prompt, GenerationOptions(model, turn, temporary, it.attachments))
        }

    /** Calls a synchronous callback with raw text deltas and returns the final output. */
    fun streamText(prompt: String, options: GenerationOptions = GenerationOptions(), onDelta: (String) -> Unit) =
        generate(prompt, options, onDelta)

    /** Streams JSON message input with optional continuation state. Only pass trusted local paths. */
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

    /** Creates a session that inherits this client's [temporary] setting unless overridden. */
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

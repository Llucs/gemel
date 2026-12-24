package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.InputStream
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.Duration
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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
private const val MAX_TIMING_RECORDS = 128
private const val REQUEST_COUNTER_FLOOR = 100_000L
private const val REQUEST_COUNTER_SPAN = 900_000L
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val MIN_BUILD_LABEL_CHARS = 5
private const val MAX_BUILD_LABEL_CHARS = 512
private const val MAX_UPLOAD_REFERENCE_CHARS = 8192
private const val MAX_TURN_INDEX = 1000
private const val CATALOG_FRESH_MINUTES = 10L
private const val GENERATE_REQUEST_FIELDS = 80
// The input fields below carry prompt and file data, language, and turn IDs.
// The seeded-session fixture also checks the prompt and turn metadata.
private const val PROMPT_AND_FILE_DATA_FIELD = 0
private const val LANGUAGE_FIELD = 1
private const val TURN_METADATA_FIELD = 2
private const val TURN_INDEX_FIELD = 17
private const val TEMPORARY_MODE_FIELD = 41
private const val TEMPORARY_FLAG_FIELD = 45
private const val REQUEST_UUID_FIELD = 59
private const val MODEL_MODE_FIELD = 79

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

    private val jar = GuestCookies()
    private val requestsClosed = CountDownLatch(1)
    private val bootstrapBackoff = BootstrapBackoff()

    /** Cancels active HTTP calls and prevents new requests on this guest instance. */
    fun cancelRequests() {
        requestsClosed.countDown()
        http.dispatcher.cancelAll()
    }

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
    private val serial =
        AtomicLong(
            TimeUnit.MILLISECONDS.toSeconds(System.currentTimeMillis()) % REQUEST_COUNTER_SPAN +
                REQUEST_COUNTER_FLOOR
        )
    private var bootstrap: Pair<String, String>? = null
    private var cached: List<Model> = emptyList()
    private var cachedAt = 0L
    @Volatile
    var lastDiagnostic: Map<String, Any?>? = null
        private set

    private val timings = ThreadLocal<(GuestTiming) -> Unit>()

    /** Observes synchronous calls made in [block], on the current thread only. */
    fun <T> measureCalls(observer: (GuestTiming) -> Unit, block: () -> T): T {
        val previous = timings.get()
        timings.set(observer)
        return try {
            block()
        } finally {
            if (previous == null) timings.remove() else timings.set(previous)
        }
    }

    private fun record(operation: GuestOperation, stage: GuestStage, atNanos: Long = 0) {
        val observer = timings.get() ?: return
        val event = GuestTiming(operation, stage, if (atNanos == 0L) System.nanoTime() else atNanos)
        try {
            observer(event)
        } catch (_: Exception) {
            /* Metrics must not change a call's result. */
        }
    }

    private fun <T> receive(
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

    private fun request(uri: String) =
        Request.Builder().url(uri).header("Accept-Language", language)

    private fun networkFailure(host: String, stage: String, failure: Throwable) {
        lastDiagnostic =
            mapOf(
                "operation" to "network",
                "stage" to stage,
                "host" to host,
                "failure" to failure.javaClass.simpleName,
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
        lastDiagnostic = mapOf("operation" to "network", "stage" to "status", "host" to host, "status" to status)
        reply.close()
        throw when (status) {
            HTTP_TOO_MANY_REQUESTS -> UsageLimitExceeded("Gemini returned HTTP 429")
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> TemporarilyBlocked("Gemini returned HTTP $status")
            else -> RequestFailed("Gemini returned HTTP $status")
        }
    }

    private fun Response.stream() =
        body?.byteStream() ?: throw RequestFailed("Gemini returned no response body")

    @Synchronized
    private fun ensure(): Pair<String, String> {
        bootstrap?.let {
            return it
        }
        val req = request("$BASE/app").header("Accept", "text/html").get().build()
        val html = receive(req, GuestOperation.BOOTSTRAP, ::readBoundDefault)
        val labels =
            listOf(
                Regex("\"cfb2h\"\\s*:\\s*\"([^\"]+)\""),
                Regex("\"bl\"\\s*:\\s*\"([^\"]+)\""),
                Regex("(boq_[A-Za-z0-9_.-]+_p\\d+)"),
            )
        val build =
            labels
                .asSequence()
                .flatMap { it.findAll(html) }
                .map { it.groupValues[1] }
                .firstOrNull {
                    it.length in MIN_BUILD_LABEL_CHARS..MAX_BUILD_LABEL_CHARS &&
                        it.matches(Regex("[A-Za-z0-9_.-]+"))
                }
                ?: run {
                    lastDiagnostic =
                        mapOf(
                            "operation" to "init",
                            "stage" to "build_label",
                            "classification" to "incompatible",
                            "message" to "no valid build label found",
                        )
                    throw ProtocolMismatch("init", "no valid build label found")
                }
        if (jar.loadForRequest(req.url).isEmpty())
            throw RequestFailed("No guest session cookies were offered")
        val push =
            Regex("\"qKIAYe\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1).orEmpty()
        lastDiagnostic =
            mapOf(
                "operation" to "init",
                "stage" to "bootstrap",
                "classification" to "compatible",
                "build_label_present" to true,
                "push_id_present" to push.isNotEmpty(),
            )
        return (build to push).also { bootstrap = it }
    }

    fun init(): GeminiGuest {
        ensure()
        return this
    }

    private fun post(path: String, payload: Any?): Request {
        val (build) = ensure()
        val uri =
            "$BASE$path?bl=${encode(build)}&hl=${encode(language)}&_reqid=${serial.incrementAndGet()}&rt=c"
        return request(uri)
            .header("Origin", BASE)
            .header("Referer", "$BASE/app")
            .header("X-Same-Domain", "1")
            .post(
                "f.req=${encode(json(payload))}"
                    .toRequestBody("application/x-www-form-urlencoded".toMediaType())
            )
            .build()
    }

    private fun fetchCatalog(): List<Model> {
        val req =
            post(
                "/_/BardChatUi/data/batchexecute",
                listOf(listOf(listOf(MODEL_CATALOG_RPC, "[null]", null, "generic"))),
            )
        val raw = receive(req, GuestOperation.CATALOG, ::readBoundDefault)
        return try {
            parseGuestModelCatalog(raw)
        } catch (e: ProtocolMismatch) {
            lastDiagnostic =
                mapOf(
                    "operation" to "model_catalog",
                    "rpc_id" to MODEL_CATALOG_RPC,
                    "classification" to "incompatible",
                    "message" to "catalog unavailable or incompatible",
                )
            throw e
        }
    }

    @Synchronized
    override fun listModels(): List<Model> {
        if (
            cached.isNotEmpty() &&
                System.nanoTime() - cachedAt < TimeUnit.MINUTES.toNanos(CATALOG_FRESH_MINUTES)
        ) {
            return cached.toList()
        }
        return fetchCatalog()
            .also {
                cached = it
                cachedAt = System.nanoTime()
            }
            .toList()
    }

    private fun upload(file: Attachment): List<Any> {
        val (_, push) = ensure()
        if (push.isBlank()) throw RequestFailed("Guest upload token is unavailable")
        val boundary = "----GeminiAttachment${uid()}"
        val disposition =
            "Content-Disposition: form-data; name=\"file\"; filename=\"${file.filename}\""
        val header =
            "--$boundary\r\n$disposition\r\nContent-Type: ${file.mimeType}\r\n\r\n".toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        // Use the cookie manager's origin rules. Never transplant a cookie to another host.
        val req =
            request("https://content-push.googleapis.com/upload")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .header("Origin", BASE)
                .header("Referer", "$BASE/")
                .header("X-Tenant-Id", "bard-storage")
                .header("Push-ID", push)
                .post(
                    object : okhttp3.RequestBody() {
                        override fun contentType() =
                            "multipart/form-data; boundary=$boundary".toMediaType()

                        override fun contentLength(): Long =
                            header.size.toLong() + file.size + tail.size

                        override fun writeTo(sink: okio.BufferedSink) {
                            sink.write(header)
                            file.writeTo(sink)
                            sink.write(tail)
                        }
                    }
                )
                .build()
        val ref = readUploadReference(req)
        return listOf(listOf(ref, 1), file.filename)
    }

    private fun readUploadReference(req: Request): String {
        val ref =
            try {
                receive(req, GuestOperation.UPLOAD) { readBound(it).trim() }
            } catch (e: java.io.IOException) {
                networkFailure(req.url.host, "response_body", e)
                throw RequestFailed(
                    "Gemini attachment upload response read failed (${e.javaClass.simpleName})", e)
            }
        if (!ref.startsWith("/") || ref.length > MAX_UPLOAD_REFERENCE_CHARS)
            throw RequestFailed("Gemini returned an invalid attachment upload reference")
        return ref
    }

    override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput {
        val turn = options.turn
        validatePrompt(prompt)
        require(turn.index in 0..MAX_TURN_INDEX) { "turn_index must be between 0 and 1000" }
        val prepared = prepareAttachments(options.attachments)
        val selected = resolveModel(options.model)
        val upload = prepared.map(::upload).ifEmpty { null }
        val inner =
            generatePayload(prompt, turn, upload, options.temporary ?: temporary, selected.mode)
        val measuring = timings.get() != null
        var lineReadyAt = 0L
        val observedDelta =
            if (!measuring || onDelta == null) onDelta
            else {
                var first = true
                val callback: (String) -> Unit = { text ->
                    if (first && text.isNotBlank()) {
                        first = false
                        record(
                            GuestOperation.GENERATE,
                            GuestStage.FIRST_TEXT_FRAME_READY,
                            lineReadyAt,
                        )
                        record(GuestOperation.GENERATE, GuestStage.FIRST_USEFUL_DELTA)
                    }
                    onDelta(text)
                }
                callback
            }
        val state = StreamState(turn, selected.id, observedDelta, diagnostics)
        try {
            val req =
                post(
                    "/_/BardChatUi/data/assistant.lamda.BardFrontendService/StreamGenerate",
                    listOf(null, json(inner)),
                )
            receive(req, GuestOperation.GENERATE) { body ->
                if (onDelta == null) readBound(body).lineSequence().forEach { state.consume(it) }
                else
                    lines(body) { line, tail ->
                        if (measuring) lineReadyAt = System.nanoTime()
                        state.consume(line, tail)
                    }
            }
        } catch (e: java.io.IOException) {
            networkFailure("gemini.google.com", "response_body", e)
            if (onDelta != null)
                throw StreamInterrupted("Gemini stream failed after response started", e)
            throw RequestFailed("Gemini response read failed (${e.javaClass.simpleName})", e)
        }
        if (debug && state.rejected != 0)
            java.util.logging.Logger.getLogger(GeminiGuest::class.java.name)
                .warning("Gemini stream rejected ${state.rejected} malformed frame(s)")
        lastDiagnostic = state.summary()
        return state.finish().also {
            record(GuestOperation.GENERATE, GuestStage.GENERATION_COMPLETE)
        }
    }

    private fun generatePayload(
        prompt: String,
        turn: Turn,
        upload: List<List<Any>>?,
        temp: Boolean,
        mode: Int,
    ): Array<Any?> {
        val inner = arrayOfNulls<Any>(GENERATE_REQUEST_FIELDS)
        inner[PROMPT_AND_FILE_DATA_FIELD] = listOf(prompt, 0, null, upload, null, null, 0)
        inner[LANGUAGE_FIELD] = listOf(language)
        inner[TURN_METADATA_FIELD] =
            listOf(
                turn.cid,
                turn.rid.takeIf { turn.cid.isNotEmpty() }.orEmpty(),
                turn.rcid.takeIf { turn.cid.isNotEmpty() }.orEmpty(),
                null,
                null,
                null,
                null,
                null,
                null,
                "",
            )
        // The layout is fixed; the meanings of the positions and values below are unconfirmed.
        inner[6] = listOf(0)
        inner[7] = 1
        inner[10] = 1
        inner[11] = 0
        inner[TURN_INDEX_FIELD] = listOf(listOf(turn.index))
        inner[18] = 0
        inner[27] = 1
        inner[30] = listOf(4)
        inner[TEMPORARY_MODE_FIELD] = listOf(if (temp) 1 else 2)
        if (temp) inner[TEMPORARY_FLAG_FIELD] = 1
        inner[53] = 0
        inner[REQUEST_UUID_FIELD] = UUID.randomUUID().toString()
        inner[61] = emptyList<Any>()
        inner[68] = 1
        inner[MODEL_MODE_FIELD] = mode
        return inner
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
        private const val BASE = "https://gemini.google.com"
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

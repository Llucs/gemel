package gemel

import com.google.gson.JsonArray
import java.time.Duration

private const val TURN_METADATA_FIELDS = 3

/**
 * Stores one conversation and commits a turn only after generation succeeds. Create with [GeminiBackend.newChat].
 *
 * @property model Default model for new turns.
 * @property temporary Temporary-mode option passed to each request.
 * @property ttl Idle lifetime before state is cleared on the next request; `null` disables expiry.
 * @property maxTurns Maximum committed turns before [reset] is required; `null` disables the limit.
 */
class ChatSession
internal constructor(
    private val client: GeminiBackend,
    val model: String,
    val temporary: Boolean?,
    initial: List<String>?,
    val ttl: Duration?,
    val maxTurns: Int?,
) {
    init {
        require(initial == null || initial.size == TURN_METADATA_FIELDS)
        require(ttl == null || (!ttl.isNegative && !ttl.isZero))
        require(maxTurns == null || maxTurns > 0)
    }

    private var state = if (initial == null) Turn() else Turn(initial[0], initial[1], initial[2], 0)
    private var last: ModelOutput? = null
    private var active = System.nanoTime()
    private var inFlight = false

    /** Committed continuation state. An in-flight stream does not change it. */
    @get:Synchronized
    val turn
        get() = state

    /** Committed conversation, response and candidate IDs, in that order. */
    @get:Synchronized
    val metadata
        get() = listOf(state.cid, state.rid, state.rcid)

    /** Last successful result, or `null` after creation, reset or detected expiry. */
    @get:Synchronized
    val lastOutput
        get() = last

    /**
     * Clears local state without deleting anything at the backend.
     *
     * @throws GeminiError if called while a stream is in progress.
     */
    @Synchronized
    fun reset() {
        if (inFlight) throw GeminiError("Cannot reset chat session while a request is in progress")
        state = Turn()
        last = null
        active = System.nanoTime()
    }

    private fun startTurn(): Turn {
        // A rejected overlap must not expire the committed state of the active stream.
        if (inFlight) throw GeminiError("Chat session already has a request in progress")
        if (ttl != null && System.nanoTime() - active > ttl.toNanos()) {
            state = Turn()
            last = null
        }
        if (maxTurns != null && state.index >= maxTurns)
            throw GeminiError("Chat session turn limit reached; call reset()")
        active = System.nanoTime()
        inFlight = true
        return state
    }

    private fun commit(result: ModelOutput, snapshot: Turn): ModelOutput {
        last = result
        state = Turn(result.cid, result.rid, result.rcid, snapshot.index + 1)
        active = System.nanoTime()
        return result
    }

    /**
     * Generates a reply and commits continuation only after success.
     *
     * @param prompt Plain text to send.
     * @param model Turn override; an empty value uses the session model.
     * @param attachments Validated files or images.
     * @param onDelta Optional callback for original text deltas.
     * @throws GeminiError for an active stream, exhausted turn limit or backend failure.
     */
    fun generate(
        prompt: String,
        model: String = this.model,
        attachments: List<Attachment> = emptyList(),
        onDelta: ((String) -> Unit)? = null
    ): ModelOutput {
        val useModel = model.ifEmpty { this.model }
        // Streaming callbacks must be able to inspect the last committed turn without holding this lock.
        if (onDelta == null)
            return synchronized(this) {
                val snapshot = startTurn()
                try {
                    commit(
                        client.generate(prompt, GenerationOptions(useModel, snapshot, temporary, attachments)),
                        snapshot)
                } finally {
                    inFlight = false
                }
            }
        val snapshot = synchronized(this) { startTurn() }
        try {
            val out = client.generate(prompt, GenerationOptions(useModel, snapshot, temporary, attachments), onDelta)
            return synchronized(this) { commit(out, snapshot) }
        } finally {
            synchronized(this) { inFlight = false }
        }
    }

    /** Generates from a JSON message array. Only pass trusted local attachment paths. */
    fun generate(messages: JsonArray, model: String = this.model, onDelta: ((String) -> Unit)? = null): ModelOutput =
        prepareMessages(messages, allowLocal = true).let { generate(it.prompt, model, it.attachments, onDelta) }

    /** Combines attachments in the JSON messages with explicit [attachments] for this turn. */
    fun generate(
        messages: JsonArray,
        attachments: List<Attachment>,
        model: String = this.model,
        onDelta: ((String) -> Unit)? = null
    ): ModelOutput =
        prepareMessages(messages, allowLocal = true).let {
            generate(it.prompt, model, it.attachments + attachments, onDelta)
        }

    /** Disable paths for message-supplied attachments while still accepting supported data URIs. */
    fun generate(
        messages: JsonArray,
        allowLocalPaths: Boolean,
        model: String = this.model,
        onDelta: ((String) -> Unit)? = null
    ): ModelOutput =
        prepareMessages(messages, allowLocal = allowLocalPaths).let {
            generate(it.prompt, model, it.attachments, onDelta)
        }

    /** Deliver text deltas and commit the turn only after generation completes. */
    fun stream(
        prompt: String,
        model: String = this.model,
        attachments: List<Attachment> = emptyList(),
        onDelta: (String) -> Unit
    ): ModelOutput = generate(prompt, model, attachments, onDelta)

    /** Streams raw deltas from JSON messages, with local paths enabled. Returns the final [ModelOutput]. */
    fun stream(messages: JsonArray, model: String = this.model, onDelta: (String) -> Unit): ModelOutput =
        generate(messages, model, onDelta)

    /**
     * Selects a position in [ModelOutput.candidates] for the next turn and updates the retained result.
     * @throws GeminiError if there is no result or [index] is not a candidate position.
     */
    @Synchronized
    fun chooseCandidate(index: Int): Candidate {
        val result = last?.takeIf { it.candidates.isNotEmpty() } ?: throw GeminiError("No response to choose from")
        val selected = result.candidates.getOrNull(index) ?: throw GeminiError("Invalid candidate index")
        state = state.copy(rcid = selected.rcid)
        result.chosen = index
        return selected
    }
}

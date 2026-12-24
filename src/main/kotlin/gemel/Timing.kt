package gemel

import java.io.FilterInputStream
import java.io.InputStream

/** Named operations with no prompt, content, URL, account or cookie data. */
enum class GuestOperation {
    /** Initialize or refresh a guest session. */
    BOOTSTRAP,
    /** Read the guest model catalog. */
    CATALOG,
    /** Transfer a validated attachment. */
    UPLOAD,
    /** Request and decode a model reply. */
    GENERATE
}

/** Milestones in a timed guest operation. Not all stages are present on each request. */
enum class GuestStage {
    /** The request is ready to begin. */
    REQUEST_START,
    /** Response headers are available. */
    RESPONSE_HEADERS,
    /** The reader obtained its first response bytes. */
    FIRST_BODY_BYTES,
    /** A frame containing useful text is available to the decoder. */
    FIRST_TEXT_FRAME_READY,
    /** The first nonblank text delta is about to be delivered. */
    FIRST_USEFUL_DELTA,
    /** Response handling closed the body. */
    RESPONSE_CLOSED,
    /** The final model output was built successfully. */
    GENERATION_COMPLETE
}

/**
 * Local monotonic reading emitted by [GeminiGuest.measureCalls]. Compare readings in the same process.
 *
 * @property operation Guest operation being measured.
 * @property stage Milestone that produced the reading.
 * @property atNanos Monotonic timestamp in nanoseconds, not a wall-clock time.
 */
data class GuestTiming(val operation: GuestOperation, val stage: GuestStage, val atNanos: Long)

internal class TimingInput(input: InputStream, private val first: () -> Unit) : FilterInputStream(input) {
    private var seen = false

    private fun record(n: Int) {
        if (n > 0 && !seen) {
            seen = true
            first()
        }
    }

    override fun read(): Int = super.read().also { if (it >= 0) record(1) }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
        super.read(bytes, offset, length).also(::record)
}

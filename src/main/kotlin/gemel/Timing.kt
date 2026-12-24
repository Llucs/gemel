package gemel

import java.io.FilterInputStream
import java.io.InputStream

/** Named operations with no prompt, content, URL, account or cookie data. */
enum class GuestOperation {
    BOOTSTRAP,
    CATALOG,
    UPLOAD,
    GENERATE
}

enum class GuestStage {
    REQUEST_START,
    RESPONSE_HEADERS,
    FIRST_BODY_BYTES,
    FIRST_TEXT_FRAME_READY,
    FIRST_USEFUL_DELTA,
    RESPONSE_CLOSED,
    GENERATION_COMPLETE
}

/** Local monotonic readings. Compare deltas in one process; they are not wall-clock times. */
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

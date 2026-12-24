package gemel

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

private const val INITIAL_BACKOFF_MILLIS = 1_000L
private const val MAX_BACKOFF_JITTER_MILLIS = 250L

internal fun permitsBootstrapRetry(operation: GuestOperation, method: String): Boolean =
    operation == GuestOperation.BOOTSTRAP && method == "GET"

/** At most one additional connection attempt, inside the original budget and before any HTTP response. */
internal class BootstrapBackoff(
    private val nanoTime: () -> Long = System::nanoTime,
    private val jitterMillis: () -> Long = { ThreadLocalRandom.current().nextLong(MAX_BACKOFF_JITTER_MILLIS + 1) },
) {
    fun <T> read(timeoutNanos: Long, cancelledDuringWait: (Long) -> Boolean, attempt: (Long) -> T): T {
        val start = nanoTime()
        val failure =
            try {
                return attempt(timeoutNanos)
            } catch (e: ConnectException) {
                e
            } catch (e: NoRouteToHostException) {
                e
            }
        val delay = TimeUnit.MILLISECONDS.toNanos(INITIAL_BACKOFF_MILLIS + jitterMillis())
        if (remaining(timeoutNanos, start) <= delay) throw failure
        await(delay, cancelledDuringWait, failure)
        val budget = remaining(timeoutNanos, start)
        if (budget <= 0) throw failure
        return attempt(budget)
    }

    private fun remaining(budget: Long, start: Long): Long = budget - (nanoTime() - start)

    private fun await(delay: Long, cancelledDuringWait: (Long) -> Boolean, failure: IOException) {
        val cancelled =
            try {
                cancelledDuringWait(delay)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                true
            }
        if (cancelled) throw RequestFailed("Guest client requests were cancelled", failure)
    }
}

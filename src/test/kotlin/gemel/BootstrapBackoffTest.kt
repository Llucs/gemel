package gemel

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

private class BackoffProbe(jitter: Long = 100L) {
    var clock = 0L
    var extraWait = 0L
    var cancelled = false
    var interrupted = false
    val delays = mutableListOf<Long>()
    val attempts = mutableListOf<Long>()
    private val backoff = BootstrapBackoff({ clock }, { jitter })

    fun <T> run(budgetMs: Long = 4_000L, fetch: (Int) -> T): T =
        backoff.read(TimeUnit.MILLISECONDS.toNanos(budgetMs), ::waitForDelay) {
            attempts += it
            fetch(attempts.size)
        }

    private fun waitForDelay(delay: Long): Boolean {
        delays += delay
        clock += delay + extraWait
        if (interrupted) throw InterruptedException("synthetic wait interruption")
        return cancelled
    }
}

internal fun checkBootstrapBackoff(): Int {
    val selection = checkRetryEligibility()
    val timing = checkRetryBudget()
    val failure = checkRetryBoundaries()
    println("PASS bootstrap GET backoff: one connection retry, remaining deadline, no HTTP status retry")
    return selection + timing + failure
}

private fun checkRetryEligibility(): Int {
    var assertions = 0
    for (operation in GuestOperation.entries) {
        check(permitsBootstrapRetry(operation, "GET") == (operation == GuestOperation.BOOTSTRAP))
        check(!permitsBootstrapRetry(operation, "POST"))
        assertions += 2
    }
    return assertions
}

private fun checkRetryBudget(): Int {
    val ready = BackoffProbe()
    val result = ready.run {
        if (it == 1) {
            ready.clock += TimeUnit.MILLISECONDS.toNanos(700L)
            throw ConnectException("synthetic connect failure")
        }
        "connected"
    }
    check(result == "connected")
    check(ready.delays == listOf(TimeUnit.MILLISECONDS.toNanos(1_100L)))
    check(ready.attempts.map(TimeUnit.NANOSECONDS::toMillis) == listOf(4_000L, 2_200L))

    return 3 + checkRetryExpiry()
}

private fun checkRetryExpiry(): Int {
    val failure = ConnectException("failed")
    val notEnough = BackoffProbe(jitter = 250L)
    check(runCatching { notEnough.run(1_250L) { throw failure } }.exceptionOrNull() === failure)
    check(notEnough.attempts.size == 1 && notEnough.delays.isEmpty())

    val overslept = BackoffProbe().apply { extraWait = TimeUnit.SECONDS.toNanos(3L) }
    check(runCatching { overslept.run { throw failure } }.exceptionOrNull() === failure)
    check(overslept.attempts.size == 1 && overslept.delays.size == 1)
    return 4
}

private fun checkRetryBoundaries(): Int {
    val first = NoRouteToHostException("no route")
    val second = ConnectException("still unavailable")
    val limit = BackoffProbe()
    check(runCatching { limit.run { throw if (it == 1) first else second } }.exceptionOrNull() === second)
    check(limit.attempts.size == 2 && limit.delays.size == 1)

    return 2 + checkRetryCancelled(first) + checkOtherFailures() + checkHttpStatuses()
}

private fun checkRetryCancelled(first: NoRouteToHostException): Int {
    val cancelled = BackoffProbe().apply { cancelled = true }
    val failure = runCatching { cancelled.run { throw first } }.exceptionOrNull()
    check(failure is RequestFailed && failure.message.orEmpty().contains("cancelled") && failure.cause === first)
    check(cancelled.attempts.size == 1 && cancelled.delays.size == 1)

    val interrupted = BackoffProbe().apply { this.interrupted = true }
    try {
        val failureDuringWait = runCatching { interrupted.run { throw first } }.exceptionOrNull()
        check(failureDuringWait is RequestFailed && failureDuringWait.cause === first)
        check(Thread.currentThread().isInterrupted && interrupted.attempts.size == 1)
    } finally {
        Thread.interrupted()
    }
    return 4
}

private fun checkOtherFailures(): Int {
    var assertions = 0
    val failures = listOf(
        UnknownHostException("DNS failed"), SocketTimeoutException("operation timeout"),
        InterruptedIOException("cancelled"), SSLHandshakeException("TLS verification failed"))
    for (failure in failures) {
        val probe = BackoffProbe()
        check(runCatching { probe.run { throw failure } }.exceptionOrNull() === failure)
        check(probe.attempts.size == 1 && probe.delays.isEmpty())
        assertions += 2
    }
    return assertions
}

private fun checkHttpStatuses(): Int {
    var assertions = 0
    for (status in listOf(200, 401, 403, 405, 429, 500, 503)) {
        val probe = BackoffProbe()
        val original =
            Response.Builder()
                .request(Request.Builder().url("https://example.invalid/").build())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("synthetic response")
                .build()
        check(probe.run { original } === original)
        check(probe.attempts.size == 1 && probe.delays.isEmpty())
        assertions += 2
    }
    return assertions
}

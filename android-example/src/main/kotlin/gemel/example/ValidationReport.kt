package gemel.example

import gemel.GeminiGuest
import gemel.TemporarilyBlocked
import gemel.UsageLimitExceeded
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

private const val MAX_VALIDATION_ERROR_CHARS = 180
private const val MAX_VALIDATION_CAUSE_DEPTH = 8

internal class ValidationRestricted(message: String) : RuntimeException(message)

internal class ValidationReport(
    private val guest: GeminiGuest,
    val emit: (String) -> Unit,
    private val step: (String, Boolean) -> Unit,
    private val checkRunning: () -> Unit,
) {
    private var stopReason: String? = null
    val stopLive: Boolean get() = stopReason != null
    private var passed = 0
    private var failed = 0
    private var skipped = 0
    private var blocked = 0

    fun skip(count: Int, message: String) {
        skipped += count
        emit(message)
    }

    fun summary() {
        emit("SUMMARY | $passed passed; $failed failed; $blocked refused by the service; $skipped skipped.")
    }

    fun checkCase(name: String, live: Boolean = false, run: () -> String) {
        checkRunning()
        if (live && stopLive) {
            skipped++
            emit("SKIPPED | $name | after ${stopReason.orEmpty()}")
            return
        }
        step(name, live)
        emit("START | $name")
        val start = System.nanoTime()
        try {
            val detail = run()
            checkRunning()
            val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            passed++
            emit("PASSED | $name | $detail | ${ms} ms")
        } catch (e: InterruptedException) {
            throw e
        } catch (e: TemporarilyBlocked) {
            checkServiceRefusal(name, live, e)
        } catch (e: UsageLimitExceeded) {
            checkServiceRefusal(name, live, e)
        } catch (e: ValidationRestricted) {
            checkServiceRefusal(name, live, e)
        } catch (e: Exception) {
            reportCaseFailure(name, live, e)
        } catch (e: LinkageError) {
            reportCaseFailure(name, live, e)
        }
    }

    private fun checkServiceRefusal(name: String, live: Boolean, failure: RuntimeException) {
        if (live) {
            checkRunning()
            stopReason = "service refusal or request limit"
            blocked++
            emit("SERVICE REFUSED | $name | ${failure.message ?: failure.javaClass.simpleName}")
        } else {
            reportCaseFailure(name, live, failure)
        }
    }

    private fun reportCaseFailure(name: String, live: Boolean, failure: Throwable) {
        checkRunning()
        failed++
        val message = failure.message.orEmpty().take(MAX_VALIDATION_ERROR_CHARS)
        emit("FAILED | $name | ${failure.javaClass.simpleName}: $message")
        if (live) reportNetworkFailure(failure)
    }

    private fun reportNetworkFailure(failure: Throwable) {
        val transport = guest.lastDiagnostic?.takeIf { it["operation"] == "network" }
        if (transport != null) {
            emit(
                "NETWORK | stage=${transport["stage"]}; host=${transport["host"]}; " +
                    "type=${transport["failure"] ?: transport["status"]}")
        }
        val dnsFailure =
            generateSequence(failure) { it.cause }.take(MAX_VALIDATION_CAUSE_DEPTH).any { it is UnknownHostException }
        if (dnsFailure) {
            stopReason = "DNS failure in the previous request"
            emit("ANDROID DNS | DNS lookup failed; no new lookup was made.")
        }
    }
}

package gemel

import java.net.HttpURLConnection.HTTP_BAD_GATEWAY
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_FORBIDDEN

private const val HTTP_TOO_MANY_REQUESTS = 429

internal enum class UpstreamFailure {
    REQUEST,
    CATALOG,
    MODEL_SELECTION,
    CREATE_CONVERSATION,
}

// Caller-supplied backends may throw arbitrary runtime exceptions; only known failures get specific status codes.
internal inline fun <T> withMappedUpstream(kind: UpstreamFailure = UpstreamFailure.REQUEST, block: () -> T): T =
    try {
        block()
    } catch (e: RuntimeException) {
        throw upstreamProblem(e, kind)
    }

internal fun upstreamProblem(failure: RuntimeException, kind: UpstreamFailure): HttpProblem =
    when {
        failure is UsageLimitExceeded ->
            HttpProblem(HTTP_TOO_MANY_REQUESTS, failure.message.orEmpty(), "rate_limit_error", cause = failure)
        failure is TemporarilyBlocked ->
            HttpProblem(HTTP_FORBIDDEN, failure.message.orEmpty(), "permission_error", cause = failure)
        kind == UpstreamFailure.CREATE_CONVERSATION ->
            HttpProblem(HTTP_BAD_REQUEST, "invalid conversation request", cause = failure)
        kind == UpstreamFailure.MODEL_SELECTION && failure is InvalidModel ->
            HttpProblem(HTTP_BAD_REQUEST, failure.message.orEmpty(), cause = failure)
        kind == UpstreamFailure.CATALOG ->
            HttpProblem(HTTP_BAD_GATEWAY, "live catalog unavailable", "upstream_error", cause = failure)
        else -> HttpProblem(HTTP_BAD_GATEWAY, "upstream request failed", "upstream_error", cause = failure)
    }

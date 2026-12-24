package gemel

import java.net.HttpURLConnection.HTTP_NO_CONTENT

internal fun respondHttp(x: AdapterExchange, status: Int, result: Any?) {
    if (status == HTTP_NO_CONTENT) {
        x.begin(status, -1)
        return
    }
    val data = json(result).toByteArray(Charsets.UTF_8)
    x.responseHeader("Content-Type", "application/json; charset=utf-8")
    x.responseHeader("Cache-Control", "no-store")
    x.begin(status, data.size.toLong())
    x.responseBody.use { it.write(data) }
}

internal class HttpProblem(
    val status: Int,
    message: String,
    val type: String = "invalid_request_error",
    val extra: Map<String, String> = emptyMap(),
    cause: Throwable? = null,
) : RuntimeException(message, cause)

internal fun httpError(message: String, type: String = "invalid_request_error") =
    mapOf("error" to mapOf("message" to message, "type" to type, "param" to null, "code" to null))

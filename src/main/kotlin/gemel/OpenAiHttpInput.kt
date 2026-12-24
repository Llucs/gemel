package gemel

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_ENTITY_TOO_LARGE
import java.nio.charset.CharacterCodingException

internal fun readHttpBody(x: AdapterExchange, maxBodyBytes: Int): JsonObject {
    val raw = x.requestBody.use { it.takeBytes(maxBodyBytes + 1) }
    if (raw.isEmpty() || raw.size > maxBodyBytes)
        throw HttpProblem(HTTP_ENTITY_TOO_LARGE, "Request body is empty or too large")
    return decodeRequestObject(raw)
}

private fun decodeRequestObject(raw: ByteArray): JsonObject =
    decodeRequestJson(raw) as? JsonObject
        ?: throw HttpProblem(HTTP_BAD_REQUEST, "request body must be a JSON object")

private fun decodeRequestJson(raw: ByteArray): JsonElement =
    try {
        parse(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString())
    } catch (e: CharacterCodingException) {
        throw HttpProblem(HTTP_BAD_REQUEST, "Invalid JSON request", cause = e)
    } catch (e: JsonParseException) {
        throw HttpProblem(HTTP_BAD_REQUEST, "Invalid JSON request", cause = e)
    }

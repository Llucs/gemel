package gemel

import com.google.gson.JsonObject
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection.HTTP_OK
import java.util.concurrent.CancellationException

internal class OpenAiCompletions(private val backend: GeminiBackend) {
    fun respond(x: AdapterExchange, req: JsonObject) {
        val input = readCompletion(backend, req)
        val id = "chatcmpl_${uid()}"
        if (input.stream) streamCompletion(x, id, input) else respondCompletion(x, id, input)
    }

    private fun runCompletion(input: CompletionInput, delta: ((String) -> Unit)? = null): ModelOutput =
        try {
            backend.generate(input.prompt, GenerationOptions(input.model, attachments = input.attachments), delta)
        } catch (e: java.io.IOException) {
            throw RequestFailed("upstream request failed", e)
        }

    private fun validateCompletion(out: ModelOutput, format: CompletionFormat): List<ToolCall> {
        val calls = ToolAdapter.parseCalls(out.text, format.definitions, format.selection)
        if (calls.isEmpty() && format.jsonMode) validateJsonModeOutput(out.text)
        return calls
    }

    private fun respondCompletion(x: AdapterExchange, id: String, input: CompletionInput) {
        val out = withMappedUpstream { runCompletion(input) }
        val calls = withMappedUpstream { validateCompletion(out, input.format) }
        val message = linkedMapOf<String, Any?>("role" to "assistant", "content" to out.text)
        ext(out, message)
        if (calls.isNotEmpty()) message["tool_calls"] = calls.map { it.toWire() }
        respondHttp(
            x,
            HTTP_OK,
            mapOf(
                "id" to id,
                "object" to "chat.completion",
                "created" to epochSeconds(),
                "model" to out.backendModel,
                "choices" to
                    listOf(
                        mapOf(
                            "index" to 0,
                            "message" to message,
                            "finish_reason" to if (calls.isEmpty()) "stop" else "tool_calls")),
                "usage" to mapOf("prompt_tokens" to 0, "completion_tokens" to 0, "total_tokens" to 0)))
    }

    private fun streamCompletion(x: AdapterExchange, id: String, input: CompletionInput) {
        x.responseHeader("Content-Type", "text/event-stream; charset=utf-8")
        x.responseHeader("Cache-Control", "no-cache")
        x.begin(HTTP_OK, 0)
        x.responseBody.use { output ->
            val frames = CompletionFrames(id, output)
            try {
                streamResult(input, frames)
            } catch (e: StreamWriteFailed) {
                throw e.failure
            } catch (e: RuntimeException) {
                val type =
                    when (e) {
                        is UsageLimitExceeded -> "rate_limit_error"
                        is TemporarilyBlocked -> "permission_error"
                        else -> "upstream_error"
                    }
                frames.send(httpError("upstream request failed", type))
            }
            frames.done()
        }
    }

    private fun streamResult(input: CompletionInput, frames: CompletionFrames) {
        val format = input.format
        val hasTools = format.definitions.isNotEmpty()
        val buffered = hasTools || format.jsonMode
        val out = if (buffered) runCompletion(input) else runCompletion(input, frames::content)
        val calls = validateCompletion(out, format)
        if (buffered) frames.bufferedResult(out.text, calls, hasTools)
        val final = frames.chunk(emptyMap(), if (calls.isEmpty()) "stop" else "tool_calls")
        ext(out, final)
        frames.send(final)
    }

    private fun ext(out: ModelOutput, into: MutableMap<String, Any?>) {
        out.selected?.citations?.takeIf(List<Citation>::isNotEmpty)?.let {
            into["citations"] = it.map(Citation::toWire)
        }
        out.selected?.artifacts?.takeIf { it.isNotEmpty() }?.let { into["artifacts"] = it }
    }
}

private class StreamWriteFailed(val failure: java.io.IOException) : RuntimeException(failure)

private class CompletionFrames(private val id: String, private val output: OutputStream) {
    fun send(value: Any?) = write(json(value))

    fun done() = write("[DONE]")

    private fun write(payload: String) {
        try {
            output.writeSseFrame("data: $payload\n\n")
        } catch (e: IOException) {
            // Do not mistake a transport failure for an upstream error.
            throw StreamWriteFailed(e)
        }
    }

    fun chunk(delta: Map<String, Any?>, finish: String? = null) =
        linkedMapOf<String, Any?>(
            "id" to id,
            "object" to "chat.completion.chunk",
            "choices" to listOf(mapOf("index" to 0, "delta" to delta, "finish_reason" to finish)))

    fun content(delta: String) {
        if (delta.isNotEmpty()) send(chunk(mapOf("content" to delta)))
    }

    fun bufferedResult(text: String, calls: List<ToolCall>, hasTools: Boolean) {
        if (calls.isEmpty()) {
            if (hasTools && (TOOL_ENVELOPE_START in text || TOOL_ENVELOPE_END in text))
                throw RequestFailed("model returned an invalid tool-call envelope")
            content(text)
        } else {
            calls.forEachIndexed { index, tool -> send(chunk(mapOf("tool_calls" to listOf(tool.toWire(index))))) }
        }
    }
}

private fun OutputStream.writeSseFrame(frame: String) {
    try {
        write(frame.toByteArray(Charsets.UTF_8))
        flush()
    } catch (e: CancellationException) {
        // Normalize a cancelled transport to the same failure path as an interrupted write.
        throw IOException("SSE output cancelled", e)
    }
}

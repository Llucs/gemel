package gemel

import com.google.gson.JsonElement
import com.google.gson.JsonParseException

private val envelopeStart = Regex(Regex.escape(TOOL_ENVELOPE_START))
private const val TOOL_MARKDOWN_FENCE = "```"
private const val TOOL_JSON_LANGUAGE = "json"

private fun trimEnvelope(raw: String): String {
    val content = raw.trim(::isWireSpace)
    val opened = if (content.startsWith(TOOL_MARKDOWN_FENCE)) unwrapToolFence(content) else content
    if (!opened.endsWith(TOOL_MARKDOWN_FENCE)) return opened
    return opened.dropLast(TOOL_MARKDOWN_FENCE.length).trimEnd(::isWireSpace)
}

private fun unwrapToolFence(content: String): String {
    val rest = content.drop(TOOL_MARKDOWN_FENCE.length)
    val body =
        if (rest.startsWith(TOOL_JSON_LANGUAGE, ignoreCase = true)) rest.drop(TOOL_JSON_LANGUAGE.length) else rest
    return body.trimStart(::isWireSpace)
}

internal class ToolCallReader(private val tools: List<ToolDefinition>, private val selection: ToolSelection) {
    private data class Envelope(val body: String, val closed: Boolean, val next: Int)

    fun read(text: String): List<ToolCall> {
        if (selection.mode == ToolMode.NONE) return emptyList()
        val starts = envelopeStart.findAll(text).toList()
        return if (starts.isEmpty()) withoutEnvelope(text) else readEnvelopes(text, starts)
    }

    private fun withoutEnvelope(text: String): List<ToolCall> {
        if (selection.mode == ToolMode.REQUIRED) {
            throw RequestFailed(
                if (TOOL_ENVELOPE_END in text) "model produced an incomplete tool-call envelope"
                else "model did not produce the required tool call")
        }
        return emptyList()
    }

    private fun mixedProse(): List<ToolCall> =
        if (selection.mode == ToolMode.AUTO) emptyList()
        else throw RequestFailed("tool-call envelope must not be mixed with assistant prose")

    private fun readEnvelopes(text: String, starts: List<MatchResult>): List<ToolCall> {
        val calls = mutableListOf<ToolCall>()
        var cursor = 0
        for ((i, start) in starts.withIndex()) {
            if (text.substring(cursor, start.range.first).any { !isWireSpace(it) }) return mixedProse()
            val envelope = readEnvelope(text, start.range.last + 1, starts.getOrNull(i + 1)?.range?.first)
            cursor = envelope.next
            val value = decode(envelope)
            if (calls.size >= MAX_TOOL_CALLS) throw RequestFailed("maximum of $MAX_TOOL_CALLS tool calls exceeded")
            calls += ToolAdapter.fromObject(value, tools, selection.forced)
        }
        return if (text.substring(cursor).any { !isWireSpace(it) }) mixedProse() else calls
    }

    private fun readEnvelope(text: String, from: Int, nextStart: Int?): Envelope {
        val next = nextStart ?: text.length
        val end = text.indexOf(TOOL_ENVELOPE_END, from)
        val closed = end in from until next
        val body = trimEnvelope(text.substring(from, if (closed) end else next))
        return Envelope(body, closed, if (closed) end + TOOL_ENVELOPE_END.length else next)
    }

    private fun decode(envelope: Envelope): JsonElement {
        return try {
            parseStrictTextJson(envelope.body)
        } catch (e: JsonParseException) {
            throw InvalidToolEnvelopeJSON(
                "model produced invalid JSON in explicit tool-call envelope (body_chars=${envelope.body.length}; " +
                    "closing_marker=${envelope.closed})",
                e)
        }
    }
}

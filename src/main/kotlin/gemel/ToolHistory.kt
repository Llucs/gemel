package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonPrimitive

internal class ToolHistory {
    private val pending = mutableSetOf<String>()
    private val seen = mutableSetOf<String>()

    fun validate(messages: JsonArray) {
        for (message in messages) when (message.prop("role").str()) {
            "assistant" -> recordCalls(message.prop("tool_calls"))
            "tool" -> require(pending.remove(message.prop("tool_call_id").str())) {
                "tool result has no matching preceding tool_call_id"
            }
        }
        require(pending.isEmpty()) { "assistant tool calls are missing matching tool results" }
    }

    private fun recordCalls(calls: JsonElement?) {
        if (!truth(calls)) return
        require(calls is JsonArray) { "assistant tool_calls must be an array" }
        calls.forEach(::recordCall)
    }

    private fun recordCall(call: JsonElement) {
        val id = call.prop("id").str()
        val fn = call.prop("function")
        require(!id.isNullOrEmpty() && fn is JsonObject) { "invalid assistant tool call history" }
        require(seen.add(id)) { "duplicate tool-call id in conversation history" }
        val type = call.prop("type")
        require(type == null || type.isJsonNull || type.str() == "function") {
            "historical tool call type must be function"
        }
        require(!fn.prop("name").str().isNullOrEmpty()) { "historical tool call requires a function name" }
        validateArguments(fn.prop("arguments") ?: JsonPrimitive("{}"))
        pending += id
    }

    private fun validateArguments(arguments: JsonElement) {
        try {
            parseStrictTextJson(requireNotNull(arguments.str()))
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("historical tool call arguments are invalid JSON", e)
        } catch (e: JsonParseException) {
            throw IllegalArgumentException("historical tool call arguments are invalid JSON", e)
        }
    }
}

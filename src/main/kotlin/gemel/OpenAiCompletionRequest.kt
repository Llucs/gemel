package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import java.net.HttpURLConnection.HTTP_BAD_GATEWAY
import java.net.HttpURLConnection.HTTP_BAD_REQUEST

internal data class CompletionFormat(
    val definitions: List<ToolDefinition>,
    val selection: ToolSelection,
    val jsonMode: Boolean,
)

internal data class CompletionInput(
    val stream: Boolean,
    val model: String,
    val prompt: String,
    val attachments: List<Attachment>,
    val format: CompletionFormat,
)

internal fun readCompletion(backend: GeminiBackend, req: JsonObject): CompletionInput {
    val stream = readStreamFlag(req)
    val format = readCompletionFormat(req)
    val messages =
        req.prop("messages") as? JsonArray
            ?: throw HttpProblem(HTTP_BAD_REQUEST, "messages must be a non-empty array")
    val rendered = prepareMessages(messages, allowLocal = false, openAi = true, fetchAttachments = false)
    val renderedPrompt = ToolAdapter.compilePrompt(rendered.prompt, format.definitions, format.selection)
    val prompt = if (format.jsonMode) jsonObjectPrompt(renderedPrompt) else renderedPrompt
    // Render tool history before normalizing the current request independently.
    val prepared = prepareMessages(messages, allowLocal = false)
    try {
        validatePrompt(prepared.prompt)
    } catch (e: EmptyPrompt) {
        throw HttpProblem(HTTP_BAD_GATEWAY, e.message.orEmpty(), "upstream_error", cause = e)
    }
    return CompletionInput(stream, resolveCompletionModel(backend, req), prompt, prepared.attachments, format)
}

internal fun jsonObjectPrompt(prompt: String): String {
    val instruction =
        "\n\n[JSON mode \u2014 follow exactly] Return only one valid JSON object. Do not use Markdown " +
            "fences, comments, NaN, Infinity, or explanatory prose."
    val result = prompt + instruction
    require(result.codePointCount(0, result.length) <= MAX_PROMPT) {
        "prompt exceeds maximum length after adding JSON mode instruction"
    }
    return result
}

internal fun validateJsonModeOutput(text: String): String {
    val decoded = try {
        parseStrictTextJson(text)
    } catch (e: JsonParseException) {
        throw RequestFailed("model response is not valid JSON", e)
    }
    if (decoded !is JsonObject) throw RequestFailed("JSON mode requires a JSON object")
    return text
}

private fun resolveCompletionModel(backend: GeminiBackend, req: JsonObject): String {
    val model = completionModel(req)
    withMappedUpstream(UpstreamFailure.MODEL_SELECTION) { backend.resolveModel(model) }
    return model
}

private fun readCompletionFormat(req: JsonObject): CompletionFormat {
    for (field in listOf("search", "web_search")) require(!req.has(field)) {
        "unsupported OpenAI field '$field': Gemini guest has no controllable search implementation"
    }
    val definitions = ToolAdapter.definitions(req.prop("tools"))
    val selection = ToolAdapter.select(req.prop("tool_choice"), definitions)
    require(!truth(req.prop("functions")) && !truth(req.prop("function_call"))) {
        "legacy functions/function_call fields are not supported; use tools/tool_choice"
    }
    val format = req.prop("response_format")?.takeUnless { it.isJsonNull }
    require(format == null || format is JsonObject) { "response_format must be an object" }
    val rawFormatType = format.prop("type")
    val formatType = if (rawFormatType == null) "text" else rawFormatType.str()
    require(formatType in setOf("text", "json_object")) {
        "unsupported response_format type '${formatDiagnosticValue(rawFormatType)}': " +
            "only text and json_object are supported"
    }
    for (field in listOf("logprobs", "top_logprobs")) require(!truth(req.prop(field))) {
        "$field is not supported by Gemini guest backend"
    }
    require(!req.has("n") || req.prop("n").int() == 1 || req.prop("n").bool() == true) {
        "n must be 1: the Gemini guest upstream does not provide multiple choices"
    }
    req.prop("stream_options")
        ?.takeUnless { it.isJsonNull }
        ?.let {
            require(it is JsonObject) { "stream_options must be an object" }
            require(!it.has("include_usage") || it.prop("include_usage").bool() != null) {
                "stream_options.include_usage must be a boolean"
            }
        }
    return CompletionFormat(definitions, selection, formatType == "json_object")
}

private fun completionModel(req: JsonObject) =
    if (req.has("model"))
        req.prop("model").str() ?: throw HttpProblem(HTTP_BAD_REQUEST, "Model name must be a non-empty string")
    else DEFAULT_MODEL

private fun readStreamFlag(req: JsonObject): Boolean =
    req.prop("stream").bool() ?: if (req.has("stream")) throw HttpProblem(HTTP_BAD_REQUEST, "stream must be a boolean")
    else false

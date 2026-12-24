package gemel

internal fun checkJsonModeBoundaries(): Int = checkJsonInstruction() + checkJsonResponse()

private fun checkJsonInstruction(): Int {
    val expected =
        "\n\n[JSON mode \u2014 follow exactly] Return only one valid JSON object. Do not use Markdown " +
            "fences, comments, NaN, Infinity, or explanatory prose."
    check(jsonObjectPrompt("Instruction") == "Instruction$expected")
    val boundary = "\uD83D\uDE00".repeat(MAX_PROMPT - expected.length)
    val rendered = jsonObjectPrompt(boundary)
    check(rendered.codePointCount(0, rendered.length) == MAX_PROMPT)
    val failure = runCatching { jsonObjectPrompt(boundary + "x") }.exceptionOrNull()
    check(failure is IllegalArgumentException && failure.message ==
        "prompt exceeds maximum length after adding JSON mode instruction")
    return 3
}

private class JsonModeBackend(private val content: String) : GeminiBackend {
    override fun listModels() = listOf(Model("auto", 0, "", "Auto", "auto", "internal_auto"))

    override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput {
        check(onDelta == null) { "JSON mode must buffer before forwarding content" }
        return ModelOutput("c", "r", "rc_1", options.model, listOf(Candidate("rc_1", 0, content)))
    }
}

private fun jsonModeRequest(content: String, stream: Boolean): AdapterResponse {
    val format = """{"type":"json_object"}"""
    val messages = """[{"role":"user","content":"test"}]"""
    val query = """{"model":"auto","stream":$stream,"response_format":$format,"messages":$messages}"""
    return OpenAiAdapter(JsonModeBackend(content)).request("POST", "/chat/completions", query.toByteArray())
}

private fun checkJsonResponse(): Int {
    val valid = "  {\"x\": 1}  "
    val response = jsonModeRequest(valid, false)
    check(response.status == 200)
    check(parse(response.text()).prop("choices").at(0).prop("message").prop("content").str() == valid)
    val invalid = listOf("\uFEFF{\"x\":1}", "", " ", "{\"x\":Infinity}", "{} {}")
    for (content in invalid) {
        val status = jsonModeRequest(content, false)
        check(status.status == 502 && "upstream request failed" in status.text())
        val failure = runCatching { validateJsonModeOutput(content) }.exceptionOrNull()
        check(failure is RequestFailed && failure.message == "model response is not valid JSON")
        val streamed = jsonModeRequest(content, true)
        check(streamed.status == 200 && streamed.text().startsWith("data: {\"error\":"))
        check(streamed.text().lineSequence().count { it == "data: [DONE]" } == 1)
    }
    val wrongShape = runCatching { validateJsonModeOutput("[1,2]") }.exceptionOrNull()
    check(wrongShape is RequestFailed && wrongShape.message == "JSON mode requires a JSON object")
    return 3 + invalid.size * 4
}

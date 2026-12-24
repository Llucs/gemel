package gemel

internal fun checkToolDocumentBoundaries(): Int =
    checkEnvelopeText() + checkHistoryText() + checkHttpHistoryText()

private fun checkEnvelopeText(): Int {
    val schema = parse("""{"type":"object","properties":{}}""").asJsonObject
    val tools = listOf(ToolDefinition("sample", "", schema))
    val selection = ToolSelection(ToolMode.REQUIRED)
    val packet = """{"name":"sample","arguments":{}}"""
    val spaces = listOf('\u0085', '\u00A0', '\u2009', '\u2028', '\u2029', '\u202F', '\u3000')
    for (space in spaces) {
        val wire = "$space$TOOL_ENVELOPE_START```json$space$packet$space```$TOOL_ENVELOPE_END$space"
        check(ToolAdapter.parseCalls(wire, tools, selection).single().function.arguments == "{}")
    }
    val invalid = listOf("\uFEFF$packet", "$packet {}", "", """{"name":"sample","arguments":NaN}""")
    for (body in invalid) {
        val wire = "$TOOL_ENVELOPE_START$body$TOOL_ENVELOPE_END"
        val failure = runCatching { ToolAdapter.parseCalls(wire, tools, selection) }.exceptionOrNull()
        check(failure is InvalidToolEnvelopeJSON)
    }
    return spaces.size + invalid.size
}

private fun checkHistoryText(): Int {
    val malformed = listOf("\"invalid\"", "3", "true", """{"unexpected":1}""")
    for (calls in malformed) {
        val input = parse("""[{"role":"assistant","tool_calls":$calls}]""").asJsonArray
        val failure = runCatching { ToolValidation.validateHistory(input) }.exceptionOrNull()
        check(failure is IllegalArgumentException && failure.message == "assistant tool_calls must be an array")
    }
    val missing = listOf("\"\"", "0", "-0.0", "false", "[]", "{}", "null")
    for (calls in missing) {
        ToolValidation.validateHistory(parse("""[{"role":"assistant","tool_calls":$calls}]""").asJsonArray)
    }
    val failure = runCatching { ToolValidation.validateHistory(parse(BOM_TOOL_HISTORY).asJsonArray) }.exceptionOrNull()
    check(failure is IllegalArgumentException && failure.message == "historical tool call arguments are invalid JSON")
    return malformed.size + missing.size + 1
}

private const val BOM_TOOL_HISTORY =
    """[{"role":"assistant","content":"","tool_calls":[
        {"id":"one","function":{"name":"sample","arguments":"\uFEFF{}"}}]},
        {"role":"tool","tool_call_id":"one","content":"result"}]"""

private fun checkHttpHistoryText(): Int {
    val backend = object : GeminiBackend {
        override fun listModels(): List<Model> = throw AssertionError("invalid history reached model selection")

        override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput =
            throw AssertionError("invalid history reached generation")
    }
    val query = """{"messages":$BOM_TOOL_HISTORY}"""
    val response = OpenAiAdapter(backend).request("POST", "/chat/completions", query.toByteArray())
    check(response.status == 400 && "historical tool call arguments are invalid JSON" in response.text())
    return 1
}

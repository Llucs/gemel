package gemel

private const val PLAIN_REPLY = "Answer. "

internal fun checkSuggestionGroups(): Int {
    val input = checkNotNull(object {}.javaClass.getResourceAsStream("/suggestion-groups.jsonl"))
    val cases = input.bufferedReader().useLines { lines -> lines.map(::parse).toList() }
    for (case in cases) {
        val text = checkNotNull(case.prop("text").str())
        val label = case.prop("label").str()
        check(suggestionDisplayText(text) == case.prop("display").str()) { "Display: $label" }
        check(element(parseRichContent(text).artifacts) == case.prop("artifacts")) { "Artifacts: $label" }
    }
    val streamCases = cases.take(3)
    streamCases.forEach { case ->
        val text = checkNotNull(case.prop("text").str())
        val group = text.removePrefix(PLAIN_REPLY).removeSuffix(" Next.")
        checkNoPartialMarkup(group)
        checkSuggestionWire(text, group)
    }
    checkHttpSuggestionResponse(checkNotNull(cases.first().prop("text").str()))
    return cases.size * 2 + streamCases.size * 4 + 4
}

private fun checkNoPartialMarkup(group: String) {
    for (i in 0..group.length) {
        val prefix = PLAIN_REPLY + group.take(i)
        check(suggestionDisplayText(prefix, streaming = true) == PLAIN_REPLY) { "Visible prefix at $i" }
    }
    val failure = PLAIN_REPLY + group.dropLast(2)
    check(suggestionDisplayText(failure) == failure)
}

private fun frame(text: String): String {
    val event = listOf(null, listOf("c", "r"), null, null, listOf(listOf("rc_1", listOf(text), listOf(2))))
    return json(listOf(listOf("wrb.fr", null, json(event))))
}

private fun checkSuggestionWire(text: String, group: String) {
    val wire = listOf(frame(PLAIN_REPLY + group.take(6)), frame(text)).joinToString("\n")
    val deltas = mutableListOf<String>()
    val out = parseGuestResponse(wire, "auto", onDelta = { deltas.add(it) })
    check(out.text == text && deltas.joinToString("") == text)
    check(out.selected?.artifacts?.single()?.get("type") == "elicitation_group")
}

private fun checkHttpSuggestionResponse(text: String) {
    val adapter = OpenAiAdapter(object : GeminiBackend {
        override fun listModels() = listOf(Model("auto", 0, "", "Auto", "auto", "local"))
        override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput =
            parseGuestResponse(frame(text), options.model, onDelta = onDelta)
    })
    val body = """{"model":"auto","messages":[{"role":"user","content":"Hello"}],"stream":%s}"""
    val completion = adapter.request(
        "POST", "/v1/chat/completions", body = body.format(false).encodeToByteArray(),
    ).text()
    val message = parse(completion).prop("choices").at(0).prop("message")
    check(message.prop("content").str() == text)
    check(message.prop("artifacts").at(0).prop("type").str() == "elicitation_group")
    val stream = adapter.request("POST", "/v1/chat/completions", body = body.format(true).encodeToByteArray()).text()
    val frames = stream.lineSequence().filter { it.startsWith("data: ") }.map { it.removePrefix("data: ") }.toList()
    val terminal = parse(frames[frames.lastIndex - 1])
    check(frames.last() == "[DONE]" && terminal.prop("artifacts") == message.prop("artifacts"))
    val deltas = frames.dropLast(2).joinToString("") {
        parse(it).prop("choices").at(0).prop("delta").prop("content").str().orEmpty()
    }
    check(deltas == text)
}

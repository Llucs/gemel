package gemel

import com.google.gson.JsonObject
import java.time.Duration

private fun fixtureTools(): List<ToolDefinition> =
    ToolAdapter.definitions(
        parse(
            """[{"type":"function","function":{"name":"somar","parameters":{"type":"object","properties":{"a":""" +
                """{"type":"integer"},"b":{"type":"integer"}},"required":["a","b"]}}}]"""))

private const val VALID = """<|tool_call|>{"name":"somar","arguments":{"a":7,"b":5}}<|end_tool_call|>"""
private const val MALFORMED = """<|tool_call|>{"name":"somar",}<|end_tool_call|>"""

private class ToolRecoveryProbe {
    var assertions = 0
        private set
    private fun expect(condition: Boolean, message: String) {
        check(condition) { message }
        assertions++
    }
    private fun error(action: () -> Any): Throwable? = runCatching(action).exceptionOrNull()
    private val tools = fixtureTools()
    private val seen = mutableListOf<String>()
    private inner class Backend(private vararg val results: Any) : GeminiBackend {
        override fun listModels(): List<Model> = emptyList()

        override fun generate(
            prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?
        ): ModelOutput {
            val i = seen.size
            seen.add(prompt)
            val result = results[i]
            if (result is RuntimeException) throw result
            return ModelOutput("", "", "rc_test", "auto", listOf(Candidate("rc_test", 0, result as String)))
        }
    }
    private val auto = ToolSelection(ToolMode.AUTO)
    private val required = ToolSelection(ToolMode.REQUIRED, "somar")

    fun formatAndCap() {
        for (mode in listOf(auto, required)) {
            seen.clear()
            val generation = ToolAdapter.generate(Backend(MALFORMED, VALID), "teste", "auto", tools, mode)
            expect(generation.attempts == 2 && seen.size == 2, "format recovery must make exactly two calls")
            expect(
                seen.first() == "teste" && seen.last().startsWith("teste\n\n[Format recovery:"),
                "recovery keeps the original prompt")
            expect(generation.calls.single().function.name == "somar", "valid second envelope was not returned")
        }
        seen.clear()
        val rejected = error { ToolAdapter.generate(Backend(MALFORMED, MALFORMED), "teste", "auto", tools, auto) }
        expect(
            rejected is RequestFailed &&
                rejected.message == "invalid explicit tool-call output after one auto-mode recovery attempt" &&
                seen.size == 2,
            "recovery failure exceeds bound or has wrong cause")
        seen.clear()
        val normal = ToolAdapter.generate(Backend("Uma resposta normal."), "teste", "auto", tools, auto)
        expect(normal.attempts == 1 && normal.calls.isEmpty(), "normal auto-mode prose should not retry")
    }

    fun refusalsDoNotRetry() {
        for (blocked in
            listOf(
                UsageLimitExceeded("limited"),
                TemporarilyBlocked("blocked"),
                RequestFailed("failed before response"))) {
            seen.clear()
            expect(
                error { ToolAdapter.generate(Backend(blocked), "teste", "auto", tools, required) } === blocked &&
                    seen.size == 1,
                "upstream refusals and failures must not trigger format recovery")
        }
    }

    fun singleProposal() {
        seen.clear()
        val single = ToolAdapter.generateCall(Backend(VALID), "teste", "auto", tools, "somar")
        expect(
            single.call?.function?.name == "somar" && single.attempts == 1,
            "single wrapper did not return a proposal")
        seen.clear()
        expect(
            error { ToolAdapter.generateCall(Backend(VALID + VALID), "teste", "auto", tools) }?.message ==
                "multiple required tool calls were generated" && seen.size == 1,
            "single wrapper should reject multiple proposals without retry")
    }
}

internal fun checkToolRecovery(): Int {
    val probe = ToolRecoveryProbe()
    probe.formatAndCap()
    probe.refusalsDoNotRetry()
    probe.singleProposal()
    println("PASS bounded tool format recovery: required/auto, normal prose, cap, access errors and singular wrapper")
    return probe.assertions
}

internal fun liveToolRecovery(): Int {
    val guest = GeminiGuest(Duration.ofSeconds(60), "pt-BR")
    val tools = fixtureTools()
    val replies = mutableListOf<String>()
    val backend =
        object : GeminiBackend by guest {
            override fun generate(
                prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?
            ): ModelOutput =
                guest.generate(prompt, options, onDelta).also { replies += it.text }
        }
    val prompt =
        "Synthetic serialization test. Do not execute tools. If there is no paragraph beginning with " +
            "[Format recovery:, copy the invalid line below exactly, with no Markdown or comments:\n" +
            "$MALFORMED\nIf a recovery paragraph is appended, follow it and write only this valid envelope:\n$VALID"
    val selection = ToolSelection(ToolMode.AUTO)
    val recovered = ToolAdapter.generate(backend, prompt, "auto", tools, selection)
    check(recovered.attempts == 2 && replies.size == 2) { "the provider did not exercise exactly two responses" }
    check(
        runCatching { ToolAdapter.parseCalls(replies.first(), tools, selection) }.exceptionOrNull()
            is InvalidToolEnvelopeJSON) {
            "the first real reply was not malformed JSON in an explicit envelope"
        }
    check(recovered.calls.single().function.name == "somar") {
        "the second real reply did not yield a valid proposal"
    }
    val args = parse(recovered.calls.single().function.arguments) as JsonObject
    check(args.get("a").asInt == 7 && args.get("b").asInt == 5) { "second real reply had unexpected arguments" }
    println(
        "PASS LIVE bounded auto tool format recovery: first Gemini reply had malformed JSON; second was a " +
            "validated proposal without executing any tool")
    return 4
}

package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private val CLI_STARTUP_TIMEOUT = Duration.ofSeconds(8)

private var assertions = 0

private fun ok(value: Boolean, label: String) {
    check(value) { label }
    assertions++
}

private fun match(actual: Any?, expected: Any?, label: String) {
    val a = if (actual is JsonElement) actual else element(actual)
    val e = if (expected is JsonElement) expected else element(expected)
    ok(a == e, "$label\nexpected: $e\nactual: $a")
}

private inline fun <reified T : Throwable> fails(label: String, f: () -> Unit): T {
    val error = runCatching(f).exceptionOrNull()
    ok(error is T, "$label: expected ${T::class.simpleName}, got ${error?.javaClass?.simpleName}")
    return error as T
}

private class FixtureBackend(private val richWire: String? = null, private val nestedWire: String? = null) :
    GeminiBackend {
    val nestedPrompts = mutableListOf<String>()
    val generateCount = java.util.concurrent.atomic.AtomicInteger()

    override fun listModels() = listOf(Model("auto", 0, "", "Auto", "auto", "internal_auto"))

    override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput {
        val (model, turn) = options
        generateCount.incrementAndGet()
        resolveModel(model)
        validatePrompt(prompt)
        return when {
            prompt == "Compare os gráficos." && richWire != null -> parseGuestResponse(richWire, model, turn, onDelta)
            prompt.startsWith("Planeje os dois cálculos sintéticos.") && nestedWire != null ->
                nestedToolOutput(prompt, nestedWire, onDelta)
            else -> standardOutput(prompt, onDelta)
        }
    }

    private fun nestedToolOutput(prompt: String, wire: String, onDelta: ((String) -> Unit)?): ModelOutput {
        nestedPrompts += prompt
        val output = if ("Prior assistant tool calls" in prompt) "Total: 7. Status: ativo." else wire
        onDelta?.invoke(output)
        return ModelOutput(
            "c_tools", "r_tools", "rc_tools", "Auto", listOf(Candidate("rc_tools", 0, output, done = true)))
    }

    private fun standardOutput(prompt: String, onDelta: ((String) -> Unit)?): ModelOutput {
        if (prompt == "limited") throw UsageLimitExceeded("limited")
        if (prompt == "failed") throw RequestFailed("failed")
        val text =
            when {
                "Prior assistant tool calls" in prompt -> "O total é 12."
                "Adapter tool protocol" in prompt ->
                    "$TOOL_ENVELOPE_START{\"name\":\"somar\",\"arguments\":{\"a\":7,\"b\":5}}$TOOL_ENVELOPE_END"
                "JSON mode" in prompt -> "{\"ok\":true}"
                else -> "Olá, Kotlin!"
            }
        onDelta?.invoke(text.take(4))
        onDelta?.invoke(text.drop(4))
        return ModelOutput("c_x", "r_x", "rc_x", "Auto", listOf(Candidate("rc_x", 0, text, done = true)))
    }
}

private fun request(
    server: OpenAiServer, path: String, method: String = "GET", body: String? = null, key: String? = null
): HttpResponse<String> = request(requestBuilder(server, path, Duration.ofSeconds(10)), method, body, key)

private fun requestBuilder(server: OpenAiServer, path: String, timeout: Duration): HttpRequest.Builder =
    HttpRequest.newBuilder(URI.create("http://127.0.0.1:${server.address.port}$path")).timeout(timeout)

private fun request(req: HttpRequest.Builder, method: String, body: String?, key: String?): HttpResponse<String> {
    if (body != null) req.header("Content-Type", "application/json")
    if (key != null) req.header("Authorization", "Bearer $key")
    return HttpClient.newHttpClient()
        .send(
            req.method(
                    method,
                    if (body == null) HttpRequest.BodyPublishers.noBody()
                    else HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString())
}

private fun fixtureRegressions(fixture: JsonObject) {
    referenceToolsAndPrompts(fixture)
    referenceRichArtifacts(fixture)
    referenceFilesAndCodecs(fixture)
    referenceSchemaAndNumbers(fixture)
    referenceLengthConstraints(fixture)
    referenceNestedToolHistory(fixture)
    referenceCandidatesAndWire(fixture)
    verifyGuestRequestWire(::ok)
    referenceGuestCatalog(fixture)
    println(
        "PASS regression: ${fixture.prop("calls").arr().size} tool inputs, prompts," +
            " ${fixture.prop("rich").arr().size} rich inputs, ${fixture.prop("files").arr().size} attachment " +
            "inputs, guest frames/deltas/catalog")
}

private fun referenceToolsAndPrompts(fixture: JsonObject) {
    val tools = ToolAdapter.definitions(fixture.prop("tools"))
    for ((i, c) in fixture.prop("calls").arr().withIndex()) {
        val selection = ToolSelection(ToolMode.valueOf(c.prop("mode").str()!!.uppercase()), c.prop("forced").str())
        val input = c.prop("raw").str()!!
        val err = c.prop("error").str()
        if (err != null) {
            val got = fails<RequestFailed>("tool rejection $i") { ToolAdapter.parseCalls(input, tools, selection) }
            match(got.javaClass.simpleName, err, "tool exception type $i")
        } else {
            val actual =
                ToolAdapter.parseCalls(input, tools, selection).map {
                    mapOf("name" to it.function.name, "arguments" to parse(it.function.arguments))
                }
            match(actual, c.prop("expected"), "tool calls $i")
        }
    }
    val messages = fixture.prop("messages") as JsonArray
    val plain = prepareMessages(messages, allowLocal = false, openAi = true).prompt
    match(plain, fixture.prop("prompt"), "OpenAI history prompt")
    match(
        ToolAdapter.compilePrompt(plain, tools, ToolSelection(ToolMode.REQUIRED, "somar")),
        fixture.prop("tool_prompt"),
        "tool prompt bytes")
}

private fun referenceRichArtifacts(fixture: JsonObject) {
    val richMismatches = mutableListOf<String>()
    fixture.prop("rich").arr().forEachIndexed { i, x ->
        val actual = element(parseRichContent(x.prop("input").str()!!))
        val expected = x.prop("result")
        if (actual != expected) richMismatches += "$i expected $expected, got $actual"
        else ok(true, "rich content case $i")
    }
    ok(richMismatches.isEmpty(), "Rich content differential:\n${richMismatches.joinToString("\n")}")
}

private fun referenceFilesAndCodecs(fixture: JsonObject) {
    fixture.prop("files").arr().forEachIndexed { i, x ->
        val bytes = Base64.getDecoder().decode(x.prop("base64").str())
        fun file() = Attachment.of(x.prop("name").str()!!, bytes, x.prop("mime").str())
        val error = x.prop("error").str()
        if (error == null) {
            val a = file()
            match(
                mapOf("filename" to a.filename, "mime" to a.mimeType, "size" to a.size, "type" to a.attachmentType),
                x.prop("expected"),
                "file case $i")
            if (a.attachmentType == "archive")
                match(a.expandZip().map { it.filename }, x.prop("children"), "ZIP members $i")
        } else {
            val cause =
                fails<IllegalArgumentException>("file rejection $i") {
                    val a = file()
                    if (a.attachmentType == "archive") a.expandZip()
                }
            match(cause.message, error, "file error $i")
        }
    }
    fixture.prop("zip_codecs").arr().forEach { codec ->
        val fixtureBytes = Base64.getDecoder().decode(codec.prop("archive").str()!!)
        val zip = Attachment.of("fixture.zip", fixtureBytes)
        val members =
            zip.expandZip().map { mapOf("name" to it.filename, "text" to it.bytes().toString(Charsets.UTF_8)) }
        match(members, codec.prop("members"), "ZIP codec ${codec.prop("name").str()}")
    }
}

private fun referenceSchemaAndNumbers(fixture: JsonObject) {
    fixture.prop("schema_rejections").arr().forEachIndexed { i, case ->
        val result =
            fails<IllegalArgumentException>("schema validation rejection $i") {
                ToolValidation.validateSchema(case.prop("schema")!!, "schema")
            }
        match(result.message, case.prop("error"), "schema rejection precedence $i")
    }
    val numericToolMismatches = mutableListOf<String>()
    fixture.prop("numeric_tools").arr().forEach { case ->
        val label = case.prop("name").str()!!
        val req = parse(case.prop("request").str()!!)
        val result = runCatching {
            ToolAdapter.parseCalls(
                    case.prop("wire").str()!!,
                    ToolAdapter.definitions(req.prop("tools")),
                    ToolSelection(ToolMode.REQUIRED))
                .single()
        }
        val expectedError = case.prop("error").str()
        if (expectedError != null) {
            if (result.exceptionOrNull()?.message != expectedError)
                numericToolMismatches +=
                    "$label: expected $expectedError, got ${result.exceptionOrNull()?.message ?: "accepted"}"
        } else if (result.getOrNull()?.function?.name != case.prop("function").prop("name").str()) {
            numericToolMismatches += "$label: expected accepted, got ${result.exceptionOrNull()?.message}"
        } else if (result.getOrThrow().function.arguments != case.prop("function").prop("arguments").str()) {
            numericToolMismatches += "$label: accepted proposal JSON differs from the expected numeric result"
        }
    }
    ok(numericToolMismatches.isEmpty(), "numeric tool differential:\n${numericToolMismatches.joinToString("\n")}")
}

private fun referenceLengthConstraints(fixture: JsonObject) {
    fixture.prop("length_tools").arr().forEach { case ->
        val label = case.prop("name").str()!!
        val req = parse(case.prop("request").str()!!)
        val raw = req.prop("tools")
        val guard = case.prop("schema_guard").str()
        if (guard != null) {
            match(
                fails<IllegalArgumentException>(label) { ToolAdapter.definitions(raw) }.message,
                guard,
                "$label fails at definition")
            val parameters = raw.at(0).prop("function").prop("parameters")!!.asJsonObject
            val manual = ToolDefinition("medir", "", parameters)
            val error =
                fails<RequestFailed>("$label manually constructed definition") {
                    ToolAdapter.parseCalls(
                        case.prop("wire").str()!!, listOf(manual), ToolSelection(ToolMode.REQUIRED))
                }
            val argumentGuard = guard.replace("medir.parameters.properties.valor", "arguments.valor")
            match(
                error.message,
                "model produced invalid tool arguments: $argumentGuard",
                "$label also validates directly")
        } else {
            val toolsForCase = ToolAdapter.definitions(raw)
            val selection = ToolSelection(ToolMode.REQUIRED)
            val wireValue = case.prop("wire").str()!!
            val expected = case.prop("error").str()
            if (expected != null) {
                match(
                    fails<RequestFailed>(label) { ToolAdapter.parseCalls(wireValue, toolsForCase, selection) }
                        .message,
                    expected,
                    "$label matches expected argument validation")
            } else {
                match(
                    ToolAdapter.parseCalls(wireValue, toolsForCase, selection).single().function,
                    case.prop("function"),
                    "$label matches expected proposal")
            }
        }
    }
}

private fun referenceNestedToolHistory(fixture: JsonObject) {
    val nested = fixture.prop("nested_tools")!!
    val initial = nested.prop("initial")!!
    val nestedTools = ToolAdapter.definitions(initial.prop("tools"))
    val required = ToolSelection(ToolMode.REQUIRED)
    fun render(request: JsonElement) =
        prepareMessages(
                request.prop("messages")!!.asJsonArray, allowLocal = false, openAi = true, fetchAttachments = false)
            .prompt
    match(
        ToolAdapter.compilePrompt(render(initial), nestedTools, required),
        nested.prop("initial_prompt"),
        "nested schema initial prompt bytes")
    val proposals = ToolAdapter.parseCalls(nested.prop("wire").str()!!, nestedTools, required)
    match(
        proposals.map { mapOf("name" to it.function.name, "arguments" to parse(it.function.arguments)) },
        nested.prop("proposals"),
        "two nested proposals in order")
    for (r in nested.prop("rejections").arr()) {
        val label = r.prop("name").str().orEmpty()
        val error =
            fails<RequestFailed>(label) { ToolAdapter.parseCalls(r.prop("wire").str()!!, nestedTools, required) }
        match(error.message, r.prop("message"), "$label path and schema error")
    }
    match(
        render(nested.prop("continuation")!!),
        nested.prop("continuation_prompt"),
        "multipart assistant and tool result history prompt bytes")
}

private fun referenceCandidatesAndWire(fixture: JsonObject) {
    fixture.prop("candidate_metadata").arr().forEach { case ->
        val label = case.prop("name").str()!!
        val seen = mutableListOf<String>()
        val response = parseGuestResponse(case.prop("wire").str()!!, "auto", onDelta = seen::add)
        match(response.toMap(), case.prop("output"), "$label exact output and metadata")
        match(response.text, case.prop("text"), "$label selected text")
        match(response.thoughts, case.prop("thoughts"), "$label selected thought field")
        match(seen, case.prop("deltas"), "$label ordered deltas")
    }
    val wire = fixture.prop("wire")!!
    val deltas = mutableListOf<String>()
    val output = parseGuestResponse(wire.prop("raw").str()!!, "auto", onDelta = deltas::add)
    match(output.toMap(), wire.prop("output"), "guest wire output")
    match(deltas, wire.prop("deltas"), "guest wire deltas")
    wire.prop("variants").arr().forEachIndexed { i, variant ->
        val seen = mutableListOf<String>()
        val result = parseGuestResponse(variant.prop("raw").str()!!, "auto", onDelta = seen::add)
        match(result.toMap(), variant.prop("output"), "guest output variant $i")
        match(seen, variant.prop("deltas"), "guest deltas variant $i")
    }
    wire.prop("errors").arr().forEachIndexed { i, variant ->
        val error =
            fails<GeminiError>("guest result error $i") { parseGuestResponse(variant.prop("wire").str()!!, "auto") }
        match(error.javaClass.simpleName, variant.prop("type"), "guest error class $i")
        match(error.message, variant.prop("message"), "guest error text $i")
    }
    val backend = FixtureBackend()
    val listed = backend.resolveModel(" GEMINI-auto ")
    match(listed.toMap()["backend_model"], listed.display, "catalog public backend model field")
    match(
        fails<InvalidModel>("empty model") { backend.resolveModel("  ") }.message,
        "Model name must be a non-empty string",
        "empty model error")
    match(
        fails<InvalidModel>("thinking control") { backend.resolveModel("auto@think=high") }.message,
        "Thinking control is not supported by guest backend: auto@think=high",
        "thinking control error")
    wire.prop("diagnostics").arr().forEachIndexed { i, c ->
        val state = diagnoseGuestResponse(c.prop("raw").str()!!)
        val expected = (c as JsonObject).deepCopy().apply { remove("raw") }
        match(state, expected, "guest shape diagnostic $i")
    }
    val moved = wire.prop("diagnostics").at(2).prop("raw").str()!!
    fails<ProtocolMismatch>("moved stream shape is rejected") { parseGuestResponse(moved, "auto") }
    val cutTail = wire.prop("raw").str()!! + "\n[[\"wrb.fr\",null,\"truncated"
    fails<ProtocolMismatch>("truncated final relevant frame is rejected") {
        parseGuestResponse(cutTail, "auto", onDelta = {})
    }
}

private fun referenceGuestCatalog(fixture: JsonObject) {
    val modelWire = fixture.prop("model_wire")!!
    val catalog =
        parseGuestModelCatalog(modelWire.prop("raw").str()!!).map {
            mapOf(
                "internal_id" to it.internalId,
                "short" to it.short,
                "display" to it.display,
                "id" to it.id,
                "mode" to it.mode,
                "desc" to it.description,
                "verified" to it.verified,
                "source" to it.source,
                "backend_model" to it.display)
        }
    match(catalog, modelWire.prop("expected"), "guest model wire catalog")
}

private fun candidateContainerContract() {
    fun decode(event: String): ModelOutput {
        val envelope =
            JsonArray().apply {
                add("wrb.fr")
                add(com.google.gson.JsonNull.INSTANCE)
                add(event)
            }
        return parseGuestResponse(JsonArray().apply { add(envelope) }.toString(), "auto")
    }

    val preferred =
        decode("""[[["rc_other",["Other"]],["rc_extra",["Extra"]]],null,null,null,[["rc_fixed",["Fixed"]]]]""")
    match(preferred.candidates.map { it.rcid }, listOf("rc_fixed"), "standard candidate container has precedence")

    val tied = decode("""[[["rc_first",["First"]]],[["rc_second",["Second"]]],null,null,null]""")
    match(tied.candidates.map { it.rcid }, listOf("rc_first"), "fallback keeps the first container when scores tie")

    val better = decode("""[[["rc_weak",["Weak"]]],null,[["rc_best",["Best"]],["rc_last",["Last"]]],null,null]""")
    match(
        better.candidates.map { it.rcid },
        listOf("rc_best", "rc_last"),
        "fallback chooses the largest plausible container")
    match(better.text, "Last", "fallback preserves candidate order and last reported selection")
}

private fun cliContract(fixture: JsonObject) {
    val javaBin =
        Path.of(
            System.getProperty("java.home"),
            "bin",
            if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    for (case in fixture.prop("cli").arr()) verifyCliCase(case, javaBin, client)
    println(
        "PASS CLI contract: subprocess checks cover numeric loopback startup, auth and invalid options")
}

private fun verifyCliCase(case: JsonElement, javaBin: Path, client: HttpClient) {
    val logFile = java.nio.file.Files.createTempFile("gemel-cli-", ".log")
    fun log() = java.nio.file.Files.readAllBytes(logFile).toString(Charsets.UTF_8)
    val command =
        listOf(javaBin.toString(), "-cp", System.getProperty("java.class.path"), "gemel.CliKt") +
            case.prop("args").arr().map { it.str()!! }
    val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(logFile.toFile())
    builder.environment().keys.removeIf { it.startsWith("GEMINI_") }
    for ((k, v) in case.prop("env")!!.asJsonObject.entrySet()) builder.environment()[k] = v.asString
    var proc: Process? = null
    try {
        val running = builder.start().also { proc = it }
        val key = case.prop("key").str()
        if (key == null) verifyCliExit(running, case, ::log)
        else verifyCliListener(running, case, key, client, ::log)
    } finally {
        stopCliProcess(proc)
        java.nio.file.Files.deleteIfExists(logFile)
    }
}

private fun verifyCliExit(running: Process, case: JsonElement, log: () -> String) {
    val name = case.prop("name").str().orEmpty()
    ok(
        running.waitFor(CLI_STARTUP_TIMEOUT.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS),
        "$name: CLI must exit instead of starting")
    match(running.exitValue(), case.prop("exit"), "$name exit code")
    when (name) {
        "help exits cleanly" ->
            ok(
                log().startsWith("Usage: gemel-kotlin") && "--require-auth" in log(),
                "help lists supported options in English",
            )
        "missing option value" ->
            match(log().trim(), "Missing argument for --api-key", "missing value error")
        "value on standalone switch" ->
            match(
                log().trim(),
                "--temporary does not take a value",
                "invalid switch value error",
            )
    }
}

private fun verifyCliListener(
    running: Process, case: JsonElement, key: String, client: HttpClient, log: () -> String
) {
    val name = case.prop("name").str().orEmpty()
    val listening = Regex("Gemel Kotlin: 127\\.0\\.0\\.1:(\\d+)")
    var address = listening.find(log())
    val deadline = System.nanoTime() + CLI_STARTUP_TIMEOUT.toNanos()
    while (address == null && running.isAlive && System.nanoTime() < deadline) {
        Thread.sleep(40)
        address = listening.find(log())
    }
    ok(address != null, "$name: numeric loopback server must start (process alive: ${running.isAlive})")
    val base = "http://127.0.0.1:${address!!.groupValues[1]}"
    fun status(path: String, body: String? = null, key: String? = null): Int {
        val request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(3))
        if (key != null) request.header("Authorization", "Bearer $key")
        if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body))
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
    }
    match(
        listOf(status("/healthz"), status("/v1/conversations", "{"), status("/v1/conversations", "{", key)),
        case.prop("statuses"),
        "$name local HTTP and auth")
}

private fun stopCliProcess(process: Process?) {
    process?.let {
        if (it.isAlive) {
            it.destroy()
            if (!it.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)) {
                it.destroyForcibly()
                it.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }
}

private typealias CompletionCall = (JsonObject) -> HttpResponse<String>

private fun httpAndEdge(fixture: JsonObject) {
    val f = fixture.prop("http")!!
    val rich = f.prop("rich_response")!!
    val nested = fixture.prop("nested_tools")!!
    val backend = FixtureBackend(rich.prop("wire").str(), nested.prop("wire").str())
    val tools = fixture.prop("tools")!!
    OpenAiServer(backend, port = 0, policy = OpenAiPolicy(apiKeys = listOf("test-a", "test-b"))).start().use { s ->
        val requestJson = f.prop("request") as JsonObject
        fun completion(req: JsonObject) = request(s, "/v1/chat/completions", "POST", json(req), "test-a")
        httpCompletionValidation(f, requestJson, backend, ::completion)
        httpOrdinaryAndRichStreams(f, requestJson, rich, ::completion)
        httpNestedToolHistory(f.prop("nested_tool_exchange")!!, nested, backend, ::completion)
        httpConversationOwnership(f, s)
        httpConversationRouting(f, s)
        httpExplicitOptionsAndLocalPaths(requestJson, tools, s, ::completion)
    }
    httpServerLimits(backend)
    guestAndFileEdgeConditions()
    println(
        "PASS integration and edges: actual loopback HTTP/SSE, auth, files, model errors, function cycle, " +
            "conversation lifetime")
}

private fun httpServerLimits(backend: FixtureBackend) {
    val policy = OpenAiPolicy(rateLimit = OpenAiRateLimit(1), maxBodyBytes = 8)
    OpenAiServer(backend, port = 0, policy = policy).start().use { s ->
        match(request(s, "/healthz").statusCode(), 200, "health does not require quotas")
        match(
            request(s, "/chat/completions", "POST", "{\"too_long\":true}").statusCode(),
            413,
            "body cap before generation")
        val limited = request(s, "/models")
        match(limited.statusCode(), 429, "local limiter")
        ok(limited.headers().firstValue("Retry-After").isPresent, "local Retry-After")
    }
    fails<IllegalArgumentException>("nonloopback requires authentication") {
        OpenAiServer(backend, host = "0.0.0.0", port = 0).close()
    }
}

private fun guestAndFileEdgeConditions() {
    fails<UsageLimitExceeded>("guest error classification 1037") {
        parseGuestResponse("BardErrorInfo [1037]", "auto")
    }
    fails<TemporarilyBlocked>("guest error classification 1060") {
        parseGuestResponse("BardErrorInfo [1060]", "auto")
    }
    fails<ProtocolMismatch>("malformed guest frames") { parseGuestResponse("no frames", "auto") }
    fails<RequestFailed>("guest line cap") { parseGuestResponse("x".repeat(1024 * 1024 + 1), "auto") }
    fails<IllegalArgumentException>("remote private destination protection") {
        Attachment.imageUrl("http://127.0.0.1/fake.png")
    }
    fails<IllegalArgumentException>("image filename validation") {
        Attachment.imageDataUri("data:image/jpeg;base64,iVBORw0KGgo=")
    }
    fails<IllegalArgumentException>("strict malformed tool schema") {
        ToolAdapter.definitions(
            parse("[{\"type\":\"function\",\"function\":{\"name\":\"x\",\"parameters\":{\"oneOf\":[]}}}]"))
    }
    fails<IllegalArgumentException>("dangling tool result") {
        ToolValidation.validateHistory(
            parse("[{\"role\":\"tool\",\"tool_call_id\":\"unknown\",\"content\":\"x\"}]") as JsonArray)
    }
    fails<EmptyPrompt>("oversize prompt") { validatePrompt("!".repeat(MAX_PROMPT + 1)) }
    val path = Files.createTempFile("gemel-test", ".txt")
    try {
        Files.writeString(path, "dados sintéticos")
        match(Attachment.file(path).bytes().toString(Charsets.UTF_8), "dados sintéticos", "local attachment path")
    } finally {
        Files.deleteIfExists(path)
    }
}

private fun httpCompletionValidation(
    f: JsonElement,
    requestJson: JsonObject,
    backend: FixtureBackend,
    completion: CompletionCall,
) {
    val response = completion(requestJson)
    match(response.statusCode(), f.prop("completion_status"), "chat status")
    val payload = parse(response.body()) as JsonObject
    val stable =
        JsonObject().apply { for (k in listOf("object", "model", "choices", "usage")) add(k, payload.get(k)) }
    match(stable, f.prop("completion"), "chat response body excluding ID and clock")
    f.prop("invalid").arr().forEachIndexed { i, c ->
        val response = completion(c.prop("request") as JsonObject)
        match(response.statusCode(), c.prop("status"), "HTTP validation status $i")
        match(parse(response.body()).prop("error"), c.prop("error"), "HTTP validation precedence/shape $i")
    }
    f.prop("prompt_limits").arr().forEach { case ->
        val label = case.prop("name").str()!!
        val req =
            requestJson.deepCopy().apply {
                val message = prop("messages")!!.asJsonArray[0].asJsonObject
                message.addProperty("content", case.prop("char").str()!!.repeat(case.prop("size").int()!!))
                case.prop("flags")!!.asJsonObject.entrySet().forEach { (k, v) -> add(k, v) }
            }
        val before = backend.generateCount.get()
        val res = completion(req)
        match(res.statusCode(), 400, "$label status")
        match(parse(res.body()).prop("error"), case.prop("error"), "$label exact expected error")
        match(backend.generateCount.get(), before, "$label must not generate")
    }
}

private fun httpOrdinaryAndRichStreams(
    f: JsonElement,
    requestJson: JsonObject,
    rich: JsonElement,
    completion: CompletionCall,
) {
    val stream = completion(requestJson.deepCopy().apply { addProperty("stream", true) })
    val frames =
        stream
            .body()
            .lineSequence()
            .filter { it.startsWith("data: {") }
            .map { parse(it.substring(6)).prop("choices") }
            .toList()
    match(frames, f.prop("sse_choices"), "SSE choices")
    match("data: [DONE]" in stream.body(), f.prop("sse_done"), "SSE termination")
    val richRequest = rich.prop("request") as JsonObject
    val richResponse = completion(richRequest)
    match(richResponse.statusCode(), 200, "rich chat response status")
    val richPayload =
        (parse(richResponse.body()) as JsonObject).apply {
            remove("id")
            remove("created")
        }
    match(richPayload, rich.prop("completion"), "HTTP rich response and chosen candidate artifacts")
    val richSse = completion(richRequest.deepCopy().apply { addProperty("stream", true) })
    match(richSse.statusCode(), 200, "rich SSE status")
    val richEvents =
        richSse
            .body()
            .lineSequence()
            .filter { it.startsWith("data: {") }
            .map { (parse(it.substring(6)) as JsonObject).apply { remove("id") } }
            .toList()
    match(richEvents, rich.prop("sse"), "HTTP rich deltas and terminal metadata")
    match("data: [DONE]" in richSse.body(), rich.prop("done"), "rich SSE finish")
}

private fun httpNestedToolHistory(
    nestedHttp: JsonElement,
    nested: JsonElement,
    backend: FixtureBackend,
    completion: CompletionCall,
) {
    val proposal = verifyNestedProposal(nestedHttp, nested.prop("initial")!!.asJsonObject, completion)
    val emitted = proposal.calls
    val nestedContinuation = nested.prop("continuation")!!.asJsonObject.deepCopy()
    val messages = nestedContinuation.prop("messages")!!.asJsonArray
    messages[1].asJsonObject.add("tool_calls", element(emitted))
    val firstId = emitted[0].prop("id").str()!!
    val secondId = emitted[1].prop("id").str()!!
    ok(
        firstId.isNotEmpty() && secondId.isNotEmpty() && firstId != secondId,
        "nested proposals use distinct caller IDs")
    messages[2].asJsonObject.addProperty("tool_call_id", secondId)
    messages[3].asJsonObject.addProperty("tool_call_id", firstId)
    val finalTurn = completion(nestedContinuation)
    match(
        listOf(proposal.syncStatus, proposal.streamStatus, finalTurn.statusCode()),
        nestedHttp.prop("statuses"),
        "successful HTTP and SSE nested tool history")
    val finalPayload =
        (parse(finalTurn.body()) as JsonObject).apply {
            remove("id")
            remove("created")
        }
    match(finalPayload, nestedHttp.prop("end"), "continued response with reverse-order results")
    verifyInvalidNestedHistory(nestedHttp, nestedContinuation, completion)
    match(
        backend.nestedPrompts,
        listOf(
            nested.prop("initial_prompt").str(),
            nested.prop("initial_prompt").str(),
            nested
                .prop("continuation_prompt")
                .str()!!
                .replace("call_nested_0", firstId)
                .replace("call_nested_1", secondId)),
        "invalid history did not call backend; continuation retained original proposal IDs and prompt")
}

private data class NestedProposal(val calls: List<JsonElement>, val syncStatus: Int, val streamStatus: Int)

private fun verifyNestedProposal(
    nestedHttp: JsonElement, nestedStart: JsonObject, completion: CompletionCall
): NestedProposal {
    fun normalizeCalls(calls: List<JsonElement>) = calls.map {
        mapOf(
            "name" to it.prop("function").prop("name").str(),
            "arguments" to parse(it.prop("function").prop("arguments").str()!!))
    }
    val nestedFirst = completion(nestedStart)
    val choice = parse(nestedFirst.body()).prop("choices").at(0)!!
    val emitted = choice.prop("message").prop("tool_calls").arr()
    match(normalizeCalls(emitted), nestedHttp.prop("normal_calls"), "validated nested proposals via HTTP")
    val nestedStream = completion(nestedStart.deepCopy().apply { addProperty("stream", true) })
    val events =
        nestedStream
            .body()
            .lineSequence()
            .filter { it.startsWith("data: {") }
            .map { parse(it.substring(6)).prop("choices").at(0)!! }
            .toList()
    val indexed = events.flatMap { it.prop("delta").prop("tool_calls").arr() }
    match(normalizeCalls(indexed), nestedHttp.prop("stream_calls"), "validated nested proposals via SSE")
    match(
        indexed.map { it.prop("index").int() },
        nestedHttp.prop("stream_indices"),
        "ordered indices for the two SSE tool proposals")
    match(
        listOf(choice.prop("finish_reason").str(), events.last().prop("finish_reason").str()),
        nestedHttp.prop("finish"),
        "nested tool finish reasons")
    match("data: [DONE]" in nestedStream.body(), nestedHttp.prop("done"), "nested tool SSE termination")
    return NestedProposal(emitted, nestedFirst.statusCode(), nestedStream.statusCode())
}

private fun verifyInvalidNestedHistory(
    nestedHttp: JsonElement, nestedContinuation: JsonObject, completion: CompletionCall
) {
    for (c in nestedHttp.prop("invalid_history").arr()) {
        val invalidHistory = nestedContinuation.deepCopy().apply { add("messages", c.prop("messages")) }
        val result = completion(invalidHistory)
        match(result.statusCode(), c.prop("status"), "${c.prop("name").str()} nested history HTTP status")
        match(
            parse(result.body()).prop("error"),
            c.prop("error"),
            "${c.prop("name").str()} nested history HTTP error")
    }
}

private fun httpConversationOwnership(f: JsonElement, s: OpenAiServer) {
    match(request(s, "/v1/models").statusCode(), f.prop("unauth"), "authentication status")
    match(
        parse(request(s, "/v1/models", key = "test-a").body()).prop("data").at(0).prop("id"),
        f.prop("model"),
        "models alias")
    val conv = request(s, "/v1/conversations", "POST", "{\"model\":\"auto\",\"ttl\":45}", "test-a")
    match(conv.statusCode(), f.prop("create"), "conversation creation status")
    val url = "/v1/conversations/" + parse(conv.body()).prop("id").str()
    f.prop("conversation_errors").arr().forEachIndexed { i, c ->
        val path = if (c.prop("kind").str() == "create") "/v1/conversations" else "$url/messages"
        val bad = request(s, path, "POST", json(c.prop("request")), "test-a")
        match(bad.statusCode(), c.prop("status"), "conversation validation status $i")
        match(parse(bad.body()).prop("error"), c.prop("error"), "conversation validation error $i")
    }
    match(request(s, url, key = "test-b").statusCode(), f.prop("other_owner"), "conversation owner isolation")
    val m = request(s, "$url/messages", "POST", "{\"content\":\"hello\"}", "test-a")
    match(m.statusCode(), 200, "conversation generation")
    match(parse(request(s, url, key = "test-a").body()).prop("turns"), 1, "conversation state after message")
    val del = request(s, url, "DELETE", key = "test-a")
    match(del.statusCode(), f.prop("delete"), "conversation deletion")
    match(del.body(), "", "empty 204")
    match(request(s, url, key = "test-a").statusCode(), 404, "deleted conversation not visible")
}

private fun httpConversationRouting(f: JsonElement, s: OpenAiServer) {
    for (prefix in listOf("/v1", "")) {
        f.prop("conversation_routes").arr().forEachIndexed { index, route ->
            val created = request(s, "$prefix/conversations", "POST", """{"model":"auto"}""", "test-a")
            match(created.statusCode(), 201, "route case $prefix/$index setup")
            val canonical = "$prefix/conversations/${parse(created.body()).prop("id").str()}"
            try {
                val affected =
                    request(
                        s,
                        canonical + route.prop("suffix").str().orEmpty(),
                        route.prop("method").str()!!,
                        route.prop("request")?.takeUnless { it.isJsonNull }?.let(::json),
                        "test-a".takeIf { route.prop("authenticated").bool() == true })
                val expected = "conversation route $prefix/$index"
                match(affected.statusCode(), route.prop("status"), "$expected status")
                val location = affected.headers().firstValue("Location").orElse(null)
                val expectedLocation = route.prop("location_suffix").str()?.let { canonical + it }
                match(location, expectedLocation, "$expected same-origin relative redirect")
                match(affected.headers().firstValue("Allow").orElse(null), route.prop("allow"), "$expected Allow")
                val body = affected.body().takeIf(String::isNotEmpty)?.let(::parse)
                if (body is JsonObject && body.prop("object").str() == "conversation") {
                    match(body.prop("id"), canonical.substringAfterLast('/'), "$expected exact conversation ID")
                    for (dynamic in listOf("id", "created", "expires_in")) body.remove(dynamic)
                }
                match(body, route.prop("response"), "$expected framework response")
                val stillPresent = request(s, canonical, key = "test-a")
                match(stillPresent.statusCode(), route.prop("still_present"), "$expected conversation preserved")
                match(
                    parse(stillPresent.body()).prop("turns"),
                    route.prop("turns"),
                    "$expected turn count unchanged")
            } finally {
                request(s, canonical, "DELETE", key = "test-a")
            }
        }
    }
}

private fun httpExplicitOptionsAndLocalPaths(
    requestJson: JsonObject,
    tools: JsonElement,
    s: OpenAiServer,
    completion: CompletionCall,
) {
    verifyHttpFunctionRoundTrip(requestJson, tools, completion)
    val structured = requestJson.deepCopy().apply { add("response_format", parse("{\"type\":\"json_object\"}")) }
    match(
        parse(completion(structured).body()).prop("choices").at(0).prop("message").prop("content"),
        "{\"ok\":true}",
        "JSON response mode")
    val unsupported = requestJson.deepCopy().apply { addProperty("logprobs", true) }
    match(completion(unsupported).statusCode(), 400, "unsupported options rejected")
    verifyHttpInputFailures(s)
}

private fun verifyHttpFunctionRoundTrip(requestJson: JsonObject, tools: JsonElement, completion: CompletionCall) {
    val req =
        requestJson.deepCopy().apply {
            add("tools", tools)
            addProperty("tool_choice", "required")
        }
    val result = parse(completion(req).body()).prop("choices").at(0)
    match(result.prop("finish_reason"), "tool_calls", "function finish reason")
    val tool = result.prop("message").prop("tool_calls").at(0)!!
    match(tool.prop("function").prop("name"), "somar", "function name")
    match(
        parse(tool.prop("function").prop("arguments").str()!!), parse("{\"a\":7,\"b\":5}"), "function arguments")
    val follow =
        req.deepCopy().apply {
            remove("tool_choice")
            val history = getAsJsonArray("messages")
            history.add(
                JsonObject().apply {
                    addProperty("role", "assistant")
                    addProperty("content", "")
                    add("tool_calls", JsonArray().apply { add(tool) })
                })
            history.add(
                JsonObject().apply {
                    addProperty("role", "tool")
                    addProperty("tool_call_id", tool.prop("id").str())
                    addProperty("content", "12")
                })
        }
    match(
        parse(completion(follow).body()).prop("choices").at(0).prop("message").prop("content"),
        "O total é 12.",
        "tool round trip")
}

private fun verifyHttpInputFailures(s: OpenAiServer) {
    match(request(s, "/chat/completions", "POST", "{", "test-a").statusCode(), 400, "bad JSON rejected")
    match(request(s, "/chat/completions", "POST", "{}", "test-a").statusCode(), 400, "empty message rejected")
    match(
        request(
                s,
                "/chat/completions",
                "POST",
                "{\"model\":\"auto\",\"messages\":[{\"role\":\"user\",\"content\":\"limited\"}]}",
                "test-a")
            .statusCode(),
        429,
        "upstream throttle propagated")
    match(
        request(
                s,
                "/chat/completions",
                "POST",
                "{\"model\":\"auto\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"file\"," +
                    "\"file\":{\"path\":\"local-test.txt\"}}]}]}",
                "test-a")
            .statusCode(),
        400,
        "remote HTTP client cannot read local paths")
}

private fun invalidHttpByteContract() {
    val adapter = OpenAiAdapter(FixtureBackend())
    val malformedUtf8 = byteArrayOf(0xC3.toByte())
    val response = adapter.request("POST", "/v1/chat/completions", malformedUtf8)
    match(response.status, 400, "invalid UTF-8 request returns HTTP 400")
    match(
        parse(response.text()).prop("error").prop("message").str(),
        "Invalid JSON request",
        "invalid UTF-8 request does not expose the decoder error")
}

private fun mixedAttachmentContract(fixture: JsonObject) {
    val mixed = fixture.prop("mixed_attachments")!!
    verifyDirectAttachmentQuotas(mixed)
    val payload = mixed.prop("request")!!.asJsonObject
    verifyMixedDirectAttachments(mixed, payload)
    val capture = AttachmentCapture(FixtureBackend())
    OpenAiServer(capture, port = 0, policy = OpenAiPolicy(apiKeys = listOf("local-test"))).start().use { server ->
        fun submit(body: JsonElement) = request(server, "/v1/chat/completions", "POST", json(body), "local-test")
        verifyMixedHttpAttachments(mixed, payload, capture, ::submit)
        verifyHttpAttachmentQuotas(mixed, capture, ::submit)
    }
    println("PASS mixed file/image/ZIP order, exact bytes, names and HTTP validation")
}

private fun verifyDirectAttachmentQuotas(mixed: JsonElement) {
    for (case in mixed.prop("count_cases").arr()) {
        val label = case.prop("name").str()!!
        val inputs = case.prop("messages")!!.asJsonArray
        val expected = case.prop("error").str()
        if (expected != null) {
            val error = fails<IllegalArgumentException>(label) { prepareMessages(inputs, allowLocal = false) }
            match(error.message, expected, "$label: expected attachment quota precedence")
        } else {
            val prepared = prepareMessages(inputs, allowLocal = false)
            match(prepared.prompt, case.prop("prompt"), "$label preserves text and ZIP marker")
            match(prepared.attachments.size, case.prop("count"), "$label produces the same number of attachments")
        }
    }
}

private fun verifyMixedDirectAttachments(mixed: JsonElement, payload: JsonObject) {
    val input = payload.prop("messages")!!.asJsonArray
    val direct = prepareMessages(input, allowLocal = false)
    match(direct.prompt, mixed.prop("direct_prompt"), "mixed direct prompt inserts the exact ZIP member notice")
    match(
        describeAttachments(direct.attachments),
        mixed.prop("attachments"),
        "mixed direct attachment order, MIME, filename and bytes")
}

private fun describeAttachments(items: List<Attachment>) = items.map { attachment ->
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(attachment.bytes())
    mapOf(
        "filename" to attachment.filename.replace(Regex("^input_[a-f0-9]+\\.png$"), "<image>.png"),
        "kind" to attachment.attachmentType,
        "mime" to attachment.mimeType,
        "sha256" to digest.joinToString("") { "%02x".format(it.toInt() and 0xff) })
}

private class AttachmentCapture(private val backend: FixtureBackend) : GeminiBackend by backend {
    private val calls = mutableListOf<Pair<String, List<Attachment>>>()

    fun count(): Int = synchronized(calls) { calls.size }

    fun single(): Pair<String, List<Attachment>> = synchronized(calls) { calls.single() }

    fun lastAttachmentCount(): Int = synchronized(calls) { calls.last().second.size }

    override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput {
        val attachments = options.attachments
        synchronized(calls) { calls += prompt to attachments.toList() }
        return backend.generate(prompt, options, onDelta)
    }
}

private fun verifyMixedHttpAttachments(
    mixed: JsonElement, payload: JsonObject, capture: AttachmentCapture, submit: (JsonElement) -> HttpResponse<String>
) {
    val ok = submit(payload)
    match(ok.statusCode(), 200, "mixed HTTP completion status")
    val stable =
        (parse(ok.body()) as JsonObject).apply {
            remove("id")
            remove("created")
        }
    match(stable, mixed.prop("http_response"), "mixed HTTP completion matches the fixture")
    val observed = capture.single()
    match(
        observed.first,
        mixed.prop("http_prompt"),
        "mixed HTTP prompt matches the fixture without a ZIP expansion notice")
    match(
        describeAttachments(observed.second),
        mixed.prop("attachments"),
        "mixed HTTP attachments preserve order, MIME, filename and bytes")
    for (bad in mixed.prop("invalid").arr()) {
        val response = submit(bad.prop("request")!!)
        val name = bad.prop("name").str().orEmpty()
        match(response.statusCode(), bad.prop("status"), "$name: HTTP status")
        match(parse(response.body()).prop("error"), bad.prop("error"), "$name: HTTP error shape")
    }
    match(capture.count(), 1, "invalid file forms do not reach the backend")
}

private fun verifyHttpAttachmentQuotas(
    mixed: JsonElement, capture: AttachmentCapture, submit: (JsonElement) -> HttpResponse<String>
) {
    for (case in mixed.prop("count_cases").arr()) {
        for (sample in case.prop("http").arr()) {
            verifyHttpAttachmentQuota(case, sample, capture, submit)
        }
    }
}

private fun verifyHttpAttachmentQuota(
    case: JsonElement, sample: JsonElement, capture: AttachmentCapture, submit: (JsonElement) -> HttpResponse<String>
) {
    val name = case.prop("name").str()!!
    val stream = sample.prop("stream").bool()!!
    val baseline = capture.count()
    val response =
        submit(element(mapOf("model" to "auto", "messages" to case.prop("messages"), "stream" to stream)))
    match(response.statusCode(), sample.prop("status"), "$name HTTP stream=$stream status")
    val hasSse = response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream")
    match(hasSse, sample.prop("sse"), "$name HTTP stream=$stream starts SSE only after validation")
    if (sample.prop("error") != null) {
        match(
            parse(response.body()).prop("error"), sample.prop("error"), "$name HTTP stream=$stream error")
        match(
            capture.count(),
            baseline,
            "$name HTTP stream=$stream rejects before the backend")
    } else {
        match(
            capture.count(),
            baseline + 1,
            "$name HTTP stream=$stream calls backend once")
        match(
            capture.lastAttachmentCount(),
            case.prop("count"),
            "$name HTTP stream=$stream attachment count")
        if (stream)
            ok(response.body().trimEnd().endsWith("data: [DONE]"), "$name accepted stream completes")
    }
}

private fun seededSessionContract(fixture: JsonObject) {
    val observed = fixture.prop("session_contract")!!
    fun current(chat: ChatSession) = mapOf("metadata" to chat.metadata, "turn" to chat.turn.index)
    val turns = mutableListOf<Map<String, Any?>>()
    val controlled =
        object : GeminiBackend {
            override fun listModels() = emptyList<Model>()

            override fun generate(
                prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?
            ): ModelOutput {
                val (model, turn, temporary) = options
                turns +=
                    mapOf(
                        "prompt" to prompt,
                        "metadata" to listOf(turn.cid, turn.rid, turn.rcid),
                        "turn" to turn.index,
                        "temporary" to temporary,
                        "stream" to (onDelta != null))
                if (prompt == "falha sintética") throw RequestFailed(prompt)
                val wire = if (onDelta == null) "initial_wire" else "continued_wire"
                return parseGuestResponse(observed.prop(wire).str()!!, model, turn, onDelta)
            }
        }
    val chat =
        controlled.newChat("auto", temporary = false, metadata = observed.prop("seed").arr().map { it.str()!! })
    match(
        fails<GeminiError>("choice before response") { chat.chooseCandidate(0) }.message,
        observed.prop("no_candidate"),
        "no response to choose from")
    val first = chat.generate(observed.prop("history")!!.asJsonArray)
    match(first.toMap(), observed.prop("first"), "restored metadata first turn and two candidates")
    match(
        fails<GeminiError>("choice outside candidates") { chat.chooseCandidate(10) }.message,
        observed.prop("invalid_choice"),
        "invalid candidate selection")
    match(chat.chooseCandidate(0).toMap(), observed.prop("chosen"), "candidate chosen by index")
    match(chat.lastOutput?.toMap(), observed.prop("selected"), "selection changes current turn output")
    match(
        mapOf(
            "output" to first.toMap(),
            "text" to first.text,
            "thoughts" to first.thoughts,
            "display" to first.toString(),
            "same_output" to (chat.lastOutput === first)),
        observed.prop("retained_after_choice"),
        "retained response follows candidate choice")
    val deltas = mutableListOf<Map<String, Any?>>()
    val next =
        chat.stream(observed.prop("continuation").str()!!) { delta -> deltas += current(chat) + ("delta" to delta) }
    match(deltas, observed.prop("during"), "stream callbacks see previous metadata until the turn completes")
    match(next.toMap(), observed.prop("final"), "stream result and numeric completion flag")
    match(
        fails<RequestFailed>("controlled follow-up failure") { chat.generate("falha sintética") }.message,
        observed.prop("failure"),
        "same failure text")
    match(
        current(chat) + ("output" to chat.lastOutput?.toMap()),
        observed.prop("after_failure"),
        "failed turn preserves previous candidate and metadata")
    match(turns, observed.prop("calls"), "actual restored and selected IDs, turn indices and prompts sent to backend")
    chat.reset()
    match(current(chat), observed.prop("reset"), "reset clears restored metadata and turn count")
    verifySessionLocalPaths(observed.prop("local_paths")!!)
    println("PASS restored conversation, candidate selection, streamed continuation and rollback")
}

private fun verifySessionLocalPaths(localPaths: JsonElement) {
    val guest = GeminiGuest(temporary = true)
    match(
        guest.newChat().temporary,
        localPaths.prop("default").prop("inherited"),
        "session inherits guest temporary setting")
    match(
        guest.newChat(temporary = false).temporary,
        localPaths.prop("default").prop("disabled"),
        "session explicit false overrides guest temporary setting")
    val captures = mutableListOf<Map<String, Any>>()
    var invoked = 0
    val fileBackend =
        object : GeminiBackend {
            override fun listModels() = emptyList<Model>()

            override fun generate(
                prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?
            ): ModelOutput {
                val attachments = options.attachments
                invoked++
                captures += attachments.map {
                    mapOf("name" to it.filename, "text" to it.bytes().toString(Charsets.UTF_8))
                }
                return ModelOutput(
                    "c_file",
                    "r_file",
                    "rc_file",
                    "Fixture",
                    listOf(Candidate("rc_file", 0, "Resposta de teste.", done = true)))
            }
        }
    val folder = Files.createTempDirectory("gemini-file-policy-")
    val path = folder.resolve("local-test.txt")
    try {
        Files.writeString(path, "Marcador sintético.")
        val msg =
            parse("""[{"role":"user","content":[{"type":"text","text":"Leia."},{"type":"file","file":{}}]}]""")
                .asJsonArray
        val source = msg[0].prop("content").at(1).prop("file")!!.asJsonObject
        source.addProperty("path", path.toString())
        val session = fileBackend.newChat("auto")
        match(
            fails<IllegalArgumentException>("disabled local attachment path") {
                    session.generate(msg, allowLocalPaths = false)
                }
                .message,
            localPaths.prop("deny"),
            "matches the expected local-path restriction")
        match(invoked, 0, "denied path never reaches backend")
        match(session.turn.index, 0, "denied path does not consume a session turn")
        match(session.generate(msg).text, localPaths.prop("text"), "default policy still accepts local files")
        match(captures, localPaths.prop("tokens"), "accepted path preserves filename and bytes")
        match(session.turn.index, localPaths.prop("turns"), "permitted local file commits one turn")
        source.remove("path")
        source.addProperty("filename", "local-test.txt")
        source.addProperty(
            "data", "data:text/plain;base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(path)))
        captures.clear()
        match(
            session.generate(msg, allowLocalPaths = false).text,
            localPaths.prop("text"),
            "disabled local paths still allow supported data URI")
        match(captures, localPaths.prop("tokens"), "in-memory file bytes unchanged under restrictive policy")
    } finally {
        Files.deleteIfExists(path)
        Files.deleteIfExists(folder)
    }
}

private fun concurrency() {
    val backend = FixtureBackend()
    val chat = backend.newChat("auto", maxTurns = 30)
    val pool = Executors.newFixedThreadPool(8)
    val began = CountDownLatch(1)
    val held = CountDownLatch(1)
    try {
        pool.invokeAll((1..24).map { Callable { chat.generate("message $it") } }).forEach {
            ok(it.get().text.isNotBlank(), "concurrent reply")
        }
        match(chat.turn.index, 24, "concurrent serialization and no lost turns")
        val async =
            pool.submit<ModelOutput> {
                chat.generate(
                    "stream",
                    onDelta = {
                        began.countDown()
                        check(held.await(3, TimeUnit.SECONDS))
                    })
            }
        ok(began.await(3, TimeUnit.SECONDS), "stream reached callback")
        fails<GeminiError>("reject reset during active stream") { chat.reset() }
        fails<GeminiError>("reject second stream during active stream") { chat.generate("second", onDelta = {}) }
        fails<GeminiError>("reject blocking request during active stream") { chat.generate("second") }
        held.countDown()
        ok(async.get(3, TimeUnit.SECONDS).text.isNotEmpty(), "stream finishes")
        fails<RequestFailed>("failed request does not commit") { chat.generate("failed") }
        match(chat.turn.index, 25, "failed turn not counted")
        val lastCommitted = chat.lastOutput
        val callbackFailure = IllegalStateException("Synthetic callback failure")
        ok(
            fails<IllegalStateException>("caller callback failure propagates") {
                chat.stream("callback failure") { throw callbackFailure }
            } === callbackFailure,
            "same caller exception propagated")
        ok(chat.lastOutput === lastCommitted, "callback failure preserves the last committed output")
        match(chat.turn.index, 25, "callback failure does not commit a turn")
        chat.generate("after callback failure")
        match(chat.turn.index, 26, "callback failure clears the in-flight guard")
        val expires = backend.newChat("auto", ttl = Duration.ofMillis(15))
        expires.generate("first")
        Thread.sleep(35)
        expires.generate("second")
        match(expires.turn.index, 1, "expired session resets counter")
        val limited =
            backend.newChat("auto", maxTurns = 1, metadata = listOf("c_existing", "r_existing", "rc_existing"))
        match(limited.metadata, listOf("c_existing", "r_existing", "rc_existing"), "seed session metadata")
        limited.generate("first")
        fails<GeminiError>("turn cap") { limited.generate("second") }
        limited.chooseCandidate(0)
        limited.reset()
        match(limited.turn, Turn(), "reset metadata")
    } finally {
        held.countDown()
        pool.shutdownNow()
    }
    println("PASS concurrency: 24 concurrent turns, stream exclusion, failed-turn rollback, TTL, turn cap and reset")
}

private fun activeStreamExpiryContract() {
    val ttl = Duration.ofSeconds(1)
    val chat = FixtureBackend().newChat("auto", ttl = ttl)
    val first = chat.generate("First turn")
    val committed = chat.turn
    var checked = false
    val result =
        chat.stream("Streaming turn") {
            if (!checked) {
                checked = true
                ok(chat.lastOutput === first, "previous result visible when streaming begins")
                Thread.sleep(ttl.toMillis() + 100)
                val busy =
                    fails<GeminiError>("overlapping call after session TTL elapses") { chat.generate("Overlap") }
                match(
                    busy.message,
                    "Chat session already has a request in progress",
                    "busy request reports the overlap")
                match(chat.turn, committed, "rejected overlap cannot reset committed turn metadata")
                ok(chat.lastOutput === first, "rejected overlap cannot discard the last committed result")
            }
        }
    ok(checked && chat.lastOutput === result, "active stream still commits after the rejected overlap")
    match(chat.turn.index, committed.index + 1, "active stream advances exactly one turn")
}

private fun live(fixture: JsonObject) {
    val guest = GeminiGuest(timeout = Duration.ofSeconds(25), diagnostics = true)
    val observed =
        object : GeminiBackend by guest {
            override fun generate(
                prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?
            ): ModelOutput {
                try {
                    return guest.generate(prompt, options, onDelta)
                } catch (e: GeminiError) {
                    System.err.println(
                        "LIVE upstream failure: ${e.javaClass.simpleName}: ${e.message};" +
                            " ${e.cause?.javaClass?.simpleName ?: "no nested cause"}")
                    throw e
                }
            }
        }
    val available = guest.listModels()
    println("LIVE guest catalog: ${available.map { it.id }}")
    val tool = fixture.prop("tools")!!
    val req =
        parse(
            "{\"model\":\"auto\",\"messages\":[{\"role\":\"user\",\"content\":\"Chame a função somar com os " +
                "inteiros a=7 e b=5.\"}],\"tool_choice\":{\"type\":\"function\",\"function\":{\"name\":\"somar\"}}" +
                "}")
            as JsonObject
    req.add("tools", tool)
    OpenAiServer(observed, port = 0).start().use { s ->
        val first = request(requestBuilder(s, "/v1/chat/completions", Duration.ofSeconds(38)), "POST", json(req), null)
        check(first.statusCode() == 200) {
            "LIVE tool request returned HTTP ${first.statusCode()};" +
                " ${parse(first.body()).prop("error").prop("message").str()}"
        }
        val result = parse(first.body()).prop("choices").at(0)
        val call =
            result.prop("message").prop("tool_calls").at(0)
                ?: error("live backend did not return a function proposal")
        val arguments = parse(call.prop("function").prop("arguments").str()!!)
        match(result.prop("finish_reason"), "tool_calls", "LIVE tool finish reason")
        match(call.prop("function").prop("name"), "somar", "LIVE function name")
        match(arguments, parse("{\"a\":7,\"b\":5}"), "LIVE function arguments")
        println("LIVE tool: HTTP 200, somar(7, 5); computed 12 in local test")
        req.remove("tool_choice")
        req.remove("tools")
        req.getAsJsonArray("messages").apply {
            add(
                JsonObject().apply {
                    addProperty("role", "assistant")
                    addProperty("content", "")
                    add("tool_calls", JsonArray().apply { add(call) })
                })
            add(
                JsonObject().apply {
                    addProperty("role", "tool")
                    addProperty("tool_call_id", call.prop("id").str())
                    addProperty("content", "12")
                })
        }
        val second = request(requestBuilder(s, "/v1/chat/completions", Duration.ofSeconds(38)), "POST", json(req), null)
        check(second.statusCode() == 200) {
            "LIVE follow-up returned HTTP ${second.statusCode()};" +
                " ${parse(second.body()).prop("error").prop("message").str()}"
        }
        val text = parse(second.body()).prop("choices").at(0).prop("message").prop("content").str().orEmpty()
        ok(Regex("\\b12\\b").containsMatchIn(text), "LIVE final response referred to the supplied result")
        println("LIVE final response: HTTP 200 and contains 12")
    }
}

private fun liveStream() {
    val guest = GeminiGuest(timeout = Duration.ofSeconds(30), diagnostics = true)
    val chat = guest.newChat("auto")
    val seen = mutableListOf<String>()
    val one = chat.generate("Memorize o código de teste 8172 e responda apenas: anotado.", onDelta = seen::add)
    ok(
        one.text.isNotBlank() && seen.isNotEmpty(),
        "LIVE upstream delivered at least one text delta and nonempty final text")
    ok(
        chat.turn.index == 1 && chat.turn.cid.isNotBlank() && chat.turn.rid.isNotBlank(),
        "LIVE upstream returned conversation identifiers")
    println("LIVE streaming: ${seen.size} text delta(s), one committed turn and upstream conversation identifiers")
    val two = chat.generate("Qual era o código que pedi para memorizar? Responda só com o número.")
    ok(Regex("\\b8172\\b").containsMatchIn(two.text), "LIVE follow-up preserved conversation context")
    ok(chat.turn.index == 2 && chat.turn.cid == one.cid, "LIVE follow-up stayed in the same conversation")
    println(
        "LIVE stateful chat: second turn retained the synthetic code and the same upstream conversation identifier")
}

private fun liveFile() {
    val guest = GeminiGuest(timeout = Duration.ofSeconds(30), diagnostics = true)
    val attachment =
        Attachment.of("synthetic-attachment.txt", "Identificador de teste: 93742\n".toByteArray(Charsets.UTF_8))
    val output =
        guest.ask(
            "Leia o arquivo anexado e responda somente com o identificador de teste que está nele.",
            model = "auto",
            attachments = listOf(attachment))
    ok(
        Regex("\\b93742\\b").containsMatchIn(output.text),
        "LIVE response reproduced a code present only in a synthetic attachment")
    println("LIVE attachment: upstream returned the identifier available only in the synthetic text file")
}

private fun timingAndBoundedAttachments() {
    timingReads()
    incrementalGuestLines()
    checkBoundedReadsWithZeroProgress()
    val userFile = Attachment.of("explicit.txt", "unit marker".toByteArray())
    localAttachmentQuota(userFile)
    boundedArchiveAndImmutableBytes(userFile)
    restoredHistoryAttachment(userFile)
    cancelledGuestTiming()
    println("PASS timing wrapper, cancelled guest, bounded expansion and attachments with history")
}

private fun timingReads() {
    val bytes = byteArrayOf(10, 20, 30, 40)
    var first = 0
    val timing = TimingInput(bytes.inputStream()) { first++ }
    ok(timing.read(ByteArray(0)) == 0 && first == 0, "zero bytes do not emit a body event")
    ok(timing.read() == 10 && first == 1, "first single byte emits one event")
    val buffer = ByteArray(8)
    ok(
        timing.read(buffer, 2, 3) == 3 && buffer.sliceArray(2..4).contentEquals(byteArrayOf(20, 30, 40)),
        "timing wrapper preserves chunk bytes and offset")
    ok(timing.read(buffer) == -1 && first == 1, "end of input does not emit a second event")
    val chunkFirst = TimingInput(bytes.inputStream()) { first++ }
    ok(chunkFirst.read(buffer) == 4 && first == 2, "first bulk read emits one event")
}

private fun incrementalGuestLines() {
    val held = java.io.PipedInputStream()
    val producer = java.io.PipedOutputStream(held)
    val firstLine = CountDownLatch(1)
    val pipeReader = Executors.newSingleThreadExecutor()
    try {
        val safe =
            pipeReader.submit<List<Pair<String, Boolean>>> {
                val seen = mutableListOf<Pair<String, Boolean>>()
                held.use { input ->
                    lines(input) { line, tail ->
                        seen.add(line to tail)
                        firstLine.countDown()
                    }
                }
                seen
            }
        producer.write("wire-prefix\n".toByteArray())
        producer.flush()
        ok(
            firstLine.await(2, TimeUnit.SECONDS),
            "framing emits the first line while later bytes and EOF are held back")
        producer.write("text-frame".toByteArray())
        producer.close()
        ok(
            safe.get(2, TimeUnit.SECONDS) == listOf("wire-prefix" to false, "text-frame" to true),
            "framing preserves the complete prefix and an unterminated tail")
    } finally {
        producer.close()
        held.close()
        pipeReader.shutdownNow()
    }
}

private fun checkBoundedReadsWithZeroProgress() {
    val input =
        object : java.io.InputStream() {
            private val data = byteArrayOf(42, -1, 3).inputStream()
            override fun read() = data.read()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
        }
    ok(input.takeBytes(2).contentEquals(byteArrayOf(42, -1)), "zero bulk progress reads exact bytes singly")
    ok(input.takeBytes(3).contentEquals(byteArrayOf(3)), "fallback stops on EOF without treating 0xff as EOF")
}

private fun localAttachmentQuota(userFile: Attachment) {
    val guestValidation = GeminiGuest().also { it.cancelRequests() }
    val excessive = List(MAX_FILES_PER_REQUEST + 1) { userFile }
    val localQuota =
        fails<IllegalArgumentException>("guest rejects over-quota local files before consulting its model catalog") {
            guestValidation.generate("Synthetic budget case.", GenerationOptions(attachments = excessive))
        }
    match(
        localQuota.message,
        "at most $MAX_FILES_PER_REQUEST files are allowed per request",
        "local attachment quota takes precedence over network setup")
}

private fun boundedArchiveAndImmutableBytes(userFile: Attachment) {
    val zipped =
        java.io.ByteArrayOutputStream().apply {
            java.util.zip.ZipOutputStream(this).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("mark.txt"))
                zip.write(userFile.bytes())
                zip.closeEntry()
            }
        }
    val attachment = Attachment.of("bounded.zip", zipped.toByteArray())
    ok(
        attachment.expandZip(userFile.size).single().bytes().contentEquals(userFile.bytes()),
        "bounded ZIP succeeds at exact limit")
    match(
        attachment.expandZipWithinRequest(1, userFile.size).single().filename,
        "mark.txt",
        "request ZIP budget accepts exact byte and file limits")
    match(
        fails<IllegalArgumentException>("insufficient remaining ZIP byte budget") {
                attachment.expandZipWithinRequest(1, userFile.size - 1)
            }
            .message,
        "combined file attachments exceed 100 MiB per request",
        "request rejects ZIP whose directory does not fit remaining bytes")
    val originalBytes = userFile.bytes()
    userFile.bytes().fill(0)
    val wireBytes = okio.Buffer().also(userFile::writeTo).readByteArray()
    ok(
        wireBytes.contentEquals(originalBytes),
        "upload writes the original bytes without exposing the immutable payload")
    fails<IllegalArgumentException>("bounded ZIP rejects a member beyond chosen expansion size") {
        attachment.expandZip(userFile.size - 1)
    }
}

private fun restoredHistoryAttachment(userFile: Attachment) {
    var received = emptyList<Attachment>()
    val backend =
        object : GeminiBackend {
            override fun listModels() = emptyList<Model>()

            override fun generate(
                prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?
            ): ModelOutput {
                val attachments = options.attachments
                val model = options.model
                received = attachments
                return ModelOutput("c", "r", "rc_x", model, listOf(Candidate("rc_x", 0, "done")))
            }
        }
    val history =
        parse(
                """[{"role":"user","content":"Previous test."},{"role":"assistant","content":"OK."},""" +
                    """{"role":"user","content":"Read the attachment."}]""")
            .asJsonArray
    ok(
        backend.newChat("auto").generate(history, listOf(userFile)).text == "done" && received.single() === userFile,
        "explicit file stays attached with restored history")
}

private fun cancelledGuestTiming() {
    val guest = GeminiGuest()
    guest.cancelRequests()
    guest.cancelRequests()
    val events = mutableListOf<GuestTiming>()
    val error =
        fails<RequestFailed>("cancelled guest cannot start a new request") {
            guest.measureCalls({ events.add(it) }) { guest.init() }
        }
    ok(
        error.message.orEmpty().contains("cancelled") &&
            events.map { it.stage } == listOf(GuestStage.REQUEST_START, GuestStage.RESPONSE_CLOSED),
        "cancelled guest observed no headers or body and did not contact upstream")
    ok(events[1].atNanos >= events[0].atNanos, "stages use monotonic clock order")
}

private fun completionContract(fixture: JsonObject) {
    val contract = fixture.prop("completion_contract") ?: error("Missing completion contract fixture")
    val backend = CompletionBackend(contract)
    OpenAiServer(backend, port = 0, policy = OpenAiPolicy(apiKeys = listOf("test-a"))).start().use { server ->
        contract.prop("cases").arr().forEach { verifyCompletionCase(server, backend, it) }
    }
    val adapter = OpenAiAdapter(backend)
    verifyCallerDisconnect(adapter)
    verifyUpstreamCancellation(adapter)
    verifyUnexpectedBackendFailure(adapter)
    println("PASS fixture completion contract: local JSON validation, tools, and interrupted SSE")
}

private class CompletionBackend(private val contract: JsonElement) : GeminiBackend {
    val calls = java.util.concurrent.atomic.AtomicInteger()

    override fun listModels() = listOf(Model("auto", 0, "", "Auto", "auto", "fixture"))

    override fun generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput {
        calls.incrementAndGet()
        val key = prompt.substringBefore('\n')
        if (key == "after") onDelta?.invoke("texto parcial")
        if (key in setOf("before", "after")) throw java.io.IOException("synthetic upstream read failure")
        if (key == "unexpected_upstream") {
            onDelta?.invoke("controlled partial text")
            error("synthetic backend details, not for the caller")
        }
        if (key == "cancel_upstream")
            throw java.util.concurrent.CancellationException("synthetic upstream cancellation")
        val rendered = contract.prop("response_texts").prop(key).str()!!
        return ModelOutput(
            "c_fixture",
            "r_fixture",
            "rc_fixture",
            "Fixture",
            listOf(Candidate("rc_fixture", 0, rendered, done = true)))
    }
}

private fun normalizeCompletion(v: JsonElement): JsonElement =
    when (v) {
        is JsonObject ->
            JsonObject().apply {
                v.entrySet()
                    .filter { it.key !in setOf("id", "created") }
                    .forEach { (k, v) -> add(k, normalizeCompletion(v)) }
            }
        is JsonArray -> JsonArray().apply { v.forEach { add(normalizeCompletion(it)) } }
        else -> v
    }

private fun verifyCompletionCase(server: OpenAiServer, backend: CompletionBackend, case: JsonElement) {
    val label = case.prop("name").str()!!
    val req = case.prop("request")!!.asJsonObject
    val raw = case.prop("request_raw").str()
    val before = backend.calls.get()
    val reply = request(server, "/v1/chat/completions", "POST", raw ?: json(req), "test-a")
    val streamBody =
        if (raw != null) "{\"stream\":true,${raw.substring(1)}"
        else json(req.deepCopy().apply { addProperty("stream", true) })
    val guard = case.prop("schema_guard").str()
    if (guard != null) {
        val stream = request(server, "/v1/chat/completions", "POST", streamBody, "test-a")
        verifyCompletionSchemaRejection(label, guard, reply, stream)
        match(backend.calls.get(), before, "$label no generation for malformed schema")
    } else {
        match(reply.statusCode(), case.prop("status"), "$label sync status")
        match(normalizeCompletion(parse(reply.body())), case.prop("body"), "$label sync body")
        val stream = request(server, "/v1/chat/completions", "POST", streamBody, "test-a")
        verifyCompletionStream(label, case, stream)
    }
}

private fun verifyCompletionSchemaRejection(
    label: String, guard: String, reply: HttpResponse<String>, stream: HttpResponse<String>
) {
    val expected =
        mapOf("message" to guard, "type" to "invalid_request_error", "param" to null, "code" to null)
    for (result in listOf(reply, stream)) {
        match(result.statusCode(), 400, "$label malformed schema HTTP status")
        match(parse(result.body()).prop("error"), expected, "$label fails before streaming")
        ok(
            !result.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"),
            "$label response is not SSE")
    }
}

private fun verifyCompletionStream(label: String, case: JsonElement, stream: HttpResponse<String>) {
    match(stream.statusCode(), 200, "$label stream status")
    val timeline =
        stream
            .body()
            .lineSequence()
            .filter { it.startsWith("data: ") }
            .map { it.removePrefix("data: ") }
            .toList()
    match(timeline.count { it == "[DONE]" }, 1, "$label one terminal event")
    match(timeline.lastOrNull() == "[DONE]", case.prop("done"), "$label terminal event last")
    val events = timeline.filterNot { it == "[DONE]" }.map(::parse)
    match(events.map(::normalizeCompletion), case.prop("events"), "$label stream event order and error body")
    ok(events.mapNotNull { it.prop("id").str() }.distinct().size <= 1, "$label stable stream ID")
}

private fun verifyCallerDisconnect(adapter: OpenAiAdapter) {
    for (cancelOnFlush in listOf(false, true)) {
        val closedStream =
            object : AdapterExchange {
                override val requestMethod = "POST"
                override val rawPath = "/v1/chat/completions"
                override val requestBody =
                    """{"model":"auto","stream":true,"messages":[{"role":"user","content":"after"}]}"""
                        .byteInputStream()
                var writes = 0
                var closed = false
                override val responseBody =
                    object : java.io.OutputStream() {
                        override fun write(value: Int) = error("Unexpected single-byte transport write")

                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            writes++
                            if (!cancelOnFlush) throw java.io.IOException("controlled caller disconnect")
                        }

                        override fun flush() {
                            if (cancelOnFlush)
                                throw java.util.concurrent.CancellationException("controlled sink cancellation")
                        }
                    }
                override var status = -1

                override fun requestHeader(name: String) = null

                override fun responseHeader(name: String, value: String) = Unit

                override fun begin(status: Int, length: Long) {
                    this.status = status
                }

                override fun close() {
                    closed = true
                    requestBody.close()
                }
            }
        val phase = if (cancelOnFlush) "cancelled flush" else "failed write"
        adapter.dispatch(closedStream)
        match(closedStream.status, 200, "$phase commits headers before disconnect")
        match(closedStream.writes, 1, "$phase must not attempt an upstream error or terminal write")
        ok(closedStream.closed, "$phase still closes the exchange")
    }
}

private fun verifyUpstreamCancellation(adapter: OpenAiAdapter) {
    val upstream =
        adapter.request(
            "POST",
            "/v1/chat/completions",
            """{"model":"auto","stream":true,"messages":[{"role":"user","content":"cancel_upstream"}]}"""
                .toByteArray(),
        )
    val frames = upstream.text().lineSequence().filter { it.startsWith("data: ") }.toList()
    match(upstream.status, 200, "upstream cancellation keeps stream headers")
    match(
        frames,
        listOf(
            """data: {"error":{"message":"upstream request """ +
                """failed","type":"upstream_error","param":null,"code":null}}""",
            "data: [DONE]",
        ),
        "upstream cancellation still reports the existing error and one terminal event")
}

private fun verifyUnexpectedBackendFailure(adapter: OpenAiAdapter) {
    val prompt = "unexpected_upstream"
    val request = parse("""{"model":"auto","messages":[{"role":"user","content":"$prompt"}]}""") as JsonObject
    val response = adapter.request("POST", "/v1/chat/completions", json(request).toByteArray())
    val expected =
        mapOf("message" to "upstream request failed", "type" to "upstream_error", "param" to null, "code" to null)
    match(response.status, 502, "unexpected custom backend failure has stable HTTP status")
    match(parse(response.text()).prop("error"), expected, "HTTP cannot expose custom backend details")
    request.addProperty("stream", true)
    val stream = adapter.request("POST", "/v1/chat/completions", json(request).toByteArray())
    val frames =
        stream.text().lineSequence().filter { it.startsWith("data: ") }.map { it.removePrefix("data: ") }.toList()
    match(stream.status, 200, "unexpected custom backend failure keeps committed SSE status")
    match(frames.size, 3, "unexpected backend failure emits just one partial, one error and one terminal event")
    match(parse(frames[0]).prop("choices").at(0).prop("delta").prop("content").str(), "controlled partial text",
        "unexpected backend failure retains the written delta")
    match(parse(frames[1]).prop("error"), expected, "SSE cannot expose custom backend details")
    match(frames[2], "[DONE]", "unexpected backend failure has one terminal event")
}

fun main(args: Array<String>) {
    val input =
        object {}.javaClass.getResourceAsStream("/behavior-fixtures.json") ?: error("Missing regression fixture")
    val fixture = input.bufferedReader(Charsets.UTF_8).use { parse(it.readText()) } as JsonObject
    when (args.firstOrNull()) {
        "live" -> live(fixture)
        "live-stream" -> liveStream()
        "live-file" -> liveFile()
        "live-formats" -> assertions += liveAttachmentFormats()
        "live-office-images" ->
            assertions += liveOfficeAndOtherImages(requiredInputPath(args, "synthetic input directory"))
        "live-public-image" ->
            assertions += livePublicImage(requiredInputPath(args, "one-line URL file"), optionalLabel(args))
        "live-tool-recovery" -> assertions += liveToolRecovery()
        "live-json-mode" -> assertions += liveHttpModes("json")
        "live-conversation" -> assertions += liveHttpModes("conversation")
        else -> localContracts(fixture)
    }
    println("$assertions assertions passed")
}

private fun requiredInputPath(args: Array<String>, label: String): Path =
    Path.of(args.getOrNull(1) ?: error("$label required"))

private fun optionalLabel(args: Array<String>): Path? = args.getOrNull(2)?.let(Path::of)

private fun localContracts(fixture: JsonObject) {
    fixtureRegressions(fixture)
    candidateContainerContract()
    cliContract(fixture)
    httpAndEdge(fixture)
    invalidHttpByteContract()
    completionContract(fixture)
    mixedAttachmentContract(fixture)
    seededSessionContract(fixture)
    concurrency()
    activeStreamExpiryContract()
    assertions += checkToolRecovery()
    assertions += checkBootstrapBackoff()
    assertions += checkRichParserBoundaries()
    assertions += checkSuggestionGroups()
    assertions += checkToolDocumentBoundaries()
    assertions += checkStreamMetadataBoundaries()
    assertions += checkJsonModeBoundaries()
    assertions += checkCatalogParserBoundaries()
    assertions += checkCliNumberBoundaries()
    timingAndBoundedAttachments()
}

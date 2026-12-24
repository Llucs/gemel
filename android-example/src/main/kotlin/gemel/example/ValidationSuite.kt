package gemel.example

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import gemel.Attachment
import gemel.EmbeddedOpenAiServer
import gemel.EmptyPrompt
import gemel.GeminiGuest
import gemel.GenerationOptions
import gemel.InvalidModel
import gemel.OpenAiAdapter
import gemel.OpenAiPolicy
import gemel.TemporarilyBlocked
import gemel.ToolAdapter
import gemel.UsageLimitExceeded
import gemel.parseRichContent
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_CREATED
import java.net.HttpURLConnection.HTTP_ENTITY_TOO_LARGE
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_NO_CONTENT
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.net.UnknownHostException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val VALIDATION_GUEST_TIMEOUT_SECONDS = 50L
private const val MAX_VALIDATION_ERROR_CHARS = 180
private const val MAX_VALIDATION_CAUSE_DEPTH = 8
private const val LOOPBACK_CONNECT_TIMEOUT_MS = 5000
private const val LOOPBACK_READ_TIMEOUT_MS = 55_000
private const val LOOPBACK_TEST_BODY_LIMIT = 4096
private const val PDF_FIXTURE_WIDTH = 320
private const val PDF_FIXTURE_HEIGHT = 180
private const val PDF_FIXTURE_LABEL_X = 24f
private const val PDF_FIXTURE_LABEL_Y = 75f
private const val PDF_FIXTURE_LABEL_SIZE = 18f
private const val OFFICE_FIXTURE_FORMATS = 3
private const val CATALOG_DEPENDENT_CASES = 15
private const val DIRECT_REPLY_CODE = 39971
private const val TEMPORARY_MODE_REPLY_CODE = 5179
private const val TURN_METADATA_FIELDS = 3
private const val CHAT_HISTORY_CODE = 8172
private const val TXT_MARKER = 93742
private const val PNG_FIXTURE_EDGE = 48
private const val PNG_LOSSLESS_QUALITY = 100
private const val PDF_MARKER = 19463
private const val ZIP_TEXT_MARKER = 64592
private const val DOCX_MARKER = 49136
private const val XLSX_MARKER = 82751
private const val PPTX_MARKER = 36289
private const val SSE_REPLY_CODE = 8417
private const val FUNCTION_ARG_FIRST = 7
private const val FUNCTION_ARG_SECOND = 5
private const val FUNCTION_RESULT = FUNCTION_ARG_FIRST + FUNCTION_ARG_SECOND
private const val JSON_OBJECT_MARKER = 62549
private const val HTTP_CONVERSATION_CODE = 15391
private const val HTTP_TOO_MANY_REQUESTS = 429

internal class ValidationSuite(
    private val asset: (String) -> ByteArray,
    private val emit: (String) -> Unit,
    private val step: (String, Boolean) -> Unit = { _, _ -> },
) {
    private val cancelled = AtomicBoolean()
    private val localHttp = AtomicReference<HttpURLConnection?>()

    fun signalCancel() {
        cancelled.set(true)
        guest.cancelRequests()
    }

    fun disconnectCancelledHttp() {
        localHttp.get()?.disconnect()
    }

    private fun checkRunning() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    private val guest = GeminiGuest(Duration.ofSeconds(VALIDATION_GUEST_TIMEOUT_SECONDS), "pt-BR", diagnostics = true)
    private val gson = Gson()
    private val key = UUID.randomUUID().toString()
    private val auth = mapOf("Authorization" to "Bearer $key")
    private var stopReason: String? = null
    private val stopLive: Boolean
        get() = stopReason != null

    private var server: EmbeddedOpenAiServer? = null
    private var confirmedLoopPort: Int? = null
    private var passed = 0
    private var failed = 0
    private var skipped = 0
    private var blocked = 0

    private class Restricted(message: String) : RuntimeException(message)

    private fun expect(condition: Boolean, message: String) {
        check(condition) { message }
    }

    private fun checkCase(name: String, live: Boolean = false, run: () -> String) {
        checkRunning()
        if (live && stopLive) {
            skipped++
            emit("SKIPPED | $name | after ${stopReason.orEmpty()}")
            return
        }
        step(name, live)
        emit("START | $name")
        val start = System.nanoTime()
        try {
            val detail = run()
            checkRunning()
            val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            passed++
            emit("PASSED | $name | $detail | ${ms} ms")
        } catch (e: InterruptedException) {
            throw e
        } catch (e: TemporarilyBlocked) {
            checkServiceRefusal(name, live, e)
        } catch (e: UsageLimitExceeded) {
            checkServiceRefusal(name, live, e)
        } catch (e: Restricted) {
            checkServiceRefusal(name, live, e)
        } catch (e: Exception) {
            reportCaseFailure(name, live, e)
        } catch (e: LinkageError) {
            reportCaseFailure(name, live, e)
        }
    }

    private fun checkServiceRefusal(name: String, live: Boolean, failure: RuntimeException) {
        if (live) {
            checkRunning()
            stopReason = "service refusal or request limit"
            blocked++
            emit("SERVICE REFUSED | $name | ${failure.message ?: failure.javaClass.simpleName}")
        } else {
            reportCaseFailure(name, live, failure)
        }
    }

    private fun reportCaseFailure(name: String, live: Boolean, failure: Throwable) {
        checkRunning()
        failed++
        val message = failure.message.orEmpty().take(MAX_VALIDATION_ERROR_CHARS)
        emit("FAILED | $name | ${failure.javaClass.simpleName}: $message")
        if (live) reportNetworkFailure(failure)
    }

    private fun reportNetworkFailure(failure: Throwable) {
        val transport = guest.lastDiagnostic?.takeIf { it["operation"] == "network" }
        if (transport != null) {
            emit(
                "NETWORK | stage=${transport["stage"]}; host=${transport["host"]}; " +
                    "type=${transport["failure"] ?: transport["status"]}")
        }
        val dnsFailure =
            generateSequence(failure) { it.cause }.take(MAX_VALIDATION_CAUSE_DEPTH).any { it is UnknownHostException }
        if (dnsFailure) {
            stopReason = "DNS failure in the previous request"
            emit("ANDROID DNS | DNS lookup failed; no new lookup was made.")
        }
    }

    private data class Reply(val code: Int, val body: String, val contentType: String?)

    private fun probeLoopSocket(port: Int): Boolean =
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), LOOPBACK_CONNECT_TIMEOUT_MS)
            socket.soTimeout = LOOPBACK_CONNECT_TIMEOUT_MS
            socket.getOutputStream().apply {
                write(
                    "GET /healthz HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII))
                flush()
            }
            socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty().startsWith("HTTP/1.1 200")
        }

    private fun withConfirmedLoopPort(name: String, run: (Int) -> String) {
        val port = confirmedLoopPort
        if (port == null) {
            skipped++
            emit("SKIPPED | $name | the local test did not confirm the HTTP listener.")
            return
        }
        checkCase(name, live = true) { run(port) }
    }

    private fun loop(
        port: Int,
        path: String,
        method: String = "GET",
        body: String? = null,
        sendKey: Boolean = true
    ): Reply {
        checkRunning()
        val c = URL("http://127.0.0.1:$port$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        localHttp.set(c)
        try {
            checkRunning()
            c.instanceFollowRedirects = false
            c.connectTimeout = LOOPBACK_CONNECT_TIMEOUT_MS
            c.readTimeout = LOOPBACK_READ_TIMEOUT_MS
            c.requestMethod = method
            if (sendKey) c.setRequestProperty("Authorization", auth.getValue("Authorization"))
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            val stream = if (status < HTTP_BAD_REQUEST) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return Reply(status, text, c.contentType)
        } finally {
            localHttp.compareAndSet(c, null)
            c.disconnect()
        }
    }

    private fun requireSuccess(reply: Reply) {
        if (reply.code in setOf(HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS))
            throw Restricted("HTTP ${reply.code}")
        expect(reply.code == HTTP_OK, "HTTP ${reply.code}, expected 200")
    }

    private fun codeIn(text: String, code: Int) = Regex("\\b$code\\b").containsMatchIn(text)

    private fun zipFixture(path: String, contents: String): ByteArray =
        ByteArrayOutputStream()
            .apply {
                ZipOutputStream(this).use { archive ->
                    archive.putNextEntry(ZipEntry(path))
                    archive.write(contents.toByteArray())
                    archive.closeEntry()
                }
            }
            .toByteArray()

    private fun pdfFixture(contents: String): ByteArray {
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(PDF_FIXTURE_WIDTH, PDF_FIXTURE_HEIGHT, 1).create())
            try {
                page.canvas.drawText(
                    contents,
                    PDF_FIXTURE_LABEL_X,
                    PDF_FIXTURE_LABEL_Y,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = PDF_FIXTURE_LABEL_SIZE
                        color = Color.BLACK
                    })
            } finally {
                doc.finishPage(page)
            }
            return ByteArrayOutputStream().use { bytes ->
                doc.writeTo(bytes)
                bytes.toByteArray()
            }
        } finally {
            doc.close()
        }
    }

    private fun officeFixtures() =
        listOf("document.docx", "sheet.xlsx", "slides.pptx").map { Attachment.of(it, asset(it)) }

    private fun extraImages() = listOf("image-4.gif", "image-5.webp").map { Attachment.image(asset(it), it) }

    private fun textRequest(text: String, stream: Boolean) =
        gson.toJson(
            mapOf(
                "model" to "auto",
                "stream" to stream,
                "messages" to listOf(mapOf("role" to "user", "content" to text))))

    fun run(live: Boolean) {
        try {
            runChecks(live)
        } finally {
            server?.close()
        }
    }

    private fun runChecks(live: Boolean) {
        emit("LOCAL | Exercises the AAR on this device without contacting Gemini Web.")
        checkLocalData()
        checkLocalListener()
        if (live) runLive() else emit("LIVE | Not requested for this run.")
        emit("SUMMARY | $passed passed; $failed failed; $blocked refused by the service; $skipped skipped.")
    }

    private fun checkLocalData() {
        checkCase("Input errors") {
            expect(
                runCatching { guest.ask("  ", "auto") }.exceptionOrNull() is EmptyPrompt,
                "empty prompt was not rejected")
            expect(
                runCatching { guest.resolveModel("invalid@think=high") }.exceptionOrNull() is InvalidModel,
                "invalid model was not rejected")
            expect(
                runCatching { Attachment.of("a.txt", byteArrayOf(0xC3.toByte())) }.isFailure,
                "invalid UTF-8 was not rejected")
            "rejected empty prompt, invalid model, and invalid UTF-8"
        }
        checkCase("Attachments and ZIP") {
            val member = Attachment.of("test.zip", zipFixture("test/city.txt", "Natal")).expandZip().single()
            expect(
                member.filename == "test__city.txt" && member.bytes().toString(Charsets.UTF_8) == "Natal",
                "ZIP output did not match")
            expect(
                runCatching { Attachment.of("test.zip", zipFixture("../city.txt", "Natal")).expandZip() }.isFailure,
                "unexpectedly accepted archive path")
            member.bytes()[0] = 0
            expect(member.bytes().toString(Charsets.UTF_8) == "Natal", "changing the copy modified the attachment")
            "extracted contents, rejected path, and checked byte copies"
        }
        checkCase("PDF, Office, GIF, and WebP metadata") {
            val pdf = Attachment.of("validation.pdf", pdfFixture("Marker: 19463"))
            expect(
                pdf.mimeType == "application/pdf" && pdf.attachmentType == "document", "incorrect PDF classification")
            val office = officeFixtures()
            expect(
                office.all { it.attachmentType == "document" } &&
                    office.map { it.mimeType }.toSet().size == OFFICE_FIXTURE_FORMATS,
                "Office formats not classified")
            expect(
                extraImages().map { it.mimeType } == listOf("image/gif", "image/webp"), "GIF or WebP not recognized")
            "validated an on-device PDF, three Office formats, GIF, and WebP"
        }
        checkCase("Artifacts and function validation") {
            val decoded = parseRichContent("<FollowUp label=\"test\" query=\"continue\"/>")
            expect(
                decoded.artifacts.single()["type"] == "follow_up" && decoded.issues.isEmpty(),
                "artifact not recognized")
            val tools = ToolAdapter.definitions(JsonParser.parseString(TOOL))
            val proposal =
                ToolAdapter.fromObject(
                    JsonParser.parseString("""{"name":"somar","arguments":{"a":7,"b":5}}"""), tools)
            expect(proposal.function.name == "somar", "valid proposal not recognized")
            expect(
                runCatching {
                        ToolAdapter.fromObject(
                            JsonParser.parseString("""{"name":"somar","arguments":{"a":"sete","b":5}}"""), tools)
                    }
                    .isFailure,
                "invalid argument accepted")
            "recognized artifact, accepted valid proposal, and rejected invalid argument"
        }
    }

    private fun checkLocalListener() {
        checkCase("In-process adapter") {
            val adapter = OpenAiAdapter(guest, policy = OpenAiPolicy(apiKeys = listOf(key)))
            expect(adapter.request("GET", "/healthz").text() == "{\"status\":\"ok\"}", "unexpected health response")
            expect(
                adapter.request("GET", "/v1/models").status == HTTP_UNAUTHORIZED, "authentication was not enforced")
            expect(
                adapter.request("POST", "/v1/chat/completions", "{".toByteArray(), auth).status == HTTP_BAD_REQUEST,
                "invalid JSON was not rejected")
            "health, authentication, and invalid JSON"
        }
        var listenPort: Int? = null
        checkCase("Local raw TCP listener") {
            val policy = OpenAiPolicy(apiKeys = listOf(key), maxBodyBytes = LOOPBACK_TEST_BODY_LIMIT)
            val listener = EmbeddedOpenAiServer(policy, guest).start()
            server = listener
            listenPort = listener.port
            expect(probeLoopSocket(listener.port), "the TCP socket opened, but /healthz did not return HTTP 200")
            "actual 127.0.0.1 socket served /healthz without the Android HTTP client"
        }
        checkCase("Android HTTP client against the same local listener") {
            val port = checkNotNull(listenPort) { "the server did not report a test port" }
            val health = loop(port, "/healthz", sendKey = false)
            expect(
                health.code == HTTP_OK && health.body == "{\"status\":\"ok\"}", "unexpected loopback health response")
            expect(
                loop(port, "/v1/models", sendKey = false).code == HTTP_UNAUTHORIZED,
                "socket did not enforce authentication")
            expect(
                loop(port, "/v1/chat/completions", "POST", "{").code == HTTP_BAD_REQUEST,
                "socket did not reject invalid JSON")
            expect(
                loop(port, "/v1/chat/completions", "POST", "!".repeat(LOOPBACK_TEST_BODY_LIMIT + 1)).code ==
                    HTTP_ENTITY_TOO_LARGE,
                "request body cap was not enforced")
            confirmedLoopPort = port
            "HTTP 200/401/400/413; this listener stays open for live checks"
        }
    }

    private fun runLive() {
        emit(
            "LIVE | Gemini Web guest requests over HTTPS with synthetic data. No credentials or retries after " +
                "refusals.")
        var catalogOK = false
        checkCase("Guest catalog and auto model", live = true) {
            guest.init()
            val catalog = guest.listModels()
            expect(catalog.any { it.id == "auto" }, "the current catalog does not offer auto")
            expect(guest.resolveModel("auto").id == "auto", "could not resolve auto")
            catalogOK = true
            "live catalog: ${catalog.size} model(s); auto resolved"
        }
        if (!catalogOK && !stopLive) {
            skipped += CATALOG_DEPENDENT_CASES
            emit("NOT RUN | 15 live checks require the catalog and auto model.")
            return
        }
        checkLiveChat()
        checkLiveImagesAndDocuments()
        checkLiveOfficeAndImageFormats()
        checkLiveListenerStream()
        checkLiveTool()
        checkLiveJsonMode()
        checkLiveConversationLifecycle()
    }

    private fun checkLiveChat() {
        checkCase("Direct client chat", live = true) {
            val result = guest.ask("Reply only with the code 39971.", "auto")
            expect(codeIn(result.text, DIRECT_REPLY_CODE), "the chat request did not return 39971")
            "live response returned synthetic code 39971"
        }
        checkCase("Direct client in temporary mode", live = true) {
            val out = guest.generate("Reply only with the code 5179.", GenerationOptions(temporary = true))
            expect(codeIn(out.text, TEMPORARY_MODE_REPLY_CODE) && out.selected != null, "expected response not found")
            "candidate returned 5179 after requesting temporary mode"
        }
        checkCase("Streaming and history", live = true) {
            val chat = guest.newChat("auto")
            val deltas = mutableListOf<String>()
            val out = chat.generate("Remember the code 8172. Reply only with OK.", onDelta = { deltas.add(it) })
            expect(deltas.any { it.isNotBlank() } && out.text.isNotBlank(), "no text delta was received")
            expect(
                chat.metadata.size == TURN_METADATA_FIELDS && chat.turn.cid.isNotEmpty() && chat.turn.index == 1,
                "first-turn IDs were not recorded")
            val firstId = chat.turn.cid
            expect(chat.chooseCandidate(0).rcid == out.candidates.first().rcid, "candidate ID did not match")
            val next = chat.generate("Which code did I ask you to remember? Reply only with the code.")
            expect(
                codeIn(next.text, CHAT_HISTORY_CODE) && next.cid == firstId && chat.turn.index == 2,
                "the second turn did not recover 8172 in the same conversation")
            chat.reset()
            expect(chat.turn.cid.isEmpty() && chat.lastOutput == null, "reset did not clear the session")
            "${deltas.size} delta(s), code 8172 recovered, candidate selected, and session cleared"
        }
    }

    private fun checkLiveImagesAndDocuments() {
        checkCase("Uploaded TXT reading", live = true) {
            val doc = Attachment.of("validacao.txt", "Marker: 93742".toByteArray())
            val result =
                guest.ask("Read the attached file and reply only with the number it contains.", "auto", listOf(doc))
            expect(codeIn(result.text, TXT_MARKER), "the response did not include the code from the TXT file")
            "recovered 93742 from the synthetic TXT file"
        }
        checkCase("Uploaded PNG reading", live = true) {
            val bitmap = Bitmap.createBitmap(PNG_FIXTURE_EDGE, PNG_FIXTURE_EDGE, Bitmap.Config.ARGB_8888)
            val bytes =
                try {
                    bitmap.eraseColor(Color.GREEN)
                    ByteArrayOutputStream().use { out ->
                        expect(
                            bitmap.compress(Bitmap.CompressFormat.PNG, PNG_LOSSLESS_QUALITY, out),
                            "PNG creation failed")
                        out.toByteArray()
                    }
                } finally {
                    bitmap.recycle()
                }
            val image = Attachment.of("figura.png", bytes)
            val result =
                guest.ask("What color is the attached square? Reply with one Portuguese word.", "auto", listOf(image))
            expect(
                Regex("\\b(verde|green)\\b", RegexOption.IGNORE_CASE).containsMatchIn(result.text),
                "the response did not identify green")
            "recognized green in the synthetic image"
        }
        checkCase("Uploaded PDF and ZIP reading", live = true) {
            val pdf = Attachment.of("marca.pdf", pdfFixture("PDF marker: 19463"))
            val zip = Attachment.of("pacote.zip", zipFixture("documentos/marca.txt", "TXT marker: 64592"))
            val result =
                guest.ask(
                    "Find the markers in the attached PDF and TXT files. Reply with both numbers.",
                    "auto",
                    listOf(pdf, zip))
            expect(
                codeIn(result.text, PDF_MARKER) && codeIn(result.text, ZIP_TEXT_MARKER),
                "the response did not include both PDF and ZIP markers")
            "uploaded the PDF and ZIP member and recovered both markers"
        }
    }

    private fun checkLiveOfficeAndImageFormats() {
        listOf(
                Triple("DOCX", "document.docx", DOCX_MARKER),
                Triple("XLSX", "sheet.xlsx", XLSX_MARKER),
                Triple("PPTX", "slides.pptx", PPTX_MARKER))
            .forEach { (label, file, code) ->
                checkCase("Uploaded $label reading", live = true) {
                    val attachment = Attachment.of(file, asset(file))
                    val result =
                        guest.ask(
                            "Read the number in the attached file. Reply only with that number.",
                            "auto",
                            listOf(attachment))
                    expect(codeIn(result.text, code), "the response did not include the $label marker")
                    "recovered marker from $label"
                }
            }
        checkCase("Uploaded GIF and WebP reading", live = true) {
            val result =
                guest.ask(
                    "Identify the colors of image-4.gif and image-5.webp. " +
                        "Reply in the form: image-4 = color; image-5 = color.",
                    "auto",
                    extraImages())
            val red =
                Regex("(?:image-4(?:\\.gif)?|4)\\W{0,16}(?:vermelh[oa]|red)\\b", RegexOption.IGNORE_CASE)
                    .containsMatchIn(result.text)
            val blue =
                Regex("(?:image-5(?:\\.webp)?|5)\\W{0,16}(?:azul|blue)\\b", RegexOption.IGNORE_CASE)
                    .containsMatchIn(result.text)
            expect(red && blue, "missing colors: red GIF=$red, blue WebP=$blue")
            "identified the red GIF and blue WebP"
        }
    }

    private fun checkLiveListenerStream() {
        checkCase("Loopback status before SSE") {
            val port = checkNotNull(confirmedLoopPort) { "the initial local HTTP client check did not pass" }
            var confirmed = false
            try {
                expect(probeLoopSocket(port), "the socket stopped responding after the first requests")
                expect(
                    loop(port, "/healthz", sendKey = false).code == HTTP_OK,
                    "the HTTP client could no longer reach the socket")
                confirmed = true
            } finally {
                if (!confirmed) confirmedLoopPort = null
            }
            "raw TCP and local HTTP still work on the same port"
        }
        withConfirmedLoopPort("Loopback HTTP/SSE with live Gemini") { port ->
            val result =
                loop(port, "/v1/chat/completions", "POST", textRequest("Reply only with the code 8417.", true))
            requireSuccess(result)
            val frames =
                result.body
                    .lineSequence()
                    .filter { it.startsWith("data: ") }
                    .map { it.removePrefix("data: ") }
                    .toList()
            val data = frames.filter { it != "[DONE]" }.map { JsonParser.parseString(it).asJsonObject }
            val error = data.firstOrNull { it.has("error") }?.getAsJsonObject("error")
            if (error?.get("type")?.asString in setOf("permission_error", "rate_limit_error"))
                throw Restricted(error?.get("type")?.asString.orEmpty())
            expect(error == null, "SSE returned an upstream error")
            expect(
                result.contentType?.startsWith("text/event-stream") == true && frames.lastOrNull() == "[DONE]",
                "SSE lacked the media type or terminator")
            val merged =
                data
                    .mapNotNull {
                        it.getAsJsonArray("choices")
                            ?.firstOrNull()
                            ?.asJsonObject
                            ?.getAsJsonObject("delta")
                            ?.get("content")
                            ?.asString
                    }
                    .joinToString("")
            expect(codeIn(merged, SSE_REPLY_CODE), "the merged deltas did not include 8417")
            "actual HTTP response included 8417 and the [DONE] terminator"
        }
    }

    private fun checkLiveTool() {
        withConfirmedLoopPort("Function proposal and result round trip") { port ->
            val path = "/v1/chat/completions"
            val user = "Use the somar function to add 7 and 5. After the tool returns, reply only with the value."
            val tools = JsonParser.parseString(TOOL)
            val base = listOf(mapOf("role" to "user", "content" to user))
            val proposal =
                loop(
                    port,
                    path,
                    "POST",
                    gson.toJson(
                        mapOf("model" to "auto", "messages" to base, "tools" to tools, "tool_choice" to "required")))
            requireSuccess(proposal)
            val message =
                JsonParser.parseString(proposal.body)
                    .asJsonObject
                    .getAsJsonArray("choices")[0]
                    .asJsonObject
                    .getAsJsonObject("message")
            val calls = message.getAsJsonArray("tool_calls")
            val call = calls.single().asJsonObject
            val fn = call.getAsJsonObject("function")
            expect(fn.get("name").asString == "somar", "unexpected function proposal")
            val args = JsonParser.parseString(fn.get("arguments").asString).asJsonObject
            val a = args.get("a").asInt
            val b = args.get("b").asInt
            expect(
                listOf(a, b).sorted() == listOf(FUNCTION_ARG_SECOND, FUNCTION_ARG_FIRST),
                "proposed arguments did not match the request")
            val sum = Math.addExact(a, b)
            val history =
                base +
                    mapOf("role" to "assistant", "content" to "", "tool_calls" to calls) +
                    mapOf("role" to "tool", "tool_call_id" to call.get("id").asString, "content" to sum.toString())
            val result = loop(port, path, "POST", gson.toJson(mapOf("model" to "auto", "messages" to history)))
            requireSuccess(result)
            val text =
                JsonParser.parseString(result.body)
                    .asJsonObject
                    .getAsJsonArray("choices")[0]
                    .asJsonObject
                    .getAsJsonObject("message")
                    .get("content")
                    .asString
            expect(codeIn(text, FUNCTION_RESULT), "12 was absent from the final response")
            "Gemini proposed the call, the app calculated 12, and Gemini returned a response"
        }
    }

    private fun checkLiveJsonMode() {
        checkCase("Live JSON mode through the in-process adapter", live = true) {
            val adapter = OpenAiAdapter(guest, policy = OpenAiPolicy(apiKeys = listOf(key)))
            val input =
                gson.toJson(
                    mapOf(
                        "model" to "auto",
                        "messages" to
                            listOf(
                                mapOf(
                                    "role" to "user",
                                    "content" to
                                        "Reply with a JSON object with the single key marcador set to 62549.")),
                        "response_format" to mapOf("type" to "json_object")))
            val result = adapter.request("POST", "/v1/chat/completions", input.toByteArray(), auth)
            requireSuccess(Reply(result.status, result.text(), null))
            val text =
                JsonParser.parseString(result.text())
                    .asJsonObject
                    .getAsJsonArray("choices")[0]
                    .asJsonObject
                    .getAsJsonObject("message")
                    .get("content")
                    .asString
            val obj = JsonParser.parseString(text).asJsonObject
            expect(obj.get("marcador")?.asInt == JSON_OBJECT_MARKER, "the expected marcador key or value was missing")
            "JSON object with marcador 62549"
        }
    }

    private fun checkLiveConversationLifecycle() {
        withConfirmedLoopPort("HTTP conversation lifecycle") { port ->
            val created = loop(port, "/v1/conversations", "POST", """{"model":"auto","temporary":true}""")
            if (created.code in setOf(HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS))
                throw Restricted("HTTP ${created.code}")
            expect(created.code == HTTP_CREATED, "HTTP ${created.code}, expected 201")
            val id = JsonParser.parseString(created.body).asJsonObject.get("id").asString
            expect(Regex("[A-Za-z0-9_-]+").matches(id), "invalid conversation ID")
            val path = "/v1/conversations/$id"
            requireSuccess(loop(port, path))
            val sent = loop(port, "$path/messages", "POST", """{"content":"Reply only with the code 15391."}""")
            requireSuccess(sent)
            val message = JsonParser.parseString(sent.body).asJsonObject
            expect(
                message.get("conversation_id").asString == id &&
                    codeIn(message.get("content").asString, HTTP_CONVERSATION_CODE),
                "the message did not return 15391 in the expected conversation")
            val state = loop(port, path)
            requireSuccess(state)
            expect(
                JsonParser.parseString(state.body).asJsonObject.get("turns").asInt == 1,
                "the server did not record the turn")
            expect(loop(port, path, "DELETE").code == HTTP_NO_CONTENT, "deletion did not return 204")
            expect(loop(port, path).code == HTTP_NOT_FOUND, "conversation still available after deletion")
            "created the conversation, sent a message, verified the first turn, and deleted the conversation"
        }
    }

    companion object {
        private const val TOOL =
            """[{"type":"function","function":{"name":"somar",""" +
                """"description":"Add two integers and return the result.",""" +
                """"parameters":{"type":"object","properties":{"a":{"type":"integer"},"b":{"type":"integer"}},""" +
                """"required":["a","b"],"additionalProperties":false}}}]"""
    }
}

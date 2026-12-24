package gemel.example

import android.graphics.Bitmap
import android.graphics.Color
import gemel.Attachment
import gemel.GeminiGuest
import gemel.GenerationOptions
import gemel.OpenAiAdapter
import gemel.OpenAiPolicy
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection.HTTP_CREATED
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_NO_CONTENT
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED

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

internal class ValidationLiveChecks(
    private val guest: GeminiGuest,
    private val report: ValidationReport,
    private val loopback: ValidationLoopback,
    private val fixtures: ValidationFixtures,
) {
    private val gson = Gson()

    fun run() {
        report.emit(
            "LIVE | Gemini Web guest requests over HTTPS with synthetic data. No credentials or retries after " +
                "refusals.")
        var catalogOK = false
        report.checkCase("Guest catalog and auto model", live = true) {
            guest.init()
            val catalog = guest.listModels()
            expectValidation(catalog.any { it.id == "auto" }, "the current catalog does not offer auto")
            expectValidation(guest.resolveModel("auto").id == "auto", "could not resolve auto")
            catalogOK = true
            "live catalog: ${catalog.size} model(s); auto resolved"
        }
        if (!catalogOK && !report.stopLive) {
            report.skip(CATALOG_DEPENDENT_CASES, "NOT RUN | 15 live checks require the catalog and auto model.")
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
        report.checkCase("Direct client chat", live = true) {
            val result = guest.ask("Reply only with the code 39971.", "auto")
            expectValidation(validationCodeIn(result.text, DIRECT_REPLY_CODE), "the chat request did not return 39971")
            "live response returned synthetic code 39971"
        }
        report.checkCase("Direct client in temporary mode", live = true) {
            val out = guest.generate("Reply only with the code 5179.", GenerationOptions(temporary = true))
            expectValidation(
                validationCodeIn(out.text, TEMPORARY_MODE_REPLY_CODE) && out.selected != null,
                "expected response not found")
            "candidate returned 5179 after requesting temporary mode"
        }
        report.checkCase("Streaming and history", live = true) {
            val chat = guest.newChat("auto")
            val deltas = mutableListOf<String>()
            val out = chat.generate("Remember the code 8172. Reply only with OK.", onDelta = { deltas.add(it) })
            expectValidation(deltas.any { it.isNotBlank() } && out.text.isNotBlank(), "no text delta was received")
            expectValidation(
                chat.metadata.size == TURN_METADATA_FIELDS && chat.turn.cid.isNotEmpty() && chat.turn.index == 1,
                "first-turn IDs were not recorded")
            val firstId = chat.turn.cid
            expectValidation(chat.chooseCandidate(0).rcid == out.candidates.first().rcid, "candidate ID did not match")
            val next = chat.generate("Which code did I ask you to remember? Reply only with the code.")
            expectValidation(
                validationCodeIn(next.text, CHAT_HISTORY_CODE) && next.cid == firstId && chat.turn.index == 2,
                "the second turn did not recover 8172 in the same conversation")
            chat.reset()
            expectValidation(chat.turn.cid.isEmpty() && chat.lastOutput == null, "reset did not clear the session")
            "${deltas.size} delta(s), code 8172 recovered, candidate selected, and session cleared"
        }
    }

    private fun checkLiveImagesAndDocuments() {
        report.checkCase("Uploaded TXT reading", live = true) {
            val doc = Attachment.of("validacao.txt", "Marker: 93742".toByteArray())
            val result =
                guest.ask("Read the attached file and reply only with the number it contains.", "auto", listOf(doc))
            expectValidation(
                validationCodeIn(result.text, TXT_MARKER), "the response did not include the code from the TXT file")
            "recovered 93742 from the synthetic TXT file"
        }
        report.checkCase("Uploaded PNG reading", live = true) {
            val bitmap = Bitmap.createBitmap(PNG_FIXTURE_EDGE, PNG_FIXTURE_EDGE, Bitmap.Config.ARGB_8888)
            val bytes =
                try {
                    bitmap.eraseColor(Color.GREEN)
                    ByteArrayOutputStream().use { out ->
                        expectValidation(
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
            expectValidation(
                Regex("\\b(verde|green)\\b", RegexOption.IGNORE_CASE).containsMatchIn(result.text),
                "the response did not identify green")
            "recognized green in the synthetic image"
        }
        report.checkCase("Uploaded PDF and ZIP reading", live = true) {
            val pdf = Attachment.of("marca.pdf", fixtures.pdfFixture("PDF marker: 19463"))
            val zip = Attachment.of("pacote.zip", fixtures.zipFixture("documentos/marca.txt", "TXT marker: 64592"))
            val result =
                guest.ask(
                    "Find the markers in the attached PDF and TXT files. Reply with both numbers.",
                    "auto",
                    listOf(pdf, zip))
            expectValidation(
                validationCodeIn(result.text, PDF_MARKER) && validationCodeIn(result.text, ZIP_TEXT_MARKER),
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
                report.checkCase("Uploaded $label reading", live = true) {
                    val attachment = Attachment.of(file, fixtures.asset(file))
                    val result =
                        guest.ask(
                            "Read the number in the attached file. Reply only with that number.",
                            "auto",
                            listOf(attachment))
                    expectValidation(
                        validationCodeIn(result.text, code), "the response did not include the $label marker")
                    "recovered marker from $label"
                }
            }
        report.checkCase("Uploaded GIF and WebP reading", live = true) {
            val result =
                guest.ask(
                    "Identify the colors of image-4.gif and image-5.webp. " +
                        "Reply in the form: image-4 = color; image-5 = color.",
                    "auto",
                    fixtures.extraImages())
            val red =
                Regex("(?:image-4(?:\\.gif)?|4)\\W{0,16}(?:vermelh[oa]|red)\\b", RegexOption.IGNORE_CASE)
                    .containsMatchIn(result.text)
            val blue =
                Regex("(?:image-5(?:\\.webp)?|5)\\W{0,16}(?:azul|blue)\\b", RegexOption.IGNORE_CASE)
                    .containsMatchIn(result.text)
            expectValidation(red && blue, "missing colors: red GIF=$red, blue WebP=$blue")
            "identified the red GIF and blue WebP"
        }
    }

    private fun checkLiveListenerStream() {
        report.checkCase("Loopback status before SSE") {
            val port = checkNotNull(loopback.confirmedPort) { "the initial local HTTP client check did not pass" }
            var confirmed = false
            try {
                expectValidation(loopback.probe(port), "the socket stopped responding after the first requests")
                expectValidation(
                    loopback.request(port, "/healthz", sendKey = false).code == HTTP_OK,
                    "the HTTP client could no longer reach the socket")
                confirmed = true
            } finally {
                if (!confirmed) loopback.confirmedPort = null
            }
            "raw TCP and local HTTP still work on the same port"
        }
        withConfirmedLoopPort("Loopback HTTP/SSE with live Gemini") { port ->
            val result =
                loopback.request(
                    port, "/v1/chat/completions", "POST", textRequest(gson, "Reply only with the code 8417.", true))
            requireValidationSuccess(result)
            val frames =
                result.body
                    .lineSequence()
                    .filter { it.startsWith("data: ") }
                    .map { it.removePrefix("data: ") }
                    .toList()
            val data = frames.filter { it != "[DONE]" }.map { JsonParser.parseString(it).asJsonObject }
            val error = data.firstOrNull { it.has("error") }?.getAsJsonObject("error")
            if (error?.get("type")?.asString in setOf("permission_error", "rate_limit_error"))
                throw ValidationRestricted(error?.get("type")?.asString.orEmpty())
            expectValidation(error == null, "SSE returned an upstream error")
            expectValidation(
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
            expectValidation(validationCodeIn(merged, SSE_REPLY_CODE), "the merged deltas did not include 8417")
            "actual HTTP response included 8417 and the [DONE] terminator"
        }
    }

    private fun checkLiveTool() {
        withConfirmedLoopPort("Function proposal and result round trip") { port ->
            val path = "/v1/chat/completions"
            val user = "Use the somar function to add 7 and 5. After the tool returns, reply only with the value."
            val tools = JsonParser.parseString(VALIDATION_TOOL)
            val base = listOf(mapOf("role" to "user", "content" to user))
            val proposal =
                loopback.request(
                    port,
                    path,
                    "POST",
                    gson.toJson(
                        mapOf("model" to "auto", "messages" to base, "tools" to tools, "tool_choice" to "required")))
            requireValidationSuccess(proposal)
            val message =
                JsonParser.parseString(proposal.body)
                    .asJsonObject
                    .getAsJsonArray("choices")[0]
                    .asJsonObject
                    .getAsJsonObject("message")
            val calls = message.getAsJsonArray("tool_calls")
            val call = calls.single().asJsonObject
            val fn = call.getAsJsonObject("function")
            expectValidation(fn.get("name").asString == "somar", "unexpected function proposal")
            val args = JsonParser.parseString(fn.get("arguments").asString).asJsonObject
            val a = args.get("a").asInt
            val b = args.get("b").asInt
            expectValidation(
                listOf(a, b).sorted() == listOf(FUNCTION_ARG_SECOND, FUNCTION_ARG_FIRST),
                "proposed arguments did not match the request")
            val sum = Math.addExact(a, b)
            val history =
                base +
                    mapOf("role" to "assistant", "content" to "", "tool_calls" to calls) +
                    mapOf("role" to "tool", "tool_call_id" to call.get("id").asString, "content" to sum.toString())
            val result =
                loopback.request(port, path, "POST", gson.toJson(mapOf("model" to "auto", "messages" to history)))
            requireValidationSuccess(result)
            val text =
                JsonParser.parseString(result.body)
                    .asJsonObject
                    .getAsJsonArray("choices")[0]
                    .asJsonObject
                    .getAsJsonObject("message")
                    .get("content")
                    .asString
            expectValidation(validationCodeIn(text, FUNCTION_RESULT), "12 was absent from the final response")
            "Gemini proposed the call, the app calculated 12, and Gemini returned a response"
        }
    }

    private fun checkLiveJsonMode() {
        report.checkCase("Live JSON mode through the in-process adapter", live = true) {
            val adapter = OpenAiAdapter(guest, policy = OpenAiPolicy(apiKeys = listOf(loopback.key)))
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
            val result = adapter.request("POST", "/v1/chat/completions", input.toByteArray(), loopback.auth)
            requireValidationSuccess(ValidationReply(result.status, result.text(), null))
            val text =
                JsonParser.parseString(result.text())
                    .asJsonObject
                    .getAsJsonArray("choices")[0]
                    .asJsonObject
                    .getAsJsonObject("message")
                    .get("content")
                    .asString
            val obj = JsonParser.parseString(text).asJsonObject
            expectValidation(
                obj.get("marcador")?.asInt == JSON_OBJECT_MARKER, "the expected marcador key or value was missing")
            "JSON object with marcador 62549"
        }
    }

    private fun checkLiveConversationLifecycle() {
        withConfirmedLoopPort("HTTP conversation lifecycle") { port ->
            val created = loopback.request(port, "/v1/conversations", "POST", """{"model":"auto","temporary":true}""")
            if (created.code in setOf(HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS))
                throw ValidationRestricted("HTTP ${created.code}")
            expectValidation(created.code == HTTP_CREATED, "HTTP ${created.code}, expected 201")
            val id = JsonParser.parseString(created.body).asJsonObject.get("id").asString
            expectValidation(Regex("[A-Za-z0-9_-]+").matches(id), "invalid conversation ID")
            val path = "/v1/conversations/$id"
            requireValidationSuccess(loopback.request(port, path))
            val sent =
                loopback.request(port, "$path/messages", "POST", """{"content":"Reply only with the code 15391."}""")
            requireValidationSuccess(sent)
            val message = JsonParser.parseString(sent.body).asJsonObject
            expectValidation(
                message.get("conversation_id").asString == id &&
                    validationCodeIn(message.get("content").asString, HTTP_CONVERSATION_CODE),
                "the message did not return 15391 in the expected conversation")
            val state = loopback.request(port, path)
            requireValidationSuccess(state)
            expectValidation(
                JsonParser.parseString(state.body).asJsonObject.get("turns").asInt == 1,
                "the server did not record the turn")
            expectValidation(
                loopback.request(port, path, "DELETE").code == HTTP_NO_CONTENT, "deletion did not return 204")
            expectValidation(
                loopback.request(port, path).code == HTTP_NOT_FOUND, "conversation still available after deletion")
            "created the conversation, sent a message, verified the first turn, and deleted the conversation"
        }
    }

    private fun withConfirmedLoopPort(name: String, run: (Int) -> String) {
        val port = loopback.confirmedPort
        if (port == null) {
            report.skip(1, "SKIPPED | $name | the local test did not confirm the HTTP listener.")
            return
        }
        report.checkCase(name, live = true) { run(port) }
    }
}

private fun textRequest(gson: Gson, text: String, stream: Boolean) =
    gson.toJson(
        mapOf(
            "model" to "auto",
            "stream" to stream,
            "messages" to listOf(mapOf("role" to "user", "content" to text))))

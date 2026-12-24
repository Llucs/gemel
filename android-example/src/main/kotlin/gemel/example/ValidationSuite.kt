package gemel.example

import gemel.Attachment
import gemel.EmptyPrompt
import gemel.GeminiGuest
import gemel.InvalidModel
import gemel.OpenAiAdapter
import gemel.OpenAiPolicy
import gemel.ToolAdapter
import gemel.parseRichContent
import com.google.gson.JsonParser
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_ENTITY_TOO_LARGE
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

private const val VALIDATION_GUEST_TIMEOUT_SECONDS = 50L
private const val LOOPBACK_TEST_BODY_LIMIT = 4096
private const val OFFICE_FIXTURE_FORMATS = 3

internal class ValidationSuite(
    asset: (String) -> ByteArray,
    private val emit: (String) -> Unit,
    step: (String, Boolean) -> Unit = { _, _ -> },
) {
    private val cancelled = AtomicBoolean()
    private val guest = GeminiGuest(Duration.ofSeconds(VALIDATION_GUEST_TIMEOUT_SECONDS), "pt-BR", diagnostics = true)
    private val report = ValidationReport(guest, emit, step, ::checkRunning)
    private val loopback = ValidationLoopback(::checkRunning)
    private val fixtures = ValidationFixtures(asset)
    private val liveChecks = ValidationLiveChecks(guest, report, loopback, fixtures)

    fun signalCancel() {
        cancelled.set(true)
        guest.cancelRequests()
    }

    fun disconnectCancelledHttp() {
        loopback.disconnect()
    }

    private fun checkRunning() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    fun run(live: Boolean) {
        try {
            emit("LOCAL | Exercises the AAR on this device without contacting Gemini Web.")
            checkLocalData()
            checkLocalArtifactAndToolRules()
            checkLocalListener()
            if (live) liveChecks.run() else emit("LIVE | Not requested for this run.")
            report.summary()
        } finally {
            loopback.close()
        }
    }

    private fun checkLocalData() {
        report.checkCase("Input errors") {
            expectValidation(
                runCatching { guest.ask("  ", "auto") }.exceptionOrNull() is EmptyPrompt,
                "empty prompt was not rejected")
            expectValidation(
                runCatching { guest.resolveModel("invalid@think=high") }.exceptionOrNull() is InvalidModel,
                "invalid model was not rejected")
            expectValidation(
                runCatching { Attachment.of("a.txt", byteArrayOf(0xC3.toByte())) }.isFailure,
                "invalid UTF-8 was not rejected")
            "rejected empty prompt, invalid model, and invalid UTF-8"
        }
        report.checkCase("Attachments and ZIP") {
            val member = Attachment.of("test.zip", fixtures.zipFixture("test/city.txt", "Natal")).expandZip().single()
            expectValidation(
                member.filename == "test__city.txt" && member.bytes().toString(Charsets.UTF_8) == "Natal",
                "ZIP output did not match")
            expectValidation(
                runCatching { Attachment.of("test.zip", fixtures.zipFixture("../city.txt", "Natal")).expandZip() }
                    .isFailure,
                "unexpectedly accepted archive path")
            member.bytes()[0] = 0
            expectValidation(
                member.bytes().toString(Charsets.UTF_8) == "Natal", "changing the copy modified the attachment")
            "extracted contents, rejected path, and checked byte copies"
        }
        report.checkCase("PDF, Office, GIF, and WebP metadata") {
            val pdf = Attachment.of("validation.pdf", fixtures.pdfFixture("Marker: 19463"))
            expectValidation(
                pdf.mimeType == "application/pdf" && pdf.attachmentType == "document", "incorrect PDF classification")
            val office = fixtures.officeFixtures()
            expectValidation(
                office.all { it.attachmentType == "document" } &&
                    office.map { it.mimeType }.toSet().size == OFFICE_FIXTURE_FORMATS,
                "Office formats not classified")
            expectValidation(
                fixtures.extraImages().map { it.mimeType } == listOf("image/gif", "image/webp"),
                "GIF or WebP not recognized")
            "validated an on-device PDF, three Office formats, GIF, and WebP"
        }
    }

    private fun checkLocalArtifactAndToolRules() {
        report.checkCase("Artifacts and function validation") {
            val decoded = parseRichContent("<FollowUp label=\"test\" query=\"continue\"/>")
            expectValidation(
                decoded.artifacts.single()["type"] == "follow_up" && decoded.issues.isEmpty(),
                "artifact not recognized")
            val tools = ToolAdapter.definitions(JsonParser.parseString(VALIDATION_TOOL))
            val proposal =
                ToolAdapter.fromObject(
                    JsonParser.parseString("""{"name":"somar","arguments":{"a":7,"b":5}}"""), tools)
            expectValidation(proposal.function.name == "somar", "valid proposal not recognized")
            expectValidation(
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
        report.checkCase("In-process adapter") {
            val adapter = OpenAiAdapter(guest, policy = OpenAiPolicy(apiKeys = listOf(loopback.key)))
            expectValidation(
                adapter.request("GET", "/healthz").text() == "{\"status\":\"ok\"}", "unexpected health response")
            expectValidation(
                adapter.request("GET", "/v1/models").status == HTTP_UNAUTHORIZED, "authentication was not enforced")
            expectValidation(
                adapter.request("POST", "/v1/chat/completions", "{".toByteArray(), loopback.auth).status ==
                    HTTP_BAD_REQUEST,
                "invalid JSON was not rejected")
            "health, authentication, and invalid JSON"
        }
        var listenPort: Int? = null
        report.checkCase("Local raw TCP listener") {
            val policy = OpenAiPolicy(apiKeys = listOf(loopback.key), maxBodyBytes = LOOPBACK_TEST_BODY_LIMIT)
            val listener = loopback.start(policy, guest)
            listenPort = listener.port
            expectValidation(
                loopback.probe(listener.port), "the TCP socket opened, but /healthz did not return HTTP 200")
            "actual 127.0.0.1 socket served /healthz without the Android HTTP client"
        }
        report.checkCase("Android HTTP client against the same local listener") {
            val port = checkNotNull(listenPort) { "the server did not report a test port" }
            val health = loopback.request(port, "/healthz", sendKey = false)
            expectValidation(
                health.code == HTTP_OK && health.body == "{\"status\":\"ok\"}", "unexpected loopback health response")
            expectValidation(
                loopback.request(port, "/v1/models", sendKey = false).code == HTTP_UNAUTHORIZED,
                "socket did not enforce authentication")
            expectValidation(
                loopback.request(port, "/v1/chat/completions", "POST", "{").code == HTTP_BAD_REQUEST,
                "socket did not reject invalid JSON")
            expectValidation(
                loopback.request(port, "/v1/chat/completions", "POST", "!".repeat(LOOPBACK_TEST_BODY_LIMIT + 1)).code ==
                    HTTP_ENTITY_TOO_LARGE,
                "request body cap was not enforced")
            loopback.confirmedPort = port
            "HTTP 200/401/400/413; this listener stays open for live checks"
        }
    }
}

internal const val VALIDATION_TOOL =
"""[{"type":"function","function":{"name":"somar",""" +
    """"description":"Add two integers and return the result.",""" +
    """"parameters":{"type":"object","properties":{"a":{"type":"integer"},"b":{"type":"integer"}},""" +
    """"required":["a","b"],"additionalProperties":false}}}]"""

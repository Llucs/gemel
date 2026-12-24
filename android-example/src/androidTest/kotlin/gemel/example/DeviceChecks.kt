package gemel.example

import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import gemel.Attachment
import gemel.EmbeddedOpenAiServer
import gemel.GeminiGuest
import gemel.OpenAiAdapter
import gemel.OpenAiPolicy
import gemel.parseRichContent
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DeviceChecks : Instrumentation() {
    private var live = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        live = arguments?.getString("live") == "true"
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            runChecks()
            result.putString("stream", "PASS Gemel on Android API ${Build.VERSION.SDK_INT}; live=$live\n")
            finish(Activity.RESULT_OK, result)
        } catch (t: Throwable) {
            result.putString(
                "stream", "FAIL Gemel on Android API ${Build.VERSION.SDK_INT}: ${t.stackTraceToString()}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun runChecks() {
        val guest = GeminiGuest(Duration.ofSeconds(30), "pt-BR")
        val adapter = OpenAiAdapter(guest, policy = OpenAiPolicy(apiKeys = listOf("on-device-test-only")))
        check(adapter.request("GET", "/healthz").text() == "{\"status\":\"ok\"}")
        check(adapter.request("GET", "/v1/models").status == 401)
        val auth = mapOf("Authorization" to "Bearer on-device-test-only")
        check(adapter.request("POST", "/v1/chat/completions", "{".toByteArray(), auth).status == 400)
        checkContentParsers()
        checkListener(guest)
        if (live) {
            val models = adapter.request("GET", "/v1/models", headers = auth)
            check(models.status == 200 && models.text().contains("auto"))
            val text = guest.ask("Reply only with the number 741.", model = "auto").text
            check(Regex("\\b741\\b").containsMatchIn(text))
        }
    }

    private fun checkContentParsers() {
        val bytes =
            ByteArrayOutputStream()
                .apply {
                    ZipOutputStream(this).use { zip ->
                        zip.putNextEntry(ZipEntry("teste/cidade.txt"))
                        zip.write("Natal".toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                }
                .toByteArray()
        val member = Attachment.of("teste.zip", bytes).expandZip().single()
        check(member.filename == "teste__cidade.txt" && member.bytes().toString(Charsets.UTF_8) == "Natal")
        check(
            parseRichContent("<FollowUp label=\"teste\" query=\"continue\"/>").artifacts.single()["type"] ==
                "follow_up")
    }

    private fun checkListener(guest: GeminiGuest) {
        EmbeddedOpenAiServer(OpenAiPolicy(apiKeys = listOf("on-device-test-only")), guest).start().use { listener ->
            fun get(path: String): String =
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", listener.port), 8000)
                    socket.soTimeout = 8000
                    socket
                        .getOutputStream()
                        .write(
                            "GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                                .toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().flush()
                    socket.getInputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
            val health = get("/healthz")
            check(health.startsWith("HTTP/1.1 200") && health.contains("{\"status\":\"ok\"}"))
            check(get("/v1/models").startsWith("HTTP/1.1 401"))
        }
    }
}

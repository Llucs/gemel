package gemel

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private const val BASE = "https://gemini.google.com"
private const val REQUEST_COUNTER_FLOOR = 100_000L
private const val REQUEST_COUNTER_SPAN = 900_000L
private const val MIN_BUILD_LABEL_CHARS = 5
private const val MAX_BUILD_LABEL_CHARS = 512
private const val MAX_UPLOAD_REFERENCE_CHARS = 8192

internal class GuestRequests(
    private val monitor: Any,
    private val language: String,
    private val transport: GuestTransport,
    private val reportDiagnostic: (Map<String, Any?>) -> Unit,
) {
    private val serial =
        AtomicLong(
            TimeUnit.MILLISECONDS.toSeconds(System.currentTimeMillis()) % REQUEST_COUNTER_SPAN +
                REQUEST_COUNTER_FLOOR
        )
    private var bootstrap: Pair<String, String>? = null
    fun ensure(): Pair<String, String> = synchronized(monitor) {
        bootstrap?.let {
            return@synchronized it
        }
        val req = transport.request("$BASE/app").header("Accept", "text/html").get().build()
        val html = transport.receive(req, GuestOperation.BOOTSTRAP, ::readBoundDefault)
        val labels =
            listOf(
                Regex("\"cfb2h\"\\s*:\\s*\"([^\"]+)\""),
                Regex("\"bl\"\\s*:\\s*\"([^\"]+)\""),
                Regex("(boq_[A-Za-z0-9_.-]+_p\\d+)"),
            )
        val build =
            labels
                .asSequence()
                .flatMap { it.findAll(html) }
                .map { it.groupValues[1] }
                .firstOrNull {
                    it.length in MIN_BUILD_LABEL_CHARS..MAX_BUILD_LABEL_CHARS &&
                        it.matches(Regex("[A-Za-z0-9_.-]+"))
                }
                ?: run {
                    reportDiagnostic(
                        mapOf(
                            "operation" to "init",
                            "stage" to "build_label",
                            "classification" to "incompatible",
                            "message" to "no valid build label found",
                        )
                    )
                    throw ProtocolMismatch("init", "no valid build label found")
                }
        if (transport.jar.loadForRequest(req.url).isEmpty())
            throw RequestFailed("No guest session cookies were offered")
        val push =
            Regex("\"qKIAYe\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1).orEmpty()
        reportDiagnostic(
            mapOf(
                "operation" to "init",
                "stage" to "bootstrap",
                "classification" to "compatible",
                "build_label_present" to true,
                "push_id_present" to push.isNotEmpty(),
            )
        )
        (build to push).also { bootstrap = it }
    }

    fun post(path: String, payload: Any?): Request {
        val (build) = ensure()
        val uri =
            "$BASE$path?bl=${encode(build)}&hl=${encode(language)}&_reqid=${serial.incrementAndGet()}&rt=c"
        return transport.request(uri)
            .header("Origin", BASE)
            .header("Referer", "$BASE/app")
            .header("X-Same-Domain", "1")
            .post(
                "f.req=${encode(json(payload))}"
                    .toRequestBody("application/x-www-form-urlencoded".toMediaType())
            )
            .build()
    }

    fun fetchCatalog(): List<Model> {
        val req =
            post(
                "/_/BardChatUi/data/batchexecute",
                listOf(listOf(listOf(MODEL_CATALOG_RPC, "[null]", null, "generic"))),
            )
        val raw = transport.receive(req, GuestOperation.CATALOG, ::readBoundDefault)
        return try {
            parseGuestModelCatalog(raw)
        } catch (e: ProtocolMismatch) {
            reportDiagnostic(
                mapOf(
                    "operation" to "model_catalog",
                    "rpc_id" to MODEL_CATALOG_RPC,
                    "classification" to "incompatible",
                    "message" to "catalog unavailable or incompatible",
                )
            )
            throw e
        }
    }

    fun upload(file: Attachment): List<Any> {
        val (_, push) = ensure()
        if (push.isBlank()) throw RequestFailed("Guest upload token is unavailable")
        val boundary = "----GeminiAttachment${uid()}"
        val disposition =
            "Content-Disposition: form-data; name=\"file\"; filename=\"${file.filename}\""
        val header =
            "--$boundary\r\n$disposition\r\nContent-Type: ${file.mimeType}\r\n\r\n".toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        // Use the cookie manager's origin rules. Never transplant a cookie to another host.
        val req =
            transport.request("https://content-push.googleapis.com/upload")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .header("Origin", BASE)
                .header("Referer", "$BASE/")
                .header("X-Tenant-Id", "bard-storage")
                .header("Push-ID", push)
                .post(
                    object : okhttp3.RequestBody() {
                        override fun contentType() =
                            "multipart/form-data; boundary=$boundary".toMediaType()

                        override fun contentLength(): Long =
                            header.size.toLong() + file.size + tail.size

                        override fun writeTo(sink: okio.BufferedSink) {
                            sink.write(header)
                            file.writeTo(sink)
                            sink.write(tail)
                        }
                    }
                )
                .build()
        val ref = readUploadReference(req)
        return listOf(listOf(ref, 1), file.filename)
    }

    private fun readUploadReference(req: Request): String {
        val ref =
            try {
                transport.receive(req, GuestOperation.UPLOAD) { readBound(it).trim() }
            } catch (e: java.io.IOException) {
                transport.networkFailure(req.url.host, "response_body", e)
                throw RequestFailed(
                    "Gemini attachment upload response read failed (${e.javaClass.simpleName})", e)
            }
        if (!ref.startsWith("/") || ref.length > MAX_UPLOAD_REFERENCE_CHARS)
            throw RequestFailed("Gemini returned an invalid attachment upload reference")
        return ref
    }
}

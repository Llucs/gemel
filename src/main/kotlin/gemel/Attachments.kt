package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.tukaani.xz.LZMAInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Base64
import java.util.Collections
import java.util.Locale

/** Maximum decoded size of each image, in bytes. */
const val MAX_IMAGE_BYTES = 20 * 1024 * 1024
/** Maximum bytes per file and across non-image files in one request (100 MiB). */
const val MAX_ATTACHMENT_BYTES = 100 * 1024 * 1024
/** Maximum number of images in one request. */
const val MAX_IMAGES_PER_REQUEST = 16
/** Maximum number of non-image files after archive expansion in one request. */
const val MAX_FILES_PER_REQUEST = 10

private const val MAX_FILENAME_CHARS = 200
private const val DATA_URI_PREFIX = "data:"
private const val BASE64_INPUT_BYTES = 3
private const val BASE64_OUTPUT_CHARS = 4
private const val BYTES_PER_MIB = 1 shl 20
private const val BYTE_MASK = 0xFF
private fun safeFilename(s: String): String =
    s.replace('\\', '/')
        .substringAfterLast('/')
        .replace(Regex("[^A-Za-z0-9._ -]+"), "_")
        .trim(' ', '.')
        .take(MAX_FILENAME_CHARS)
        .also { require(it.isNotEmpty()) { "attachment filename is empty or invalid" } }

private fun String.extension(): String = substringAfterLast('.', "").lowercase(Locale.ROOT)

internal inline fun <T> openAttachmentArchive(bytes: ByteArray, block: (ZipFile) -> T): T =
    try {
        ZipFile.builder()
            .setSeekableByteChannel(SeekableInMemoryByteChannel(bytes))
            .get()
            .use(block)
    } catch (e: java.io.IOException) {
        throw IllegalArgumentException("attachment is not a valid ZIP/OOXML archive", e)
    }

private const val ZIP_METHOD_LZMA = 14
private const val ZIP_LZMA_END_MARKER = 2
private const val LZMA_HEADER_BYTES = 9
private const val LZMA_PROPERTY_SIZE_FIELD = 2
private const val LZMA_RESERVED_FIELD = 3
private const val LZMA_PROPERTY_FLAGS_FIELD = 4
private const val LZMA_DICTIONARY_FIELD = 5
private const val LZMA_DICTIONARY_FIELD_BYTES = Int.SIZE_BYTES
private const val LZMA_PROPERTY_BYTES = 5
private const val MAX_LZMA_DICTIONARY = 32 * 1024 * 1024

private fun readZipMember(zip: ZipFile, entry: ZipArchiveEntry): ByteArray {
    val bound = entry.size.toInt() + 1
    if (entry.method != ZIP_METHOD_LZMA)
        return zip.getInputStream(entry).use { it.takeBytes(bound) }
    // Commons Compress does not decode ZIP method 14. The ZIP header carries
    // the LZMA properties separately; use the established XZ raw LZMA decoder.
    val raw = zip.getRawInputStream(entry) ?: throw java.io.IOException("missing ZIP member data")
    return raw.use { source ->
        val header = source.takeBytes(LZMA_HEADER_BYTES)
        require(
            header.size == LZMA_HEADER_BYTES &&
                (header[LZMA_PROPERTY_SIZE_FIELD].toInt() and BYTE_MASK) == LZMA_PROPERTY_BYTES &&
                header[LZMA_RESERVED_FIELD].toInt() == 0
        ) {
            "invalid ZIP LZMA properties"
        }
        val dictionary =
            ByteBuffer.wrap(header, LZMA_DICTIONARY_FIELD, LZMA_DICTIONARY_FIELD_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getInt()
        require(dictionary in 0..MAX_LZMA_DICTIONARY) { "ZIP LZMA dictionary exceeds 32 MiB limit" }
        val size = if ((entry.rawFlag and ZIP_LZMA_END_MARKER) != 0) -1L else entry.size
        LZMAInputStream(source, size, header[LZMA_PROPERTY_FLAGS_FIELD], dictionary).use {
            it.takeBytes(bound)
        }
    }
}

/**
 * Validated request input. Use the companion factories. Input and returned byte arrays are independent copies.
 *
 * @property filename Sanitized name sent with the attachment, without its local path.
 * @property mimeType Detected MIME type.
 * @property attachmentType Classification used when preparing requests, including `image` or `archive`.
 */
class Attachment
private constructor(
    val filename: String,
    val mimeType: String,
    private val content: ByteArray,
    val attachmentType: String,
) {
    /** Validated content length in bytes. */
    val size: Int
        get() = content.size

    /** Returns a fresh copy. Changing the array does not change the attachment. */
    fun bytes(): ByteArray = content.copyOf()

    internal fun writeTo(sink: okio.BufferedSink) {
        sink.write(content)
    }

    /** Reads and validates archive members in memory, with the default expansion limit. */
    fun expandZip(): List<Attachment> = expandZip(MAX_ATTACHMENT_BYTES)

    /**
     * Reads validated members without writing files. Nested archives are not supported.
     *
     * @param maxExpandedBytes Total expanded bytes allowed, from 1 to [MAX_ATTACHMENT_BYTES].
     * @throws IllegalArgumentException if this is not a supported archive or a bound is exceeded.
     */
    fun expandZip(maxExpandedBytes: Int): List<Attachment> {
        require(maxExpandedBytes in 1..MAX_ATTACHMENT_BYTES) { "invalid ZIP expansion byte limit" }
        return buildList { visitZipMembers(MAX_FILES_PER_REQUEST, maxExpandedBytes, false, ::add) }
    }

    internal fun expandZipWithinRequest(
        remainingFiles: Int,
        remainingBytes: Int,
    ): List<Attachment> = buildList { visitZipMembers(remainingFiles, remainingBytes, true, ::add) }

    internal fun visitZipMembers(
        remainingFiles: Int,
        remainingBytes: Int,
        requestBudget: Boolean,
        accept: (Attachment) -> Unit,
    ) {
        require(attachmentType == "archive") { "expected a validated ZIP attachment" }
        openAttachmentArchive(content) { zip ->
            val entries = Collections.list(zip.entries).filterNot { it.isDirectory }
            require(entries.isNotEmpty()) { "ZIP archive contains no regular files" }
            require(entries.size <= MAX_FILES_PER_REQUEST) {
                "ZIP archive contains more than $MAX_FILES_PER_REQUEST files"
            }
            require(entries.size <= remainingFiles) {
                "at most $MAX_FILES_PER_REQUEST files are allowed per request"
            }
            var total = 0L
            val names = mutableSetOf<String>()
            // Check the archive and remaining request metadata before allocating any member
            // payload.
            val prepared = entries.mapIndexed { index, entry ->
                val path = entry.name.replace('\\', '/')
                val pieces = path.split('/')
                require(!path.startsWith('/') && pieces.none { it in setOf("", ".", "..") }) {
                    "ZIP archive contains an unsafe member path"
                }
                require(!entry.isUnixSymlink) { "ZIP symbolic links are not supported" }
                require(!entry.generalPurposeBit.usesEncryption()) {
                    "encrypted ZIP entries are not supported"
                }
                require(entry.size in 0..MAX_ATTACHMENT_BYTES.toLong()) {
                    "ZIP member exceeds 100 MiB limit"
                }
                total += entry.size
                require(total <= remainingBytes) {
                    if (requestBudget && remainingBytes != MAX_ATTACHMENT_BYTES)
                        "combined file attachments exceed 100 MiB per request"
                    else "expanded ZIP contents exceed $remainingBytes bytes"
                }
                var name = safeFilename(pieces.joinToString("__"))
                if (name in names) {
                    val dot = name.lastIndexOf('.')
                    val suffix = if (dot > 0) name.substring(dot) else ""
                    name = name.removeSuffix(suffix) + "_${index + 1}" + suffix
                }
                names += name
                require(name.extension() != "zip") { "nested ZIP archives are not supported" }
                entry to name
            }
            for ((entry, name) in prepared) {
                val data = readZipMember(zip, entry)
                require(data.size.toLong() == entry.size) {
                    "ZIP member size does not match its directory metadata"
                }
                val crc = java.util.zip.CRC32().also { it.update(data) }
                require(crc.value == entry.crc) {
                    "ZIP member CRC does not match its directory metadata"
                }
                accept(of(name, data))
            }
        }
    }

    companion object {
        /**
         * Creates an attachment from a defensive copy of [bytes].
         *
         * @param filename Display name and extension used for format checks; path components are discarded.
         * @param mimeType Optional declared type, which must match the detected format.
         * @throws IllegalArgumentException for invalid content, name, MIME type or size.
         */
        fun of(filename: String, bytes: ByteArray, mimeType: String? = null): Attachment {
            val name = safeFilename(filename)
            require(bytes.isNotEmpty()) { "attachment is empty" }
            require(bytes.size <= MAX_ATTACHMENT_BYTES) { "attachment exceeds 100 MiB limit" }
            val data = bytes.copyOf()
            val declared = mimeType?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
            require(declared == null || validAttachmentMime(declared)) { "attachment MIME type is invalid" }
            val (actual, type) = classifyAttachment(name, name.extension(), data, declared)
            require(declared == null || declared == actual) {
                "declared MIME type $declared does not match detected type $actual"
            }
            return Attachment(name, actual, data, type)
        }

        /**
         * Reads and validates a trusted local [path]. The default upload name comes from the path.
         *
         * @throws IllegalArgumentException if the file cannot be read or validated.
         */
        fun file(
            path: Path,
            filename: String = path.fileName.toString(),
            mimeType: String? = null,
        ) = of(filename, local(path, MAX_ATTACHMENT_BYTES), mimeType)

        /**
         * Decodes a base64 file data URI. [mimeType], when present, must agree with the URI and content.
         *
         * @param filename Optional upload name; otherwise derive an extension from the declared type.
         * @throws IllegalArgumentException if decoding or validation fails.
         */
        fun fromDataUri(
            uri: String,
            filename: String? = null,
            mimeType: String? = null,
        ): Attachment {
            val (data, uriMime) = decodeUri(uri, MAX_ATTACHMENT_BYTES, false)
            require(mimeType.isNullOrEmpty() || mimeType.trim().lowercase(Locale.ROOT) == uriMime) {
                "file data URI MIME type does not match declared MIME type"
            }
            val ext = attachmentExtension(uriMime)
            return of(filename ?: "attachment.$ext", data, uriMime)
        }

        /** Detects and validates an image copied from [bytes]. Uses a generated name if [filename] is omitted. */
        fun image(bytes: ByteArray, filename: String? = null): Attachment {
            val mime = AttachmentImageFormats.requireMime(bytes)
            return of(filename ?: "input_${uid()}.${AttachmentImageFormats.extension(mime)}", bytes, mime)
        }

        /** Decodes a base64 image URI and requires the declared type to match its content. */
        fun imageDataUri(uri: String): Attachment {
            val (bytes, declared) = decodeUri(uri, MAX_IMAGE_BYTES, true)
            require(AttachmentImageFormats.requireMime(bytes) == declared) {
                "image data URI MIME type does not match its contents"
            }
            return image(bytes)
        }

        /** Reads a trusted local image [path] under the image-specific size limit. */
        fun imageFile(path: Path): Attachment =
            image(local(path, MAX_IMAGE_BYTES), path.fileName.toString())

        /** Downloads and validates a public HTTP(S) image. This blocks and does not follow redirects. */
        fun imageUrl(url: String): Attachment = image(downloadAttachmentImage(url))
    }
}

private fun local(path: Path, max: Int) =
    try {
        Files.newInputStream(path).use { it.takeBytes(max + 1) }
    } catch (e: java.io.IOException) {
        throw IllegalArgumentException("could not read local attachment file", e)
    }

private fun decodeUri(uri: String, limit: Int, image: Boolean): Pair<ByteArray, String> {
    val separator = uri.indexOf(',')
    val name = if (image) "image" else "file"
    require(uri.startsWith(DATA_URI_PREFIX) && separator >= DATA_URI_PREFIX.length) {
        "$name data URI must contain base64 data"
    }
    val header = uri.substring(DATA_URI_PREFIX.length, separator).lowercase(Locale.ROOT)
    require(if (image) ";base64" in header else header.endsWith(";base64")) {
        "$name data URI must contain base64 data"
    }
    val mime = header.substringBefore(';').trim()
    require(if (image) AttachmentImageFormats.supports(mime) else validAttachmentMime(mime)) {
        "unsupported or invalid $name MIME type: $mime"
    }
    val payload = uri.substring(separator + 1)
    val encodedLimit = (limit + BASE64_INPUT_BYTES - 1) / BASE64_INPUT_BYTES * BASE64_OUTPUT_CHARS
    require(payload.length <= encodedLimit) { "$name exceeds ${limit / BYTES_PER_MIB} MiB limit" }
    require(payload.length % BASE64_OUTPUT_CHARS == 0) { "invalid $name base64 data" }
    return try {
        Base64.getDecoder().decode(payload) to mime
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("invalid $name base64 data", e)
    }
}

internal fun prepareAttachments(files: List<Attachment>): List<Attachment> = buildList {
    var imageCount = 0
    var fileCount = 0
    var fileBytes = 0L
    fun accept(file: Attachment) {
        if (file.attachmentType == "image") {
            require(++imageCount <= MAX_IMAGES_PER_REQUEST) {
                "at most $MAX_IMAGES_PER_REQUEST images are allowed per request"
            }
        } else {
            require(++fileCount <= MAX_FILES_PER_REQUEST) {
                "at most $MAX_FILES_PER_REQUEST files are allowed per request"
            }
            fileBytes += file.size
            require(fileBytes <= MAX_ATTACHMENT_BYTES) {
                "combined file attachments exceed 100 MiB per request"
            }
        }
        add(file)
    }
    for (file in files) {
        if (file.attachmentType == "archive")
            file.visitZipMembers(MAX_FILES_PER_REQUEST, MAX_ATTACHMENT_BYTES, false, ::accept)
        else accept(file)
    }
}

internal data class PreparedMessages(val prompt: String, val attachments: List<Attachment>)

internal fun prepareMessages(
    messages: JsonArray,
    allowLocal: Boolean,
    openAi: Boolean = false,
    fetchAttachments: Boolean = true,
): PreparedMessages = MessagePreparation(allowLocal, openAi, fetchAttachments).prepare(messages)

private class MessagePreparation(
    private val allowLocal: Boolean,
    private val openAi: Boolean,
    private val fetchAttachments: Boolean,
) {
    private val files = mutableListOf<Attachment>()
    private var fileCount = 0
    private var totalFileBytes = 0L

    fun prepare(messages: JsonArray): PreparedMessages {
        if (openAi) require(messages.size() > 0) { "messages must be a non-empty array" }
        val pieces = messages.map(::renderMessage)
        if (openAi) ToolValidation.validateHistory(messages)
        val prompt = pieces.filter(String::isNotEmpty).joinToString("\n\n")
        require(prompt.codePointCount(0, prompt.length) <= MAX_PROMPT) {
            "prompt exceeds maximum length of $MAX_PROMPT characters"
        }
        return PreparedMessages(prompt, files)
    }

    private fun renderMessage(m: JsonElement): String {
        require(m is JsonObject) { "each message must be an object" }
        val roleRaw = m.prop("role")
        val role = roleRaw.str() ?: if (!openAi) "user" else formatDiagnosticValue(roleRaw)
        if (openAi) validateOpenAiMessage(m, role)
        val content = m.prop("content") ?: JsonPrimitive("")
        val historicalCalls =
            openAi && role == "assistant" && m.prop("tool_calls").arr().isNotEmpty()
        val text = renderContent(content, historicalCalls)
        val historyText = if (openAi) toolHistoryText(content, historicalCalls || role == "tool", text) else text
        return when (role) {
            "system" -> "[System instruction]: $text"
            "assistant" -> assistantHistoryLine(historyText, m.get("tool_calls").takeIf { historicalCalls })
            "tool" ->
                if (openAi) "[Tool result ${m.prop("tool_call_id").str()}]: $historyText"
                else "[Tool result]: $text"
            else -> text
        }
    }

    private fun renderContent(content: JsonElement, historicalCalls: Boolean): String {
        if (content is JsonArray) return content.mapNotNull(::renderPart).joinToString(" ")
        val text = if (historicalCalls && content.isJsonNull) "" else content.str()
        return requireNotNull(text) { "message content must be a string or text parts" }
    }

    private fun validateOpenAiMessage(m: JsonObject, role: String) {
        require(role in setOf("system", "user", "assistant", "tool")) {
            "unsupported message role: $role"
        }
        if (role == "tool")
            require(m.prop("tool_call_id").str() != null) { "tool messages require tool_call_id" }
        val calls = m.prop("tool_calls")
        if (role == "assistant" && calls != null && !calls.isJsonNull)
            require(calls is JsonArray) { "assistant tool_calls must be an array" }
    }

    private fun renderPart(part: JsonElement): String? {
        require(part is JsonObject) { "content parts must be objects" }
        return when (part.prop("type").str()) {
            "text",
            "input_text",
            "output_text" ->
                (part.prop("text") ?: JsonPrimitive("")).str()
                    ?: throw IllegalArgumentException("text content parts must contain strings")
            "image_url",
            "image",
            "input_image" -> {
                addImage(part)
                null
            }
            "file" -> renderFile(part)
            else ->
                throw IllegalArgumentException(
                    "unsupported content part type: ${formatDiagnosticValue(part.prop("type"))}"
                )
        }
    }

    private fun addImage(part: JsonObject) {
        fun first(vararg items: JsonElement?) =
            items
                .firstOrNull { it != null && !it.isJsonNull && it.str()?.isNotEmpty() == true }
                ?.str()
        require(files.size < MAX_IMAGES_PER_REQUEST) {
            "at most $MAX_IMAGES_PER_REQUEST images are allowed per request"
        }
        val image = part.prop("image_url")
        val source =
            (if (image is JsonObject) image.prop("url").str()
            else first(part.prop("url"), part.prop("image"), part.prop("bytes"), part.prop("data")))
                ?: throw IllegalArgumentException(
                    "image content must include a URL, data URI, bytes, or local path"
                )
        if (fetchAttachments)
            files +=
                when {
                    source.startsWith("data:") -> Attachment.imageDataUri(source)
                    source.startsWith("http://") || source.startsWith("https://") ->
                        Attachment.imageUrl(source)
                    allowLocal -> Attachment.imageFile(Paths.get(source))
                    else ->
                        throw IllegalArgumentException(
                            "local image paths are not accepted by the HTTP API"
                        )
                }
    }

    private fun renderFile(part: JsonObject): String? {
        if (fetchAttachments)
            require(fileCount < MAX_FILES_PER_REQUEST) {
                "at most $MAX_FILES_PER_REQUEST files are allowed per request"
            }
        val input = part.prop("file")
        fun supplied(key: String) = input.prop(key)?.takeIf(::truth) ?: part.prop(key)
        fun nonNull(value: JsonElement?) = value?.takeUnless { it.isJsonNull }
        val source = fileSource(part, input)
        if (!fetchAttachments) return null
        val rawFilename = supplied("filename")?.takeIf(::truth)
        val rawMime = nonNull(supplied("mime_type"))
        val mime = rawMime?.let { requireNotNull(it.str()) { "attachment MIME type must be a string" } }
        val filename = rawFilename?.let {
            requireNotNull(it.str()) { "attachment filename must be a string or path" }
        }
        val file = loadFile(source, filename, mime)
        val members = addFileMembers(file)
        return if (file.attachmentType == "archive" && !openAi)
            "[ZIP '${file.filename}' was expanded into separate file " +
                "attachments: ${members.joinToString(", ") { it.filename }}.]"
        else null
    }

    private fun fileSource(part: JsonObject, input: JsonElement?): String {
        fun nonNull(value: JsonElement?) = value?.takeUnless { it.isJsonNull }
        val rawSource =
            if (input is JsonObject) {
                val keys = listOf("bytes", "data", "path")
                if (openAi) keys.firstOrNull(input::has)?.let(input::get)
                else keys.firstNotNullOfOrNull { nonNull(input.get(it)) }
            } else if (openAi) {
                nonNull(input) ?: if (part.has("bytes")) part.get("bytes") else part.get("data")
            } else {
                nonNull(input) ?: nonNull(part.get("bytes")) ?: part.get("data")
            }
        return rawSource.str()
            ?: throw IllegalArgumentException(
                "file content must include bytes, a data URI, or a path"
            )
    }

    private fun loadFile(source: String, filename: String?, mime: String?): Attachment {
        return when {
            source.startsWith("data:") -> Attachment.fromDataUri(source, filename, mime)
            source.startsWith("http://") || source.startsWith("https://") ->
                throw IllegalArgumentException(
                    "remote file URLs are not supported; provide bytes, data URI, " +
                        "or a local path"
                )
            allowLocal -> {
                val path = Paths.get(source)
                Attachment.file(path, filename ?: path.fileName.toString(), mime)
            }
            else ->
                throw IllegalArgumentException("local file paths are not accepted by the HTTP API")
        }
    }

    private fun addFileMembers(file: Attachment): List<Attachment> {
        val members =
            if (file.attachmentType == "archive")
                file.expandZipWithinRequest(
                    MAX_FILES_PER_REQUEST - fileCount,
                    MAX_ATTACHMENT_BYTES - totalFileBytes.toInt(),
                )
            else listOf(file)
        fileCount += members.size
        totalFileBytes += members.sumOf { it.size.toLong() }
        require(fileCount <= MAX_FILES_PER_REQUEST) {
            "at most $MAX_FILES_PER_REQUEST files are allowed per request"
        }
        require(totalFileBytes <= MAX_ATTACHMENT_BYTES) {
            "combined file attachments exceed 100 MiB per request"
        }
        files += members
        return members
    }
}

package gemel

import java.net.URLConnection
import java.nio.ByteBuffer

private const val MAX_PDF_SIGNATURE_SCAN_BYTES = 1024
private const val RIFF_FORM_OFFSET = 8

private val mimes =
    mapOf(
        "py" to "text/x-python",
        "pyw" to "text/x-python",
        "js" to "text/javascript",
        "mjs" to "text/javascript",
        "cjs" to "text/javascript",
        "ts" to "text/typescript",
        "java" to "text/x-java-source",
        "c" to "text/x-c",
        "h" to "text/x-c",
        "cpp" to "text/x-c++src",
        "hpp" to "text/x-c++src",
        "rs" to "text/x-rust",
        "go" to "text/x-go",
        "html" to "text/html",
        "htm" to "text/html",
        "css" to "text/css",
        "json" to "application/json",
        "ipynb" to "application/json",
        "xml" to "application/xml",
        "yaml" to "application/yaml",
        "yml" to "application/yaml",
        "toml" to "application/toml",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "txt" to "text/plain",
        "csv" to "text/csv",
        "pdf" to "application/pdf",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "zip" to "application/zip",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    )
private val office =
    mapOf(
        "docx" to "word/document.xml",
        "xlsx" to "xl/workbook.xml",
        "pptx" to "ppt/presentation.xml",
    )
private val textTypes =
    mimes.filterValues { it.startsWith("text/") }.keys +
        setOf("json", "ipynb", "xml", "yaml", "yml", "toml")
private val mimePattern = Regex("[a-z0-9.+-]+/[a-z0-9.+-]+")

private fun utf8(bytes: ByteArray) {
    try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
    } catch (e: java.nio.charset.CharacterCodingException) {
        throw IllegalArgumentException("text attachment must be valid UTF-8", e)
    }
}

internal object AttachmentImageFormats {
    private val imageExt =
        mapOf("image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp")
    private val jpegSignature = "\u00FF\u00D8\u00FF".toByteArray(Charsets.ISO_8859_1)
    private val pngSignature = "\u0089PNG\r\n\u001A\n".toByteArray(Charsets.ISO_8859_1)
    private val gif87Signature = "GIF87a".encodeToByteArray()
    private val gif89Signature = "GIF89a".encodeToByteArray()
    private val riffSignature = "RIFF".encodeToByteArray()
    private val webpSignature = "WEBP".encodeToByteArray()

    private fun ByteArray.sig(offset: Int, signature: ByteArray) =
        offset + signature.size <= size && signature.indices.all { this[offset + it] == signature[it] }

    fun detect(bytes: ByteArray): String? =
        when {
            bytes.sig(0, jpegSignature) -> "image/jpeg"
            bytes.sig(0, pngSignature) -> "image/png"
            bytes.sig(0, gif87Signature) || bytes.sig(0, gif89Signature) -> "image/gif"
            bytes.sig(0, riffSignature) && bytes.sig(RIFF_FORM_OFFSET, webpSignature) -> "image/webp"
            else -> null
        }

    fun requireMime(bytes: ByteArray): String =
        detect(bytes)
            ?: throw IllegalArgumentException(
                "unsupported or invalid image data; expected JPEG, PNG, WebP, or GIF"
            )

    fun supports(mime: String): Boolean = mime in imageExt

    fun extension(mime: String): String = imageExt.getValue(mime)
}

internal fun validAttachmentMime(mime: String): Boolean = mime.matches(mimePattern)

internal fun attachmentExtension(mime: String): String = mimes.entries.firstOrNull { it.value == mime }?.key ?: "bin"

internal fun classifyAttachment(name: String, ext: String, data: ByteArray, declared: String?): Pair<String, String> {
    val detected = AttachmentImageFormats.detect(data)
    return when {
        detected != null -> classifyImage(ext, data, detected)
        ext == "pdf" -> classifyPdf(data)
        ext == "zip" || ext in office -> classifyArchive(ext, data)
        ext in textTypes -> classifyText(data, mimes.getValue(ext))
        else -> {
            val hint = declared ?: URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"
            if (hint.startsWith("text/")) classifyText(data, hint) else hint to "binary"
        }
    }
}

private fun classifyImage(ext: String, data: ByteArray, mime: String): Pair<String, String> {
    require(data.size <= MAX_IMAGE_BYTES) { "image exceeds 20 MiB limit" }
    require(ext !in mimes || mimes[ext] == mime) { "attachment extension does not match image contents" }
    return mime to "image"
}

private fun classifyPdf(data: ByteArray): Pair<String, String> {
    val prefix = data.copyOfRange(0, minOf(MAX_PDF_SIGNATURE_SCAN_BYTES, data.size)).toString(Charsets.ISO_8859_1)
    require("%PDF-" in prefix) { ".pdf attachment does not contain a PDF signature" }
    return mimes.getValue("pdf") to "document"
}

private fun classifyArchive(ext: String, data: ByteArray): Pair<String, String> {
    openAttachmentArchive(data) { zip ->
        office[ext]?.let { part ->
            require(zip.getEntry("[Content_Types].xml") != null && zip.getEntry(part) != null) {
                ".$ext attachment is missing required OOXML parts"
            }
        }
    }
    return mimes.getValue(ext) to if (ext == "zip") "archive" else "document"
}

private fun classifyText(data: ByteArray, mime: String): Pair<String, String> {
    utf8(data)
    return mime to "text"
}

package gemel.example

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import gemel.Attachment
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal const val CHAT_MAX_BYTES = 20 * 1024 * 1024
internal const val CHAT_MAX_SELECTIONS = 5
internal const val CHAT_MAX_UPLOADS = 10
private const val DOCUMENT_BUFFER_BYTES = 8192

internal data class PickedFile(val filename: String, val items: List<Attachment>) {
    val uploadBytes: Int
        get() = items.sumOf { it.size }
}

internal class FileTooLarge : IOException()

internal class FileTypeRejected : IOException()

internal fun readPickedFile(resolver: ContentResolver, uri: Uri, remainingBytes: Int): PickedFile {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("expected a document URI")
    if (remainingBytes <= 0) throw FileTooLarge()
    val name = boundedDocumentName(resolver, uri, remainingBytes)
    val attachment =
        openPickedDocument(resolver, uri).use { input -> Attachment.of(name, readDocument(input, remainingBytes)) }
    return PickedFile(attachment.filename, supportedDocumentMembers(attachment, remainingBytes))
}

private fun supportedDocumentMembers(attachment: Attachment, remainingBytes: Int): List<Attachment> {
    val items =
        if (attachment.attachmentType == "archive") attachment.expandZip(remainingBytes) else listOf(attachment)
    if (items.any { it.attachmentType !in setOf("text", "image", "document") }) throw FileTypeRejected()
    return items
}

private fun boundedDocumentName(resolver: ContentResolver, uri: Uri, remainingBytes: Int): String {
    val document = queryDocument(resolver, uri)
    if (document.length != null && document.length > remainingBytes) throw FileTooLarge()
    return document.filename?.takeIf { it.isNotBlank() } ?: throw IOException("document did not provide a name")
}

private fun openPickedDocument(resolver: ContentResolver, uri: Uri): InputStream =
    resolver.openInputStream(uri) ?: throw IOException("document could not be opened")

private data class PickedDocument(val filename: String?, val length: Long?)

private fun queryDocument(resolver: ContentResolver, uri: Uri): PickedDocument {
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return resolver.query(uri, columns, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            val filename = if (nameIndex >= 0) cursor.getString(nameIndex) else null
            val length = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null
            PickedDocument(filename, length)
        } else {
            PickedDocument(null, null)
        }
    } ?: PickedDocument(null, null)
}

private fun readDocument(input: InputStream, limit: Int): ByteArray {
    val bytes = ByteArrayOutputStream(minOf(limit, DOCUMENT_BUFFER_BYTES))
    val chunk = ByteArray(DOCUMENT_BUFFER_BYTES)
    while (true) {
        val count = input.read(chunk, 0, minOf(chunk.size, limit - bytes.size() + 1))
        if (count < 0) break
        if (bytes.size() + count > limit) throw FileTooLarge()
        if (count > 0) bytes.write(chunk, 0, count)
    }
    return bytes.toByteArray()
}

internal fun pickedDocumentUris(data: Intent): Set<Uri> = linkedSetOf<Uri>().apply {
    data.data?.let(::add)
    data.clipData?.let { clip ->
        for (i in 0 until minOf(clip.itemCount, CHAT_MAX_SELECTIONS + 1)) add(clip.getItemAt(i).uri)
    }
}

internal data class PickedBatch(val files: List<PickedFile>, val issues: Set<Int>)

internal fun loadPickedDocuments(
    resolver: ContentResolver, uris: Set<Uri>, remainingBytes: Int, remainingFiles: Int
): PickedBatch {
    var bytes = remainingBytes
    var files = remainingFiles
    val accepted = mutableListOf<PickedFile>()
    val issues = linkedSetOf<Int>()
    uris.forEach { uri ->
        try {
            val file = readPickedFile(resolver, uri, bytes)
            if (file.items.size > files) issues += R.string.chat_member_limit
            else {
                accepted += file
                bytes -= file.uploadBytes
                files -= file.items.size
            }
        } catch (_: FileTooLarge) {
            issues += R.string.chat_file_large
        } catch (_: FileTypeRejected) {
            issues += R.string.chat_file_type
        } catch (_: IllegalArgumentException) {
            issues += R.string.chat_file_invalid
        } catch (_: Exception) {
            issues += R.string.chat_file_read
        }
    }
    return PickedBatch(accepted, issues)
}

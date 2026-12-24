package gemel

import java.io.BufferedInputStream
import java.io.InputStream

private const val MAX_RESPONSE_BYTES = 16 shl 20
private const val MAX_STREAM_LINE_BYTES = 1 shl 20
private const val RESPONSE_READ_BUFFER_BYTES = 8192

internal fun InputStream.takeBytes(limit: Int): ByteArray {
    require(limit >= 0)
    val out = java.io.ByteArrayOutputStream(minOf(limit, RESPONSE_READ_BUFFER_BYTES))
    val buffer = ByteArray(RESPONSE_READ_BUFFER_BYTES)
    var remaining = limit
    while (remaining > 0) {
        val count = read(buffer, 0, minOf(remaining, buffer.size))
        val n = if (count == 0) readSingleByte(buffer) else count
        if (n == -1) break
        out.write(buffer, 0, n)
        remaining -= n
    }
    return out.toByteArray()
}

private fun InputStream.readSingleByte(buffer: ByteArray): Int {
    val byte = read()
    return if (byte == -1) -1 else {
        buffer[0] = byte.toByte()
        1
    }
}

internal fun readBoundDefault(stream: InputStream) = readBound(stream)

internal fun readBound(s: InputStream, limit: Int = MAX_RESPONSE_BYTES): String {
    val bytes = s.takeBytes(limit + 1)
    if (bytes.size > limit) throw RequestFailed("Gemini response exceeds maximum size")
    return bytes.toString(Charsets.UTF_8)
}

internal fun lines(stream: InputStream, emit: (String, Boolean) -> Unit) {
    val input = BufferedInputStream(stream)
    val current = java.io.ByteArrayOutputStream()
    var total = 0
    while (true) {
        val b = input.read()
        if (b == -1) break
        if (++total > MAX_RESPONSE_BYTES) throw RequestFailed("Gemini stream is too large")
        if (b == '\n'.code) {
            emit(current.toByteArray().toString(Charsets.UTF_8).trimEnd('\r'), false)
            current.reset()
        } else {
            if (current.size() >= MAX_STREAM_LINE_BYTES)
                throw RequestFailed("Gemini stream line is too large")
            current.write(b)
        }
    }
    if (current.size() != 0)
        emit(current.toByteArray().toString(Charsets.UTF_8).trimEnd('\r'), true)
}

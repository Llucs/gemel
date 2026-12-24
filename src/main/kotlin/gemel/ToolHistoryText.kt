package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

// This representation applies only to text parts inside HTTP tool history.
private const val MAX_BYTE_CODE_POINT = 0xFF
private const val BYTE_ESCAPE_HEX_DIGITS = 2
private const val BMP_ESCAPE_HEX_DIGITS = 4
private const val UNICODE_ESCAPE_HEX_DIGITS = 8
private const val HEX_RADIX = 16

internal fun assistantHistoryLine(text: String, calls: JsonElement?): String =
    if (calls == null) "[Assistant]: $text"
    else "[Assistant]: $text\n[Prior assistant tool calls]: ${promptJson(calls)}"

internal fun toolHistoryText(content: JsonElement, preserveParts: Boolean, text: String): String {
    if (!preserveParts || content !is JsonArray) return text
    // Keep text parts structured in assistant call and tool result history.
    val parts = JsonArray()
    content.filter { it.prop("type").str() in setOf("text", "input_text", "output_text") }.forEach(parts::add)
    return if (parts.size() == 0) "" else renderStructuredHistory(parts)
}

internal fun renderStructuredHistory(value: JsonElement): String =
    when (value) {
        is JsonObject ->
            value.entrySet().joinToString(", ", "{", "}") { (key, item) ->
                renderStructuredHistory(JsonPrimitive(key)) + ": " + renderStructuredHistory(item)
            }
        is JsonArray -> value.joinToString(", ", "[", "]", transform = ::renderStructuredHistory)
        else -> value.str()?.let(::quoteHistoryText) ?: formatDiagnosticValue(value)
    }

private fun quoteHistoryText(text: String): String {
    val quote = if ('\'' in text && '"' !in text) '"' else '\''
    return buildString {
        append(quote)
        text.codePoints().forEach { appendHistoryCodePoint(it, quote) }
        append(quote)
    }
}

private fun StringBuilder.appendHistoryCodePoint(cp: Int, quote: Char) {
    when (cp) {
        quote.code, '\\'.code -> {
            append('\\')
            append(cp.toChar())
        }
        '\t'.code -> append("\\t")
        '\n'.code -> append("\\n")
        '\r'.code -> append("\\r")
        else -> if (needsHistoryEscape(cp)) appendHistoryEscape(cp) else appendCodePoint(cp)
    }
}

private fun needsHistoryEscape(cp: Int): Boolean =
    cp != ' '.code &&
        when (Character.getType(cp)) {
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.SURROGATE.toInt(),
            Character.PRIVATE_USE.toInt(),
            Character.UNASSIGNED.toInt(),
            Character.SPACE_SEPARATOR.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt() -> true
            else -> false
        }

private fun StringBuilder.appendHistoryEscape(cp: Int) {
    val (prefix, width) =
        when (cp) {
            in 0..MAX_BYTE_CODE_POINT -> "\\x" to BYTE_ESCAPE_HEX_DIGITS
            in 0..Char.MAX_VALUE.code -> "\\u" to BMP_ESCAPE_HEX_DIGITS
            else -> "\\U" to UNICODE_ESCAPE_HEX_DIGITS
        }
    append(prefix)
    append(cp.toString(HEX_RADIX).padStart(width, '0'))
}

package gemel

import org.jsoup.parser.Parser

private const val BASIC_LATIN_END = 0x7F

private val numericReference = Regex("&#(?:[xX]([0-9a-fA-F]++)|([0-9]++));?")

internal fun decodeRichAttribute(raw: String): String {
    if ('&' !in raw) return raw
    val out = StringBuilder(raw.length)
    var plainStart = 0
    for (match in numericReference.findAll(raw)) {
        // Decode HTML attribute entities, including legacy names without a
        // semicolon. Decoded markup remains literal data.
        out.append(Parser.unescapeEntities(raw.substring(plainStart, match.range.first), false))
        val hex = match.groups[1]?.value
        val digits = (hex ?: match.groupValues[2]).trimStart('0')
        val radix = if (hex == null) DECIMAL_RADIX else HEX_RADIX
        val point = if (digits.isEmpty()) 0 else digits.toIntOrNull(radix)
        appendNumericReference(out, point, match.value)
        plainStart = match.range.last + 1
    }
    return out.append(Parser.unescapeEntities(raw.substring(plainStart), false)).toString()
}

private const val DECIMAL_RADIX = 10
private const val HEX_RADIX = 16
private const val UNICODE_PLANE_MASK = 0xFFFF
private const val PLANE_NONCHARACTER_START = 0xFFFE
private const val C1_CONTROL_START = 0x80
private const val C1_CONTROL_END = 0x9F
private const val NONCHARACTER_BLOCK_START = 0xFDD0
private const val NONCHARACTER_BLOCK_END = 0xFDEF
private val c1EntityReferences = C1_CONTROL_START..C1_CONTROL_END
private val unicodeNoncharacters = NONCHARACTER_BLOCK_START..NONCHARACTER_BLOCK_END

private fun appendNumericReference(out: StringBuilder, point: Int?, source: String) {
    when {
        point == null || !validEntityCodePoint(point) -> out.append('\uFFFD')
        ignoredEntityCodePoint(point) -> Unit
        point in c1EntityReferences -> out.append(Parser.unescapeEntities(source, false))
        else -> out.appendCodePoint(point)
    }
}

private fun validEntityCodePoint(point: Int): Boolean =
    point != 0 &&
        Character.isValidCodePoint(point) &&
        point !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code

private fun ignoredEntityCodePoint(point: Int): Boolean {
    val disallowedControl =
        point <= BASIC_LATIN_END && Character.isISOControl(point) && !isAllowedEntityWhitespace(point)
    val terminalNoncharacter = (point and UNICODE_PLANE_MASK) >= PLANE_NONCHARACTER_START
    return disallowedControl || point in unicodeNoncharacters || terminalNoncharacter
}

private fun isAllowedEntityWhitespace(point: Int): Boolean =
    when (point) {
        '\t'.code,
        '\n'.code,
        '\r'.code,
        '\u000C'.code -> true
        else -> false
    }

package gemel

private const val DECIMAL_RADIX = 10
private const val DECIMAL_DIGITS = "[0-9]++"
private const val DECIMAL_MANTISSA = "(?:$DECIMAL_DIGITS(?:\\.[0-9]*+)?|\\.$DECIMAL_DIGITS)"
private val decimalNumber = Regex("[+-]?$DECIMAL_MANTISSA(?:[eE][+-]?$DECIMAL_DIGITS)?")

internal fun readCliInteger(raw: String, field: String): Int =
    requireNotNull(normalizeCliDigits(raw)?.toIntOrNull()) { "$field must be an integer" }

internal fun readCliDecimal(raw: String, field: String): Double {
    val value = normalizeCliDigits(raw)
    val number =
        when (value?.lowercase()) {
            "nan", "+nan", "-nan" -> Double.NaN
            "inf", "+inf", "infinity", "+infinity" -> Double.POSITIVE_INFINITY
            "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
            else -> value?.takeIf(decimalNumber::matches)?.toDoubleOrNull()
        }
    return requireNotNull(number) { "$field must be a number" }
}

internal fun isCliDecimal(raw: String): Boolean = decimalNumber.matches(normalizeCliDigits(raw).orEmpty())

// Accept decimal digits and digit separators, not hexadecimal values or float suffixes.
private fun normalizeCliDigits(raw: String): String? {
    val value = raw.trim { isWireSpace(it) && it !in '\u001c'..'\u001f' }
    val normalized = StringBuilder(value.length)
    var index = 0
    var previousDigit = false
    while (index < value.length) {
        val point = value.codePointAt(index)
        index += Character.charCount(point)
        if (point == '_'.code) {
            if (!previousDigit || index >= value.length || !Character.isDigit(value.codePointAt(index))) return null
            previousDigit = false
        } else {
            previousDigit = appendCliCharacter(normalized, point)
        }
    }
    return normalized.toString()
}

private fun appendCliCharacter(output: StringBuilder, point: Int): Boolean {
    val digit = Character.digit(point, DECIMAL_RADIX)
    if (digit >= 0) output.append('0' + digit) else output.appendCodePoint(point)
    return digit >= 0
}

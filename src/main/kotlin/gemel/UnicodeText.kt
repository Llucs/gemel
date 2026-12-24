package gemel

// The protocol also treats the Unicode Next Line character as whitespace.
internal fun isWireSpace(value: Char): Boolean = value.isWhitespace() || value == '\u0085'

/** Sorts by Unicode code point, not by UTF-16 code unit. */
internal val codePointOrder = Comparator<String> { left, right ->
    var index = 0
    while (index < left.length && index < right.length) {
        val leftPoint = left.codePointAt(index)
        val rightPoint = right.codePointAt(index)
        if (leftPoint != rightPoint) return@Comparator leftPoint.compareTo(rightPoint)
        index += Character.charCount(leftPoint)
    }
    left.length.compareTo(right.length)
}

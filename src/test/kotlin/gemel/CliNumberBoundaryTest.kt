package gemel

internal fun checkCliNumberBoundaries(): Int = checkIntegerOptions() + checkDecimalOptions()

private fun checkIntegerOptions(): Int {
    val valid = mapOf("8_000" to 8000, "+80" to 80, "\u0085١٢\u0085" to 12, "\uD835\uDFD9_٢" to 12)
    val invalid = listOf("1__2", "_12", "12_", "8.0", "0x1", "8 0", "\u001c1", "", "2147483648")
    valid.forEach { (raw, expected) -> check(readCliInteger(raw, "port") == expected) }
    invalid.forEach { raw ->
        check(runCatching { readCliInteger(raw, "port") }.exceptionOrNull() is IllegalArgumentException)
    }
    return valid.size + invalid.size
}

private fun checkDecimalOptions(): Int {
    val valid = mapOf("1_0.5" to 10.5, "+١.٢٥" to 1.25, "\u0085.5\u0085" to 0.5, "2e1_0" to 2e10, "1." to 1.0)
    val invalid = listOf("0x1.0p3", "1.5f", "1_.2", "1e_2", "1__2", ".", "1.2.3", "\u001c1")
    valid.forEach { (raw, expected) -> check(readCliDecimal(raw, "duration") == expected) }
    invalid.forEach { raw ->
        check(runCatching { readCliDecimal(raw, "duration") }.exceptionOrNull() is IllegalArgumentException)
    }
    return valid.size + invalid.size
}

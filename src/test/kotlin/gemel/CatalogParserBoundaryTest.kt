package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonNull

internal fun checkCatalogParserBoundaries(): Int =
    checkCatalogSelection() + checkCatalogErrors() + checkCatalogRefusalPrecedence()

private const val CATALOG_DISPLAY_INDEX = 11
private const val CATALOG_MODE_INDEX = 17

private fun catalogRecord(id: String, short: String, display: String): JsonArray =
    JsonArray().apply {
        add(id)
        add(short)
        while (size() < CATALOG_DISPLAY_INDEX) add(JsonNull.INSTANCE)
        add(display)
        while (size() < CATALOG_MODE_INDEX) add(JsonNull.INSTANCE)
        add(1)
    }

private fun catalogFrame(records: List<JsonArray>): String =
    json(listOf(listOf("wrb.fr", MODEL_CATALOG_RPC, json(records))))

private fun checkCatalogSelection(): Int {
    val shortOnly = catalogFrame(listOf(catalogRecord("a", "s", "\uD83D\uDE00")))
    val regular = catalogRecord("a-real", "short", "Local Model")
    val valid = catalogFrame(listOf(regular, regular))
    val response = "$MODEL_CATALOG_RPC malformed\n$shortOnly\n$valid"
    check(parseGuestModelCatalog(response).single().id == "local-model")
    return 1
}

private fun checkCatalogErrors(): Int {
    val cases = listOf(
        "\u0085" to "empty response",
        "other record" to "was not found",
        "$MODEL_CATALOG_RPC malformed" to "no valid envelope",
        catalogFrame(emptyList()) to "no usable catalog")
    for ((input, expected) in cases) {
        val failure = runCatching { parseGuestModelCatalog(input) }.exceptionOrNull()
        check(failure is ProtocolMismatch && expected in failure.message.orEmpty())
    }
    return cases.size
}

private fun checkCatalogRefusalPrecedence(): Int {
    val good = catalogFrame(listOf(catalogRecord("a-model", "short", "Local Model")))
    val limited = runCatching { parseGuestModelCatalog("$good\nBardErrorInfo [1037]") }.exceptionOrNull()
    val refused = runCatching { parseGuestModelCatalog("BardErrorInfo [1060]\n$good") }.exceptionOrNull()
    check(limited is UsageLimitExceeded)
    check(refused is TemporarilyBlocked)
    return 2
}

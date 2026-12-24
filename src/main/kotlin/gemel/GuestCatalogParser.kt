package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import java.util.Locale

private const val GUEST_CATALOG_DEPTH = 8
private const val GUEST_CATALOG_MIN_FIELDS = 12
private const val GUEST_CATALOG_MIN_STRING_FIELDS = 3

internal const val MODEL_CATALOG_RPC = "otAQ7b"

internal fun parseGuestModelCatalog(raw: String): List<Model> {
    // Service rejection wins even if the same body contains a usable catalog frame.
    detectError(raw)
    var sawCatalogRpc = false
    var decodedCatalogFrame = false
    for (line in raw.lineSequence().filter { MODEL_CATALOG_RPC in it }) {
        sawCatalogRpc = true
        val inner = decodeCatalogEnvelope(line) ?: continue
        decodedCatalogFrame = true
        val result = catalog(inner)
        if (result.isNotEmpty()) return result
    }
    val detail = when {
        decodedCatalogFrame -> "RPC $MODEL_CATALOG_RPC has no usable catalog"
        sawCatalogRpc -> "RPC $MODEL_CATALOG_RPC returned no valid envelope"
        raw.all(::isWireSpace) -> "empty response for RPC $MODEL_CATALOG_RPC"
        else -> "RPC $MODEL_CATALOG_RPC was not found in response"
    }
    throw ProtocolMismatch("model_catalog", detail)
}

private fun decodeCatalogEnvelope(line: String): JsonElement? =
    try {
        parseStrictTextJson(line).at(0).at(2).str()
            ?.takeIf(String::isNotEmpty)
            ?.let(::parseStrictTextJson)
            ?.takeUnless(JsonElement::isJsonNull)
    } catch (_: JsonParseException) {
        null
    }

private fun catalog(root: JsonElement): List<Model> {
    val seen = mutableSetOf<Triple<String, String, Int>>()
    val result = mutableListOf<Model>()
    fun walk(value: JsonElement, depth: Int = 0) {
        if (depth > GUEST_CATALOG_DEPTH || value !is JsonArray) return
        catalogModel(value, seen)?.let(result::add)
        value.forEach { walk(it, depth + 1) }
    }
    walk(root)
    return result
}

private const val CATALOG_MIN_LABEL_CHARS = 2
private const val CATALOG_PRIMARY_LABEL_INDEX = 11
private const val CATALOG_FIRST_FALLBACK_LABEL_INDEX = 3
private const val CATALOG_SECOND_FALLBACK_LABEL_INDEX = 4
private const val CATALOG_THIRD_FALLBACK_LABEL_INDEX = 5
private const val CATALOG_PRIMARY_MODE_INDEX = 17
private const val CATALOG_FIRST_FALLBACK_MODE_INDEX = 16
private const val CATALOG_SECOND_FALLBACK_MODE_INDEX = 18
private val catalogLabelIndexes =
    listOf(
        CATALOG_PRIMARY_LABEL_INDEX,
        CATALOG_FIRST_FALLBACK_LABEL_INDEX,
        CATALOG_SECOND_FALLBACK_LABEL_INDEX,
        CATALOG_THIRD_FALLBACK_LABEL_INDEX,
    )
private val catalogModeIndexes =
    listOf(
        CATALOG_PRIMARY_MODE_INDEX,
        CATALOG_FIRST_FALLBACK_MODE_INDEX,
        CATALOG_SECOND_FALLBACK_MODE_INDEX,
    )
private val invalidCatalogSlugChars = Regex("[^a-z0-9._\\-]+")
private val duplicateCatalogSlugHyphens = Regex("-+")

private fun catalogModel(row: JsonArray, seen: MutableSet<Triple<String, String, Int>>): Model? {
    if (row.size() < GUEST_CATALOG_MIN_FIELDS) return null
    val id = row.at(0).str()
    val short = row.at(1).str()
    return if (!id.isNullOrEmpty() && short != null && catalogHasLabels(row)) {
        buildCatalogModel(row, id, short, seen)
    } else null
}

private fun buildCatalogModel(
    row: JsonArray, id: String, short: String, seen: MutableSet<Triple<String, String, Int>>
): Model? {
    val label =
        catalogLabelIndexes.firstNotNullOfOrNull { row.at(it).str()?.takeIf(String::isNotEmpty) }
            ?: short
    val mode = catalogModeIndexes.firstNotNullOfOrNull { row.at(it).int() }
    return if (label.isNotEmpty() && mode != null && seen.add(Triple(id, label, mode))) {
        val slug =
            label
                .trim(::isWireSpace)
                .lowercase(Locale.ROOT)
                .replace(' ', '-')
                .replace(invalidCatalogSlugChars, "-")
                .replace(duplicateCatalogSlugHyphens, "-")
                .trim('-')
        Model(slug, mode, row.at(2).str().orEmpty(), label, short, id)
    } else null
}

private fun catalogHasLabels(row: JsonArray): Boolean =
    row.count { it.str() != null } >= GUEST_CATALOG_MIN_STRING_FIELDS &&
        row.any { it.str()?.let { label -> label.codePointCount(0, label.length) >= CATALOG_MIN_LABEL_CHARS } == true }

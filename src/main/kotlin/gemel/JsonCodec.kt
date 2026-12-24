package gemel

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSyntaxException
import com.google.gson.Strictness

internal val gson =
    GsonBuilder().disableHtmlEscaping().serializeNulls().setStrictness(Strictness.STRICT).create()

internal fun json(value: Any?): String = gson.toJson(value)

internal fun element(value: Any?): JsonElement = gson.toJsonTree(value)

internal fun parse(s: String): JsonElement =
    gson.fromJson(s, JsonElement::class.java) ?: JsonNull.INSTANCE

internal fun parseStrictTextJson(text: String): JsonElement {
    // This input is already decoded text, not bytes that can carry an encoding marker.
    if (text.isBlank() || text.firstOrNull() == '\uFEFF') throw JsonSyntaxException("invalid JSON text document")
    return parse(text)
}

internal fun JsonElement?.str(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.asString

internal fun JsonElement?.arr(): List<JsonElement> = (this as? JsonArray)?.asList() ?: emptyList()

internal fun JsonElement?.prop(name: String): JsonElement? = (this as? JsonObject)?.get(name)

internal fun JsonElement?.at(i: Int): JsonElement? = arr().getOrNull(i)

internal fun JsonElement?.int(): Int? =
    (this as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toIntOrNull()

internal fun JsonElement?.bool(): Boolean? =
    (this as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean

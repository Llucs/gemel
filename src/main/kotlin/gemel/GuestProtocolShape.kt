package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

private const val MAX_GUEST_SHAPE_DEPTH = 6
private const val GUEST_SHAPE_ARRAY_SAMPLE = 8
private const val GUEST_SHAPE_OBJECT_SAMPLE = 32
private const val GUEST_SIGNATURE_EVENT_SAMPLE = 5
private const val GUEST_SIGNATURE_PART_SAMPLE = 4

private fun guestShape(value: JsonElement?, depth: Int = 0): Any =
    when {
        depth > MAX_GUEST_SHAPE_DEPTH -> "..."
        value == null || value.isJsonNull -> "NoneType"
        value is JsonArray ->
            listOf(
                "list",
                value.size(),
                value.take(GUEST_SHAPE_ARRAY_SAMPLE).map { guestShape(it, depth + 1) },
            )
        value is JsonObject ->
            mapOf("dict" to value.keySet().sortedWith(codePointOrder).take(GUEST_SHAPE_OBJECT_SAMPLE))
        value.str() != null -> "str"
        value.bool() != null -> "bool"
        (value as? JsonPrimitive)?.isNumber == true ->
            if (value.asString.any { it in ".eE" }) "float" else "int"
        else -> "object"
    }

internal fun guestSignature(event: JsonElement): Map<String, Any> {
    if (event !is JsonArray) return mapOf("event" to guestShape(event))
    val positions =
        mapOf(
            "event_1_pair" to (event.at(1).arr().size >= 2),
            "event_4_parts" to (event.at(FRAME_CANDIDATES_INDEX) is JsonArray),
            "event_42_string" to (event.at(FRAME_BACKEND_MODEL_INDEX).str() != null),
        )
    return mapOf(
        "event_len" to event.size(),
        "event_types" to event.take(GUEST_SIGNATURE_EVENT_SAMPLE).map { guestShape(it) },
        "part_shapes" to
            event.at(FRAME_CANDIDATES_INDEX).arr().take(GUEST_SIGNATURE_PART_SAMPLE).map {
                guestShape(it)
            },
        "known_positions" to positions,
    )
}

internal fun classifyGuestSignature(
    previous: Map<String, Any>?,
    current: Map<String, Any>,
): String =
    when {
        previous == null -> "baseline"
        previous == current -> "unchanged"
        hasRequiredGuestPositions(current) -> "compatible"
        else -> "incompatible"
    }

private fun hasRequiredGuestPositions(signature: Map<String, Any>): Boolean {
    val known = signature["known_positions"] as? Map<*, *>
    return known?.get("event_1_pair") == true && known["event_4_parts"] == true
}

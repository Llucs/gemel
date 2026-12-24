package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonNull

internal fun checkStreamMetadataBoundaries(): Int =
    checkBoundedShape() + checkBackendAndCitationWhitespace() +
        checkCandidateMetadataReplacement() + checkProtocolError()

private fun checkBoundedShape(): Int {
    val shape = guestSignature(parse("""{"\uD800\uDC00":true,"\uE000":false}"""))
    check(shape["event"] == mapOf("dict" to listOf("\uE000", "\uD800\uDC00")))
    val properties = (1..40).associate { "key-${it.toString().padStart(2, '0')}" to it }
    val cappedKeys = (guestSignature(element(properties))["event"] as Map<*, *>)["dict"] as List<*>
    check(cappedKeys == properties.keys.take(32))
    val stable = guestSignature(parse("""[null,["c","r"],null,null,[["rc_1",["x"]]]]"""))
    val compatible = guestSignature(parse("""[null,["c","r"],null,null,[["rc_1",["x"]]],true]"""))
    val incompatible = guestSignature(parse("[]"))
    check(classifyGuestSignature(null, stable) == "baseline")
    check(classifyGuestSignature(stable, stable) == "unchanged")
    check(classifyGuestSignature(stable, compatible) == "compatible")
    check(classifyGuestSignature(stable, incompatible) == "incompatible")
    return 6
}

private fun checkBackendAndCitationWhitespace(): Int {
    val parts = parse("""[["rc_one",["Text"],[["https://one.invalid/","\u0085"],
        ["https://one.invalid/"," Valid title "],["https://one.invalid/","Duplicate"]]]]""").asJsonArray
    val model = parseGuestResponse(metadataFrame(parts, "\u0085Model\u0085"), "auto")
    check(model.backendModel == "Model")
    check(model.selected?.citations == listOf(Citation("https://one.invalid/", " Valid title ")))
    val fallback = parseGuestResponse(metadataFrame(parts, "\u0085\u202f"), "auto")
    check(fallback.backendModel == "auto")
    return 3
}

private fun checkCandidateMetadataReplacement(): Int {
    val first = parse("""[
        ["rc_1",["One"],[["https://first.invalid/","First"],["https://first.invalid/","Duplicate"]],[2]],
        ["rc_2",["Two"],[["https://second.invalid/","Second"]],[0]]
    ]""").asJsonArray
    val next = parse("""[["rc_1",["One revised"],[["https://third.invalid/","Replacement"]],[0]],
        ["rc_2",["Two revised"],[],[2]]]""").asJsonArray
    val frames = metadataFrame(first, "Model") + "\n" + metadataFrame(next, "\u0085")
    val result = parseGuestResponse(frames, "auto")
    check(result.backendModel == "Model" && result.selected?.rcid == "rc_2")
    check(result.candidates.map { it.text } == listOf("One revised", "Two revised"))
    check(result.candidates.all { it.done })
    check(result.candidates[0].citations == listOf(Citation("https://third.invalid/", "Replacement")))
    check(result.candidates[1].citations == listOf(Citation("https://second.invalid/", "Second")))
    return 5
}

private fun metadataFrame(parts: JsonArray, model: String): String {
    val fields = JsonArray().apply {
        add(JsonNull.INSTANCE)
        add(element(listOf("c", "r")))
        add(JsonNull.INSTANCE)
        add(JsonNull.INSTANCE)
        add(parts)
        while (size() < FRAME_BACKEND_MODEL_INDEX) add(JsonNull.INSTANCE)
        add(model)
    }
    return json(listOf(listOf("wrb.fr", null, fields.toString())))
}

private fun checkProtocolError(): Int {
    val invalid = ProtocolMismatch("synthetic", "malformed input")
    check(invalid.operation == "synthetic" && invalid.classification == "incompatible")
    check(invalid.message == "synthetic protocol incompatible: malformed input")
    val alternate = ProtocolMismatch("synthetic", "bad document", "example")
    check(alternate.classification == "example" && alternate.message == "synthetic protocol example: bad document")
    return 3
}

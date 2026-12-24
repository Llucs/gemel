package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import java.net.URI

private val bardError = Regex("BardErrorInfo\\s*\\[(\\d+)\\]")

internal fun detectError(line: String) {
    val code = bardError.find(line)?.groupValues?.get(1)?.trimStart('0')?.ifEmpty { "0" } ?: return
    throw when (code) {
        "1037" -> UsageLimitExceeded("Gemini usage limit exceeded (1037)")
        "1060" -> TemporarilyBlocked("IP temporarily blocked by Google (1060)")
        "1050",
        "1052" -> RequestFailed("Gemini rejected model/request ($code)")
        else -> RequestFailed("Gemini upstream rejected request (BardErrorInfo $code)")
    }
}

private val codeBlock =
    Regex(
        "```(?:python|javascript|text)\\?code_(?:reference|stdout)&code_event_index=\\d+\\n.*?```\\n?",
        RegexOption.DOT_MATCHES_ALL)
internal const val FRAME_CANDIDATES_INDEX = 4
private const val MIN_ENVELOPE_CHARS = 20
internal const val FRAME_BACKEND_MODEL_INDEX = 42
private const val MAX_METADATA_SEARCH_DEPTH = 32
private const val CANDIDATE_IMAGES_INDEX = 12
private const val THOUGHT_SEARCH_DEPTH = 4
private val imageHosts = listOf("gstatic.com", "googleusercontent.com", "ggpht.com")

internal class StreamState(
    turn: Turn,
    private val requested: String,
    private val delta: ((String) -> Unit)?,
    private val diagnostics: Boolean = false
) {
    private data class Partial(
        var text: String = "",
        var thoughts: String = "",
        var done: Boolean = false,
        var citations: List<Citation> = emptyList(),
        var images: List<String> = emptyList()
    )

    private var cid = turn.cid
    private var rid = turn.rid
    private var rcid = turn.rcid
    private var backend = ""
    private val parts = linkedMapOf<String, Partial>()
    private val previous = mutableMapOf<String, String>()
    var events = 0
        private set

    var rejected = 0
        private set

    private var unknownParts = 0
    private var signature: Map<String, Any>? = null
    private var classification = "baseline"

    fun snapshot(): Map<String, Any?> =
        mapOf(
            "signature" to signature,
            "classification" to classification,
            "event_count" to events,
            "unknown_part_count" to unknownParts)

    fun summary(): Map<String, Any?> =
        when {
            parts.isEmpty() && rejected > 0 ->
                mapOf(
                    "operation" to "StreamGenerate",
                    "stage" to "decode",
                    "classification" to "incompatible",
                    "rejected_frames" to rejected)
            classification == "incompatible" ->
                mapOf(
                    "operation" to "StreamGenerate",
                    "stage" to "signature",
                    "classification" to classification,
                    "signature" to signature)
            else ->
                mapOf(
                    "operation" to "StreamGenerate",
                    "stage" to "response",
                    "classification" to classification,
                    "signature" to signature,
                    "event_count" to events,
                    "unknown_part_count" to unknownParts) +
                    if (diagnostics && rejected != 0) mapOf("rejected_frames" to rejected) else emptyMap()
        }

    private fun nested(v: JsonElement, depth: Int): String? =
        if (depth < 0) null
        else v.str()?.takeIf { it.isNotEmpty() } ?: v.arr().firstNotNullOfOrNull { nested(it, depth - 1) }

    fun consume(line: String, strict: Boolean = false) {
        if (line.length < MIN_ENVELOPE_CHARS || !line.contains("\"wrb.fr\"")) {
            detectError(line)
            return
        }
        val event = runCatching { parse(line).at(0).at(2).str()?.let(::parse) }.getOrNull()
        if (event is JsonArray) {
            val frames = candidateFrames(event)
            if (frames.isEmpty()) {
                invalidFrame(strict, "event contains no usable parts container")
            } else {
                recordFrame(event)
                frames.forEach(::recordCandidate)
            }
        } else {
            detectError(line)
            invalidFrame(strict, "invalid wrb.fr envelope")
        }
    }

    private fun invalidFrame(strict: Boolean, detail: String) {
        rejected++
        if (strict) throw ProtocolMismatch("StreamGenerate", detail)
    }

    private fun recordFrame(event: JsonArray) {
        events++
        val observed = guestSignature(event)
        val baseline = signature
        if (baseline == null) {
            signature = observed
        } else if (baseline != observed) {
            // Compare every event with the first accepted shape.
            classification = classifyGuestSignature(baseline, observed)
        }
        val identifiers = event.at(1)
        if (identifiers.arr().size >= 2) {
            cid = identifiers.at(0).str()?.takeIf(String::isNotEmpty) ?: cid
            rid = identifiers.at(1).str()?.takeIf(String::isNotEmpty) ?: rid
        }
        backend =
            event.at(FRAME_BACKEND_MODEL_INDEX).str()?.trim(::isWireSpace)?.takeIf(String::isNotEmpty) ?: backend
    }

    private fun recordCandidate(part: JsonElement) {
        val values = part.arr()
        if (values.isEmpty()) {
            unknownParts++
            return
        }
        val id = part.at(0).str()?.takeIf { it.startsWith("rc_") }
        val key = id ?: parts.keys.lastOrNull() ?: "__default__"
        val candidate = parts.getOrPut(key) { Partial() }
        if (id != null) rcid = id
        recordText(candidate, part.at(1), id ?: "__default__")

        val metadata = values.drop(2)
        if (candidate.thoughts.isEmpty()) {
            candidate.thoughts =
                metadata
                    .filterIsInstance<JsonArray>()
                    .firstNotNullOfOrNull { field ->
                        nested(field, THOUGHT_SEARCH_DEPTH)?.takeIf { it != candidate.text }
                    }
                    .orEmpty()
        }
        val citations = citationsIn(part.at(2))
        val images = (part.at(CANDIDATE_IMAGES_INDEX) as? JsonArray)?.let(::imagesIn).orEmpty()
        if (citations.isNotEmpty()) candidate.citations = citations
        if (images.isNotEmpty()) candidate.images = images
        if (metadata.any(::isComplete)) candidate.done = true
    }

    private fun recordText(candidate: Partial, input: JsonElement?, deltaKey: String) {
        for (value in input.arr().mapNotNull { it.str()?.takeIf(String::isNotEmpty) }) {
            candidate.text = value
            val old = previous.put(deltaKey, value).orEmpty()
            value.removePrefix(old).replace(codeBlock, "").takeIf(String::isNotEmpty)?.let { delta?.invoke(it) }
        }
    }

    fun finish(requireFrames: Boolean = false): ModelOutput {
        verifyUsableResponse(requireFrames)
        val candidates =
            parts.entries.mapIndexed { index, (id, part) ->
                Candidate(
                    rcid = id,
                    index = index,
                    text = part.text.replace(codeBlock, "").trim(),
                    thoughts = part.thoughts,
                    done = part.done,
                    citations = part.citations,
                    images = part.images,
                    artifacts = richArtifacts(part.text),
                )
            }
        val chosen = candidates.indexOfFirst { it.rcid == rcid }.coerceAtLeast(0)
        val actual = backend.ifEmpty { requested }
        return ModelOutput(
            cid, rid, rcid.ifEmpty { candidates.first().rcid }, actual, candidates, chosen, requested, actual)
    }

    private fun verifyUsableResponse(requireFrames: Boolean) {
        if (parts.isEmpty()) {
            throw when {
                rejected > 0 && delta != null ->
                    ProtocolMismatch("StreamGenerate", "$rejected response frame(s) could not be decoded")
                requireFrames -> ProtocolMismatch("StreamGenerate", "no usable response frames")
                else -> RequestFailed("Empty response from Gemini")
            }
        }
        if (classification == "incompatible")
            throw ProtocolMismatch("StreamGenerate", "required event positions changed")
    }
}

private fun candidateFrames(event: JsonArray): List<JsonElement> {
    val expected = event.at(FRAME_CANDIDATES_INDEX).arr()
    if (expected.any { it is JsonArray }) return expected

    // Prefer the first container if several have the same number of plausible candidates.
    var best: List<JsonElement> = emptyList()
    var bestCount = 0
    for (item in event) {
        val container = item.arr()
        val count = container.count { candidate ->
            val values = candidate.arr()
            values.isNotEmpty() && (candidate.at(0).str() != null || values.size > 1)
        }
        if (count > bestCount) {
            best = container
            bestCount = count
        }
    }
    return best
}

private fun isComplete(info: JsonElement): Boolean {
    val flag = info.at(0) as? JsonPrimitive
    return flag?.isNumber == true && flag.asDouble == 2.0
}

private fun citationsIn(root: JsonElement?): List<Citation> {
    val citations = mutableListOf<Citation>()
    fun visit(value: JsonElement?, depth: Int) {
        if (depth > MAX_METADATA_SEARCH_DEPTH) return
        val url = value.at(0).str()
        val title = value.at(1).str()
        if (url?.startsWith("http") == true && title != null && title.any { !isWireSpace(it) }) {
            citations += Citation(url, title)
        } else {
            value.arr().forEach { visit(it, depth + 1) }
        }
    }
    visit(root, 0)
    return if (citations.isEmpty()) emptyList() else citations.distinctBy { it.url }
}

private fun imagesIn(root: JsonArray): List<String> {
    val images = mutableListOf<String>()
    fun visit(value: JsonElement?, depth: Int) {
        if (depth > MAX_METADATA_SEARCH_DEPTH) return
        val url = value.str()
        if (url?.startsWith("https://") == true && isImageHost(url)) images += url
        value.arr().forEach { visit(it, depth + 1) }
    }
    visit(root, 0)
    return if (images.isEmpty()) emptyList() else images.distinct()
}

private fun isImageHost(url: String): Boolean {
    val host = runCatching { URI(url).host }.getOrNull() ?: return false
    return imageHosts.any { host == it || host.endsWith(".$it") }
}

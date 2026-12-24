package gemel

private const val GROUP_TAG = "ElicitationsGroup"
private const val CHILD_TAG = "Elicitation"
private const val MAX_SCAN_CHARS = 200_000
private const val MAX_GROUP_CHARS = 8192
private const val MAX_GROUPS = 16
private const val MAX_SUGGESTIONS = 16
private const val MAX_LABEL_CHARS = 200
private const val MAX_QUERY_CHARS = 2000

private val rawOpen = "<$GROUP_TAG"
private val escapedOpen = "&lt;$GROUP_TAG"
private val groupStart = Regex("(?:<|&lt;)$GROUP_TAG(?=[\\s>]|&gt;|&(?:g(?:t)?)?$|$)", RegexOption.IGNORE_CASE)
private val rawClose = Regex("</$GROUP_TAG\\s*>", RegexOption.IGNORE_CASE)
private val escapedClose = Regex("&lt;/$GROUP_TAG\\s*&gt;", RegexOption.IGNORE_CASE)
private val groupHead = Regex(
    "<$GROUP_TAG(?:\\s+message\\s*=\\s*(?:'(?<single>[^'<]*)'|\"(?<double>[^\"<]*)\"))?\\s*>",
    RegexOption.IGNORE_CASE,
)
private val childHead = Regex("<$CHILD_TAG(?=\\s)", RegexOption.IGNORE_CASE)
private val attribute = Regex(
    "\\s+(?<name>label|query)\\s*=\\s*(?:'(?<single>[^'<]*)'|\"(?<double>[^\"<]*)\")",
    RegexOption.IGNORE_CASE,
)
private val selfClose = Regex("\\s*/>")
private val transportEntity = Regex("&(?:lt|gt|quot|apos|#39|amp);", RegexOption.IGNORE_CASE)

/**
 * Display-only projection. Raw responses and deltas are unchanged.
 * @param text The complete raw answer or cumulative raw stream so far, not an individual delta.
 * @param streaming Hold a possible group at the end for now. Pass `false` for final or failed streams.
 * @return Plain display text with recognized groups omitted. Other content is left as text.
 */
fun suggestionDisplayText(text: String, streaming: Boolean = false): String {
    val scan = scanGroups(text, streaming)
    if (scan.groups.isEmpty() && scan.end == text.length) return text
    return buildString {
        var from = 0
        for (group in scan.groups) {
            append(text, from, group.start)
            from = group.end
        }
        append(text, from, scan.end)
    }
}

@JvmSynthetic
internal fun suggestionArtifacts(text: String): List<Map<String, Any?>> =
    scanGroups(text, false).groups.map { it.artifact }

private data class Group(val start: Int, val end: Int, val artifact: Map<String, Any?>)
private data class Scan(val groups: List<Group>, val end: Int)

private fun scanGroups(text: String, streaming: Boolean): Scan {
    return if (text.length > MAX_SCAN_CHARS) Scan(emptyList(), text.length) else scanBoundedGroups(text, streaming)
}

private fun scanBoundedGroups(text: String, streaming: Boolean): Scan {
    val groups = mutableListOf<Group>()
    var cursor = 0
    var end = text.length
    while (cursor < text.length && groups.size < MAX_GROUPS) {
        val start = groupStart.find(text, cursor)?.range?.first ?: break
        val escaped = text[start] == '&'
        val closing = closingTag(text, start, escaped)
        if (closing == null) {
            end = unfinishedGroupEnd(text, start, streaming)
            cursor = text.length
        } else {
            cursor = closing.range.last + 1
            val group = readBoundedGroup(text, start, closing, escaped)
            if (group != null) groups.add(group)
        }
    }
    end = minOf(end, previewEnd(text, cursor, streaming, groups.size))
    return Scan(groups, end)
}

private fun readBoundedGroup(text: String, start: Int, closing: MatchResult, escaped: Boolean): Group? {
    val end = closing.range.last + 1
    if (end - start > MAX_GROUP_CHARS) return null
    val body = text.substring(start, closing.range.first)
    return SuggestionGroupParser.parse(if (escaped) unescapeTransport(body) else body)?.let { Group(start, end, it) }
}

private fun unfinishedGroupEnd(text: String, start: Int, streaming: Boolean): Int =
    if (streaming && text.length - start <= MAX_GROUP_CHARS) start else text.length

private fun previewEnd(text: String, cursor: Int, streaming: Boolean, count: Int): Int =
    if (streaming && count < MAX_GROUPS) partialEnd(text, cursor) else text.length

private fun closingTag(text: String, start: Int, escaped: Boolean): MatchResult? =
    if (escaped) escapedClose.find(text, start + escapedOpen.length) else rawClose.find(text, start + rawOpen.length)

private fun partialEnd(text: String, from: Int): Int {
    for (size in minOf(text.length - from, escapedOpen.length - 1) downTo 1) {
        val start = text.length - size
        if (rawOpen.regionMatches(0, text, start, size, true) || escapedOpen.regionMatches(0, text, start, size, true))
            return start
    }
    return text.length
}

private fun unescapeTransport(text: String): String = transportEntity.replace(text) {
    when (it.value.lowercase()) {
        "&lt;" -> "<"
        "&gt;" -> ">"
        "&quot;" -> "\""
        "&apos;", "&#39;" -> "'"
        else -> "&"
    }
}

private object SuggestionGroupParser {
    fun parse(body: String): Map<String, Any?>? {
        val head = groupHead.matchAt(body, 0) ?: return null
        val message = message(head)
        return if (message == null) null else readChildren(body, head.range.last + 1)?.let { suggestions ->
            mapOf("type" to "elicitation_group", "message" to message, "suggestions" to suggestions)
        }
    }

    private fun message(head: MatchResult): String? {
        val raw = quotedValue(head)
        return if (raw == null) "" else field(raw, MAX_QUERY_CHARS)
    }

    private fun readChildren(body: String, start: Int): List<Map<String, String>>? {
        val suggestions = mutableListOf<Map<String, String>>()
        var index = nextToken(body, start)
        while (index < body.length && suggestions.size < MAX_SUGGESTIONS) {
            val child = readSuggestion(body, index) ?: return null
            suggestions.add(child.first)
            index = nextToken(body, child.second)
        }
        return suggestions.takeIf { it.isNotEmpty() && index == body.length }
    }

    private fun nextToken(text: String, start: Int): Int {
        var index = start
        while (index < text.length && text[index].isWhitespace()) index++
        return index
    }

    private fun readSuggestion(body: String, start: Int): Pair<Map<String, String>, Int>? =
        childHead.matchAt(body, start)?.let { head ->
            readAttributes(body, head.range.last + 1)
        }

    private fun readAttributes(body: String, start: Int): Pair<Map<String, String>, Int>? {
        val first = attribute.matchAt(body, start)
        val second = first?.let { attribute.matchAt(body, it.range.last + 1) }
        val end = second?.let { selfClose.matchAt(body, it.range.last + 1) }
        if (first == null || second == null || end == null) return null
        return suggestionFields(first, second)?.let { it to (end.range.last + 1) }
    }

    private fun suggestionFields(first: MatchResult, second: MatchResult): Map<String, String>? {
        val attributes = listOf(first, second).associate { match ->
            match.groups["name"]?.value?.lowercase() to quotedValue(match)
        }
        val label = attributes["label"]?.let { field(it, MAX_LABEL_CHARS) }
        val query = attributes["query"]?.let { field(it, MAX_QUERY_CHARS) }
        return if (label == null || query == null) null else mapOf("label" to label, "query" to query)
    }

    private fun quotedValue(match: MatchResult): String? =
        match.groups["single"]?.value ?: match.groups["double"]?.value

    private fun field(raw: String, limit: Int): String? {
        val value = decodeRichAttribute(raw).trim()
        return value.takeIf {
            it.isNotEmpty() && it.length <= limit && it.none { c -> c.isISOControl() && !c.isWhitespace() }
        }
    }
}

package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import java.io.StringReader
import java.net.IDN
import java.net.URI
import java.util.Locale

/**
 * Inert metadata extracted from a model response.
 *
 * @property artifacts Parsed objects, identified by a `type` field. See the behavior guide for suggestions.
 * @property issues Bounded diagnostic entries for recognized markup problems; this is not an HTML validity report.
 */
data class RichContent(val artifacts: List<Map<String, Any?>>, val issues: List<Map<String, String>>)

private val tags = setOf("image", "templatewidget", "generatewidget", "followup")
// The alternatives have distinct starts. Consume whole runs without recursive
// backtracking so a long valid caption does not exhaust the JVM stack.
private const val TAG_TAIL = "(?:[^>\"']++|\"[^\"]*+\"|'[^']*+')*+"
private val markup = Regex("(?s)<!--.*?-->|<![^>]*>|<(/?)([A-Za-z][A-Za-z0-9_:-]*)(?=[\\s/>])($TAG_TAIL)>")
private val attributes = Regex("([^\\s=/<>]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?")
private val rawTextEnd =
    listOf("script", "style").associateWith { tag ->
        Regex("</$tag(?=[\\t\\n\\r\\u000c />])$TAG_TAIL>", RegexOption.IGNORE_CASE)
    }
// Match protocol whitespace and end a widget line only at LF.
private const val WIDGET_SPACE = "[\\p{javaWhitespace}\\p{Z}\\u0085]"
private const val MARKDOWN_FENCE = "```"
private const val JSON_FENCE_LANGUAGE = "json"
private val skillsPattern = Regex("<skills>$WIDGET_SPACE*([^<]*)</skills>", RegexOption.IGNORE_CASE)
private val mappingPattern =
    Regex("([xy])-axis$WIDGET_SPACE+maps$WIDGET_SPACE+to$WIDGET_SPACE+['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE)
private val ideaPattern = Regex("(?:\\*\\*Idea:\\*\\*|Idea:)$WIDGET_SPACE*([^\\n]+)", RegexOption.IGNORE_CASE)
private val visualPattern =
    Regex("(?:\\*\\*Visual type:\\*\\*|Visual type:)$WIDGET_SPACE*([^\\n]+)", RegexOption.IGNORE_CASE)

private fun unfenceJson(body: String): String {
    val fenceSize = MARKDOWN_FENCE.length
    if (body.length < fenceSize + fenceSize || !body.startsWith(MARKDOWN_FENCE) || !body.endsWith(MARKDOWN_FENCE))
        return body
    val fencedBody = body.substring(fenceSize, body.length - fenceSize)
    val payload =
        if (fencedBody.startsWith(JSON_FENCE_LANGUAGE, ignoreCase = true)) fencedBody.drop(JSON_FENCE_LANGUAGE.length)
        else fencedBody
    return payload.trim(::isWireSpace)
}

private const val ASCII_MAX = 0x7F
private const val MAX_IRI_PORT = 65_535

private fun isRichImageUrl(source: String): Boolean {
    val uri = runCatching { URI(source) }.getOrNull() ?: return false
    val supportedScheme = uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https")
    return supportedScheme && (uri.host != null || uri.rawAuthority?.let(::hasValidInternationalHost) == true)
}

private fun hasValidInternationalHost(authority: String): Boolean {
    // URI.getHost does not accept internationalized names. Validate an ASCII host
    // separately without rewriting the artifact's source or fetching anything.
    if ('@' in authority || '%' in authority) return false
    val hostname = authority.substringBefore(':')
    return hostname.any { it.code > ASCII_MAX } && hasValidInternationalPort(authority) && canConvertHost(hostname)
}

private fun canConvertHost(hostname: String): Boolean =
    runCatching {
        val ascii = IDN.toASCII(hostname, IDN.USE_STD3_ASCII_RULES)
        URI("https://$ascii").host != null
    }.getOrDefault(false)

private fun hasValidInternationalPort(authority: String): Boolean {
    if (':' !in authority) return true
    val port = authority.substringAfter(':', "")
    return port.isNotEmpty() && port.all { it in '0'..'9' } && port.toIntOrNull() in 1..MAX_IRI_PORT
}

private const val MAX_RICH_ARTIFACTS = 64
private const val MAX_RICH_ISSUES = 32
private const val MAX_RICH_DEPTH = 32
private const val MAX_RICH_DIAGNOSTIC_CHARS = 180

private class RichFrame(val tag: String, val attrs: Map<String, String>) {
    val body = StringBuilder()

    private fun get(key: String) = attrs[key].orEmpty()

    private fun artifact(values: Map<String, Any?>, vararg used: String): Map<String, Any?> {
        val extra = attrs - used.toSet()
        return if (extra.isEmpty()) values else values + ("attributes" to extra)
    }

    fun finish(issue: (String, String) -> Unit): Map<String, Any?>? =
        when (tag) {
            "image" -> image()
            "followup" ->
                artifact(
                    mapOf("type" to "follow_up", "label" to get("label"), "query" to get("query")), "label", "query")
            "templatewidget" -> templateWidget(body.toString().trim(::isWireSpace))
            "generatewidget" -> generatedWidget(body.toString().trim(::isWireSpace), issue)
            else -> null
        }

    private fun image(): Map<String, Any?> {
        val source = get("src")
        val type =
            when {
                source.isEmpty() -> "missing"
                isRichImageUrl(source) -> "url"
                source.startsWith("image_agent_tag_") -> "internal_id"
                else -> "reference"
            }
        return artifact(
            mapOf(
                "type" to "image",
                "alt" to get("alt"),
                "caption" to get("caption"),
                "source_id" to source,
                "source_kind" to type),
            "src",
            "alt",
            "caption")
    }

    private fun templateWidget(body: String): Map<String, Any?> {
        require(body.isNotEmpty()) { "missing JSON body" }
        val value = parse(unfenceJson(body))
        require(value is JsonObject) { "TemplateWidget JSON must be an object" }
        val template = attrs["templatename"] ?: get("template")
        if (template.equals("checklist", true)) {
            val items = value.prop("items")
            require(items is JsonArray) { "checklist.items must be an array" }
            items.forEach { item ->
                require(item.prop("id").str() != null && item.prop("label").str() != null) {
                    "checklist items require string id and label"
                }
                require(item.prop("checked") == null || item.prop("checked").bool() != null) {
                    "checklist item checked must be boolean"
                }
            }
        }
        return artifact(
            mapOf(
                "type" to "template_widget",
                "template" to template,
                "title" to (attrs["header_title"] ?: get("headertitle")),
                "placeholder_id" to get("component_placeholder_id"),
                "data" to value),
            "header_title",
            "headertitle",
            "templatename",
            "template",
            "component_placeholder_id")
    }

    private fun generatedWidget(body: String, issue: (String, String) -> Unit): Map<String, Any?> {
        val marker = body.indexOf("Initial values:")
        val bracket = if (marker == -1) -1 else body.indexOf('[', marker + "Initial values:".length)
        val initial =
            if (bracket == -1) null
            else
                runCatching {
                        JsonReader(StringReader(body.substring(bracket))).use { input ->
                            input.strictness = Strictness.STRICT
                            gson.getAdapter(JsonArray::class.java).read(input)
                        }
                    }
                    .getOrNull()
        if (marker != -1 && initial == null) issue("invalid", "GenerateWidget Initial values is not valid JSON")
        val spec =
            mapOf(
                "idea" to ideaPattern.find(body)?.groupValues?.get(1)?.trim().orEmpty(),
                "visual_type" to
                    visualPattern.find(body)?.groupValues?.get(1)?.trim()?.lowercase(Locale.ROOT).orEmpty(),
                "data" to (initial ?: JsonArray()),
                "mapping" to
                    mappingPattern.findAll(body).associate {
                        it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2]
                    })
        return artifact(
            mapOf(
                "type" to "generated_widget",
                "widget_type" to get("type"),
                "placeholder_id" to get("component_placeholder_id"),
                "height" to get("height"),
                "skills" to skillsPattern.findAll(body).map { it.groupValues[1] }.toList(),
                "specification" to spec),
            "component_placeholder_id",
            "height",
            "type")
    }
}

private val bodyEntity =
    Regex("&(?:[A-Za-z][-.A-Za-z0-9]*(?=[^A-Za-z0-9])|#(?:[0-9]+|[xX][0-9A-Fa-f]+)(?=[^0-9A-Fa-f]));?")

private fun normalizeBodyEntities(value: String, beforeMarkup: Boolean): String {
    if ('&' !in value) return value
    // A following '<' delimits an entity even if its semicolon was omitted.
    val bounded = if (beforeMarkup) "$value<" else value
    val normalized = bodyEntity.replace(bounded) { match ->
        if (match.value.endsWith(';')) match.value else "${match.value};"
    }
    return if (beforeMarkup) normalized.dropLast(1) else normalized
}

private const val MARKUP_CLOSING_GROUP = 1
private const val MARKUP_TAG_GROUP = 2
private const val MARKUP_ATTRIBUTES_GROUP = 3
private const val ATTRIBUTE_NAME_GROUP = 1
private const val ATTRIBUTE_DOUBLE_QUOTED_GROUP = 2
private const val ATTRIBUTE_SINGLE_QUOTED_GROUP = 3
private const val ATTRIBUTE_UNQUOTED_GROUP = 4

/**
 * Parses supported markup in [text] as data without modifying the string, running code or fetching assets.
 * @return Recognized artifacts and any bounded parser diagnostics.
 */
fun parseRichContent(text: String): RichContent {
    val parsed = RichContentParser(text).parse()
    val suggestions = suggestionArtifacts(text).take(MAX_RICH_ARTIFACTS - parsed.artifacts.size)
    return if (suggestions.isEmpty()) parsed else parsed.copy(artifacts = parsed.artifacts + suggestions)
}

private class RichContentParser(private val text: String) {
    private val artifacts = mutableListOf<Map<String, Any?>>()
    private val issues = mutableListOf<Map<String, String>>()
    private val stack = mutableListOf<RichFrame>()
    private var invalidDepth = 0
    private var end = 0

    fun parse(): RichContent {
        if (text.codePointCount(0, text.length) > MAX_PROMPT) {
            issue("limit", "rich content exceeds size limit")
            return RichContent(artifacts, issues)
        }
        while (true) {
            val match = markup.find(text, end) ?: break
            if (stack.isNotEmpty())
                data(normalizeBodyEntities(text.substring(end, match.range.first), beforeMarkup = true))
            end = match.range.last + 1
            readMarkup(match)
        }
        if (stack.isNotEmpty()) data(normalizeBodyEntities(text.substring(end), beforeMarkup = false))
        if (stack.isNotEmpty() || invalidDepth != 0) issue("incomplete", "rich content component is not closed")
        return RichContent(artifacts, issues)
    }

    private fun readMarkup(match: MatchResult) {
        if (match.value.startsWith("<!")) return
        val closing = match.groupValues[MARKUP_CLOSING_GROUP] == "/"
        val tag = match.groupValues[MARKUP_TAG_GROUP].lowercase(Locale.ROOT)
        val rawEnd = rawTextEnd[tag]
        when {
            tag !in tags && (closing || rawEnd == null) -> data(if (closing) "</$tag>" else "<$tag>")
            closing -> closeFrame(tag)
            else -> openFrame(tag, rawEnd, match.groupValues[MARKUP_ATTRIBUTES_GROUP])
        }
    }

    private fun closeFrame(tag: String) {
        if (invalidDepth > 0) {
            invalidDepth--
        } else if (stack.isNotEmpty()) {
            val frame = stack.last()
            if (frame.tag != tag) {
                issue("incomplete", "mismatched closing tag: $tag")
            } else {
                stack.removeAt(stack.lastIndex)
                finish(frame)
            }
        }
    }

    private fun openFrame(tag: String, rawEnd: Regex?, attrText: String) {
        val parsedAttrs = attributes.findAll(attrText).toList()
        val lastUnquoted = parsedAttrs.lastOrNull()?.groups?.get(ATTRIBUTE_UNQUOTED_GROUP)
        // A slash consumed by an unquoted value belongs to that value, not the tag.
        val closes = attrText.endsWith('/') && lastUnquoted?.range?.last != attrText.lastIndex
        if (rawEnd != null) {
            data("<$tag>")
            if (!closes) readRawText(tag, rawEnd)
        } else if (stack.size + invalidDepth >= MAX_RICH_DEPTH) {
            issue("depth", "rich content nesting limit exceeded")
            invalidDepth++
        } else {
            openComponent(tag, parsedAttrs, closes)
        }
    }

    private fun readRawText(tag: String, rawEnd: Regex) {
        // Script/style bodies are inert text; only the matching close delimiter ends the region.
        val terminator = rawEnd.find(text, end)
        if (terminator == null) {
            end = text.length
        } else {
            if (stack.isNotEmpty()) data(text.substring(end, terminator.range.first))
            data("</$tag>")
            end = terminator.range.last + 1
        }
    }

    private fun openComponent(tag: String, parsedAttrs: List<MatchResult>, closes: Boolean) {
        val attrs = linkedMapOf<String, String>()
        var duplicate = false
        for (attr in parsedAttrs) {
            val key = attr.groupValues[ATTRIBUTE_NAME_GROUP].lowercase(Locale.ROOT)
            val raw =
                attr.groups[ATTRIBUTE_DOUBLE_QUOTED_GROUP]?.value
                    ?: attr.groups[ATTRIBUTE_SINGLE_QUOTED_GROUP]?.value
                    ?: attr.groups[ATTRIBUTE_UNQUOTED_GROUP]?.value
                    ?: ""
            if (key in attrs) duplicate = true
            attrs[key] = decodeRichAttribute(raw)
        }
        if (duplicate) {
            issue("duplicate_attribute", "duplicate attribute on $tag")
            if (!closes) invalidDepth++
        } else {
            val frame = RichFrame(tag, attrs)
            if (closes) finish(frame) else stack += frame
        }
    }

    private fun issue(type: String, message: String) {
        if (issues.size < MAX_RICH_ISSUES) issues += mapOf("type" to type, "message" to message)
    }

    private fun data(value: String) {
        stack.forEach { it.body.append(value) }
    }

    private fun finish(frame: RichFrame) {
        if (artifacts.size == MAX_RICH_ARTIFACTS) {
            issue("limit", "rich content artifact limit exceeded")
            return
        }
        try {
            frame.finish(::issue)?.let(artifacts::add)
        } catch (e: JsonParseException) {
            invalidFrame(frame, e.message)
        } catch (e: IllegalArgumentException) {
            invalidFrame(frame, e.message)
        }
    }

    private fun invalidFrame(frame: RichFrame, message: String?) {
        issue("invalid", "${frame.tag}: ${message.orEmpty().take(MAX_RICH_DIAGNOSTIC_CHARS)}")
    }
}

internal fun richArtifacts(text: String) = parseRichContent(text).artifacts

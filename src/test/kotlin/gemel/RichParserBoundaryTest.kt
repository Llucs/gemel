package gemel

internal fun checkRichParserBoundaries(): Int {
    val widgets = checkWidgetWhitespace()
    return widgets + entityBoundaries() + cappedIssues() + independentParses()
}

private fun checkWidgetWhitespace(): Int {
    val separators = listOf('\u0085', '\u00A0', '\u2009', '\u2028', '\u2029', '\u202F', '\u3000')
    for (separator in separators) {
        val markup = "<GenerateWidget>Idea:$separator\nTitle\nVisual type:$separator\nLine Chart</GenerateWidget>"
        val spec = parseRichContent(markup).artifacts.single().getValue("specification") as Map<*, *>
        check(spec["idea"] == "Title" && spec["visual_type"] == "line chart")
        val fenced = "<TemplateWidget>```json$separator{\"ok\": true}$separator```</TemplateWidget>"
        val template = parseRichContent(fenced)
        check(template.issues.isEmpty() && template.artifacts.single()["data"] == parse("""{"ok":true}"""))
    }
    val wrapped = "<GenerateWidget>Idea: a\u2028b\nVisual type: t\rx</GenerateWidget>"
    val spec = parseRichContent(wrapped).artifacts.single().getValue("specification") as Map<*, *>
    check(spec["idea"] == "a\u2028b" && spec["visual_type"] == "t\rx")
    return separators.size * 2 + 1
}

private fun entityBoundaries(): Int {
    val inputs =
        listOf("x &amp next", "x &#34 next", "x &#x34 next", "x &unknown next", "x &amp; next", "x &amp_ next")
    val results =
        listOf("x &amp; next", "x &#34; next", "x &#x34; next", "x &unknown; next", "x &amp; next", "x &amp;_ next")
    for ((input, expected) in inputs.zip(results)) {
        val markup = """<TemplateWidget>{"sample":"$input"}</TemplateWidget>"""
        val found = parseRichContent(markup)
        check(found.issues.isEmpty() && found.artifacts.single()["data"] == parse("""{"sample":"$expected"}"""))
    }
    return inputs.size
}

private fun cappedIssues(): Int {
    val duplicate = parseRichContent("<Image src='first' SRC='second'/>".repeat(40))
    check(duplicate.artifacts.isEmpty() && duplicate.issues.size == 32)
    val duplicateIssue = mapOf("type" to "duplicate_attribute", "message" to "duplicate attribute on image")
    check(duplicate.issues.all { it == duplicateIssue })
    val many = parseRichContent("<FollowUp label='next'/>".repeat(70))
    check(many.artifacts.size == 64 && many.issues.size == 6)
    check(many.issues.all { it == mapOf("type" to "limit", "message" to "rich content artifact limit exceeded") })
    return 4
}

private fun independentParses(): Int {
    val incomplete = parseRichContent("<TemplateWidget>{")
    check(incomplete.issues.single()["type"] == "incomplete")
    val empty = parseRichContent("")
    check(empty.issues.isEmpty() && empty.artifacts.isEmpty())
    val valid = parseRichContent("<FollowUp label='next'/>")
    check(valid.issues.isEmpty() && valid.artifacts.single()["label"] == "next")
    return 3
}

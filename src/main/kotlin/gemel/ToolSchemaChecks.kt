package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.math.BigDecimal

private const val MAX_SCHEMA_DEPTH = 96
private const val DEFAULT_MAX_VALUE_LENGTH = 1_000_000_000L
private val defaultMaxValueLength = BigDecimal.valueOf(DEFAULT_MAX_VALUE_LENGTH)

internal object ToolSchemaChecks {
    private val annotations =
        setOf(
            "\$schema", "\$id", "\$comment", "title", "description", "format", "contentEncoding", "contentMediaType")
    private val flags = setOf("deprecated", "readOnly", "writeOnly")
    private val numeric = setOf("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum")
    private val lengths = setOf("minLength", "maxLength", "minItems", "maxItems")
    private val supported =
        annotations +
            flags +
            numeric +
            lengths +
            setOf("type", "default", "examples", "properties", "required", "items", "enum", "additionalProperties")
    private val schemaTypes = setOf("object", "array", "string", "integer", "number", "boolean", "null")

    private enum class LengthKeyword(val label: String, val min: String, val max: String) {
        STRING("string", "minLength", "maxLength"),
        ARRAY("array", "minItems", "maxItems"),
    }

    fun validateSchema(schema: JsonElement, path: String, depth: Int) {
        require(schema is JsonObject) { "$path must be a JSON Schema object" }
        require(depth <= MAX_SCHEMA_DEPTH) { "$path exceeds schema nesting limit" }
        validateKeywords(schema, path)
        val kind = schema.prop("type")
        require(kind == null || kind.isJsonNull || kind.str() in schemaTypes) {
            "unsupported schema type at $path: ${formatDiagnosticValue(kind)}"
        }
        if (schema.has("enum")) require(schema.prop("enum") is JsonArray) { "$path.enum must be an array" }
        if (kind.str() == "object" || schema.has("properties")) validateProperties(schema, path, depth)
        if (kind.str() == "array") validateSchema(schema.prop("items") ?: JsonObject(), "$path.items", depth + 1)
        val length = when (kind.str()) {
            "string" -> LengthKeyword.STRING
            "array" -> LengthKeyword.ARRAY
            else -> null
        }
        if (length != null) {
            lengthBound(schema, length.min, path)
            lengthBound(schema, length.max, path)
        }
    }

    private fun validateKeywords(schema: JsonObject, path: String) {
        val unknown = schema.keySet() - supported
        require(unknown.isEmpty()) { "unsupported schema keywords at $path: ${unknown.sorted().joinToString(", ")}" }
        for (a in annotations) if (schema.has(a))
            require(schema.prop(a).str() != null) { "$path.$a must be a string" }
        for (a in flags) if (schema.has(a)) require(schema.prop(a).bool() != null) { "$path.$a must be a boolean" }
        if (schema.has("examples"))
            require(schema.prop("examples") is JsonArray) { "$path.examples must be an array" }
        for (a in numeric) if (schema.has(a)) {
            require(ToolNumberRules.number(schema.prop(a)) != null) { "$path.$a must be a number" }
        }
    }

    private fun validateProperties(schema: JsonObject, path: String, depth: Int) {
        val props = schema.prop("properties") ?: JsonObject()
        val required = schema.prop("required") ?: JsonArray()
        require(props is JsonObject) { "$path.properties must be an object" }
        require(required is JsonArray && required.all { it.str() != null }) {
            "$path.required must be an array of strings"
        }
        require(required.all { props.has(it.asString) }) { "$path.required references undefined properties" }
        if (schema.has("additionalProperties"))
            require(schema.prop("additionalProperties").bool() != null) {
                "$path.additionalProperties must be boolean; schema-valued additionalProperties unsupported"
            }
        props.entrySet().forEach { (key, value) -> validateSchema(value, "$path.properties.$key", depth + 1) }
    }

    private fun lengthBound(schema: JsonObject, key: String, path: String): BigDecimal? {
        val value = schema.prop(key) ?: return null
        // Length comparisons treat booleans as 0 and 1. Keep that
        // compatibility for lengths only, without ignoring wrong bound types.
        return ToolNumberRules.comparisonBound(value)
            ?: value.bool()?.let { if (it) BigDecimal.ONE else BigDecimal.ZERO }
            ?: throw IllegalArgumentException("$path.$key must be a number or a legacy boolean")
    }

    fun validateValue(value: JsonElement, schema: JsonObject, path: String, depth: Int) {
        require(depth <= MAX_SCHEMA_DEPTH) { "tool arguments nested too deeply" }
        val kind = schema.prop("type").str()
        val valid =
            when (kind) {
                "object" -> (value as? JsonObject)?.let { validateObject(it, schema, path, depth) } ?: false
                "array" -> (value as? JsonArray)?.let { validateArray(it, schema, path, depth) } ?: false
                else -> validScalar(value, schema, path, kind)
            }
        require(valid) { "$path must be of type $kind" }
        if (schema.has("enum"))
            require(schema.prop("enum").arr().any { ToolNumberRules.equal(value, it) }) {
                "$path is not one of the allowed enum values"
            }
        validateNumericBounds(value, schema, path)
    }

    private fun validateObject(value: JsonObject, schema: JsonObject, path: String, depth: Int): Boolean {
        val props = schema.prop("properties") as? JsonObject ?: JsonObject()
        val missing = schema.prop("required").arr().map { it.asString }.toSet() - value.keySet()
        val extra = value.keySet() - props.keySet()
        require(missing.isEmpty()) { "$path missing required properties: ${missing.sorted().joinToString(", ")}" }
        require(extra.isEmpty() || schema.prop("additionalProperties").bool() == true) {
            "$path has additional properties: ${extra.sorted().joinToString(", ")}"
        }
        value.entrySet().forEach { (k, v) ->
            (props.prop(k) as? JsonObject)?.let { validateValue(v, it, "$path.$k", depth + 1) }
        }
        return true
    }

    private fun validateArray(value: JsonArray, schema: JsonObject, path: String, depth: Int): Boolean {
        val item = schema.prop("items") as? JsonObject ?: JsonObject()
        value.forEachIndexed { i, v -> validateValue(v, item, "$path[$i]", depth + 1) }
        validateLength(value.size(), LengthKeyword.ARRAY, schema, path)
        return true
    }

    private fun validScalar(value: JsonElement, schema: JsonObject, path: String, kind: String?): Boolean =
        when (kind) {
            "string" ->
                value.str()?.let {
                    validateLength(it.codePointCount(0, it.length), LengthKeyword.STRING, schema, path)
                    true
                } ?: false
            "number" -> ToolNumberRules.comparableNumber(value) != null
            "integer" -> ToolNumberRules.integer(value)
            "boolean" -> value.bool() != null
            "null" -> value.isJsonNull
            else -> true
        }

    private fun validateLength(len: Int, kind: LengthKeyword, schema: JsonObject, path: String) {
        val low = lengthBound(schema, kind.min, path) ?: BigDecimal.ZERO
        val high = lengthBound(schema, kind.max, path) ?: defaultMaxValueLength
        val length = len.toBigDecimal()
        require(length >= low && length <= high) { "$path ${kind.label} length violates schema" }
    }

    private fun validateNumericBounds(value: JsonElement, schema: JsonObject, path: String) {
        (ToolNumberRules.comparableNumber(value) ?: ToolNumberRules.number(value))?.let { n ->
            val allowed = numeric.all { k ->
                ToolNumberRules.comparisonBound(schema.prop(k))?.let { b ->
                    when (k) {
                        "minimum" -> n >= b
                        "maximum" -> n <= b
                        "exclusiveMinimum" -> n > b
                        else -> n < b
                    }
                } ?: true
            }
            require(allowed) { "$path violates numeric bounds" }
        }
    }
}

internal object ToolNumberRules {
    private val integerToken = Regex("-?(0|[1-9][0-9]*)")

    private fun numberToken(value: JsonElement?) = (value as? JsonPrimitive)?.takeIf { it.isNumber }?.asString

    fun number(value: JsonElement?) = numberToken(value)?.toBigDecimalOrNull()

    fun integer(value: JsonElement?) = numberToken(value)?.matches(integerToken) == true

    private fun finiteDecimalToken(token: String) = token.toDoubleOrNull()?.takeIf(Double::isFinite)

    // Preserve integer precision; compare decimal and exponent tokens as binary64.
    // Use the exact binary64 value when comparing a rounded float to an exact integer.
    fun comparableNumber(value: JsonElement?): BigDecimal? =
        numberToken(value)?.let { token ->
            if (integerToken.matches(token)) token.toBigDecimalOrNull()
            else finiteDecimalToken(token)?.let(::BigDecimal)
        }

    fun comparisonBound(value: JsonElement?) = comparableNumber(value) ?: number(value)

    fun normalize(value: JsonElement): JsonElement =
        when (value) {
            is JsonObject ->
                JsonObject().apply { value.entrySet().forEach { (name, item) -> add(name, normalize(item)) } }
            is JsonArray -> JsonArray().apply { value.forEach { add(normalize(it)) } }
            is JsonPrimitive ->
                numberToken(value)?.let { token ->
                    if (integerToken.matches(token)) token.toBigIntegerOrNull()?.let(::JsonPrimitive)
                    else finiteDecimalToken(token)?.let(::JsonPrimitive)
                } ?: value
            else -> value
        }

    fun equal(a: JsonElement, b: JsonElement): Boolean {
        fun asNumber(x: JsonElement) =
            comparableNumber(x) ?: x.bool()?.let { if (it) BigDecimal.ONE else BigDecimal.ZERO }
        val x = asNumber(a)
        val y = asNumber(b)
        return when {
            x != null && y != null -> x.compareTo(y) == 0
            a is JsonArray && b is JsonArray -> a.size() == b.size() && a.zip(b).all { (m, n) -> equal(m, n) }
            a is JsonObject && b is JsonObject ->
                a.keySet() == b.keySet() && a.entrySet().all { (key, v) -> equal(v, b.get(key)) }
            else -> a == b
        }
    }
}

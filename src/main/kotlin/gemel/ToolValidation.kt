package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Validates tool schemas, argument values and conversation history without making a model request. */
object ToolValidation {
    /**
     * Checks the supported JSON Schema subset. [path] labels errors; leave [depth] at zero for a root.
     *
     * @throws IllegalArgumentException for invalid or unsupported schema.
     */
    fun validateSchema(schema: JsonElement, path: String = "parameters", depth: Int = 0) {
        ToolSchemaChecks.validateSchema(schema, path, depth)
    }

    /**
     * Checks [value] against [schema]. [path] labels errors; leave [depth] at zero for a root.
     *
     * @throws IllegalArgumentException if the value fails validation.
     */
    fun validateValue(value: JsonElement, schema: JsonObject, path: String = "arguments", depth: Int = 0) {
        ToolSchemaChecks.validateValue(value, schema, path, depth)
    }

    /**
     * Checks message roles and proposal/result association before sending tool history.
     *
     * @throws IllegalArgumentException when history does not follow the supported sequence.
     */
    fun validateHistory(messages: JsonArray) = ToolHistory().validate(messages)
}

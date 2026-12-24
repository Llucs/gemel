package gemel

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Validates tool schemas, argument values and conversation history without making a model request. */
object ToolValidation {
    fun validateSchema(schema: JsonElement, path: String = "parameters", depth: Int = 0) {
        ToolSchemaChecks.validateSchema(schema, path, depth)
    }

    fun validateValue(value: JsonElement, schema: JsonObject, path: String = "arguments", depth: Int = 0) {
        ToolSchemaChecks.validateValue(value, schema, path, depth)
    }

    fun validateHistory(messages: JsonArray) = ToolHistory().validate(messages)
}

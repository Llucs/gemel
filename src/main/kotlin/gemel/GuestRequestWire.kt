package gemel

import java.util.UUID

private const val GENERATE_REQUEST_FIELDS = 80
// The input fields below carry prompt and file data, language, and turn IDs.
// The seeded-session fixture also checks the prompt and turn metadata.
private const val PROMPT_AND_FILE_DATA_FIELD = 0
private const val LANGUAGE_FIELD = 1
private const val TURN_METADATA_FIELD = 2
private const val TURN_INDEX_FIELD = 17
private const val TEMPORARY_MODE_FIELD = 41
private const val TEMPORARY_FLAG_FIELD = 45
private const val REQUEST_UUID_FIELD = 59
private const val MODEL_MODE_FIELD = 79

// The following fields and values come from the observed layout. Their meanings are
// unconfirmed; keep them at their current positions.
private const val FIELD_AT_6 = 6
private const val FIELD_AT_7 = 7
private const val FIELD_AT_10 = 10
private const val FIELD_AT_11 = 11
private const val FIELD_AT_18 = 18
private const val FIELD_AT_27 = 27
private const val FIELD_AT_30 = 30
private const val FIELD_AT_53 = 53
private const val FIELD_AT_61 = 61
private const val FIELD_AT_68 = 68
private const val FIELD_AT_30_ITEM = 4

internal class GuestRequestWire(private val language: String) {
    fun build(
        prompt: String,
        turn: Turn,
        upload: List<List<Any>>?,
        temp: Boolean,
        mode: Int,
    ): Array<Any?> {
        val inner = arrayOfNulls<Any>(GENERATE_REQUEST_FIELDS)
        inner[PROMPT_AND_FILE_DATA_FIELD] = listOf(prompt, 0, null, upload, null, null, 0)
        inner[LANGUAGE_FIELD] = listOf(language)
        inner[TURN_METADATA_FIELD] =
            listOf(
                turn.cid,
                turn.rid.takeIf { turn.cid.isNotEmpty() }.orEmpty(),
                turn.rcid.takeIf { turn.cid.isNotEmpty() }.orEmpty(),
                null,
                null,
                null,
                null,
                null,
                null,
                "",
            )
        inner[FIELD_AT_6] = listOf(0)
        inner[FIELD_AT_7] = 1
        inner[FIELD_AT_10] = 1
        inner[FIELD_AT_11] = 0
        inner[TURN_INDEX_FIELD] = listOf(listOf(turn.index))
        inner[FIELD_AT_18] = 0
        inner[FIELD_AT_27] = 1
        inner[FIELD_AT_30] = listOf(FIELD_AT_30_ITEM)
        inner[TEMPORARY_MODE_FIELD] = listOf(if (temp) 1 else 2)
        if (temp) inner[TEMPORARY_FLAG_FIELD] = 1
        inner[FIELD_AT_53] = 0
        inner[REQUEST_UUID_FIELD] = UUID.randomUUID().toString()
        inner[FIELD_AT_61] = emptyList<Any>()
        inner[FIELD_AT_68] = 1
        inner[MODEL_MODE_FIELD] = mode
        return inner
    }
}

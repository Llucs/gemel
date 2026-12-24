package gemel

/** Request settings for callers that manage their own turn, rather than using [ChatSession]. */
data class GenerationOptions(
    val model: String = DEFAULT_MODEL,
    val turn: Turn = Turn(),
    val temporary: Boolean? = null,
    val attachments: List<Attachment> = emptyList(),
)

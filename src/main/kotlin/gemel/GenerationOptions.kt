package gemel

/**
 * Request settings for callers that manage their own turn rather than using [ChatSession].
 *
 * @property model Requested model name or ID. Verify against the active catalog.
 * @property turn Continuation identifiers, or an empty [Turn] for a new conversation.
 * @property temporary Temporary-mode override; `null` inherits the client default.
 * @property attachments Validated files and images for this request.
 */
data class GenerationOptions(
    val model: String = DEFAULT_MODEL,
    val turn: Turn = Turn(),
    val temporary: Boolean? = null,
    val attachments: List<Attachment> = emptyList(),
)

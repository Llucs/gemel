package gemel

import java.time.Duration

private const val DEFAULT_BODY_LIMIT_MIB = 136
private const val BYTES_PER_MIB = 1 shl 20
private const val DEFAULT_RATE_WINDOW_SECONDS = 60L

data class OpenAiRateLimit @JvmOverloads constructor(
    val requests: Int,
    val window: Duration = Duration.ofSeconds(DEFAULT_RATE_WINDOW_SECONDS),
)

/** Settings shared by in-process and HTTP adapters. API keys are not included in the string representation. */
class OpenAiPolicy @JvmOverloads constructor(
    val apiKeys: List<String> = emptyList(),
    val rateLimit: OpenAiRateLimit? = null,
    val maxBodyBytes: Int = DEFAULT_BODY_LIMIT_MIB * BYTES_PER_MIB,
    val allowedOrigins: Set<String> = emptySet(),
)

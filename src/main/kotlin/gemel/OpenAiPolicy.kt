package gemel

import java.time.Duration

private const val DEFAULT_BODY_LIMIT_MIB = 136
private const val BYTES_PER_MIB = 1 shl 20
private const val DEFAULT_RATE_WINDOW_SECONDS = 60L

/**
 * Rolling request limit assigned per local key, or shared by unauthenticated callers.
 *
 * @property requests Positive request count allowed per window.
 * @property window Positive window duration; defaults to 60 seconds.
 */
data class OpenAiRateLimit @JvmOverloads constructor(
    val requests: Int,
    val window: Duration = Duration.ofSeconds(DEFAULT_RATE_WINDOW_SECONDS),
)

/**
 * Settings shared by in-process and HTTP adapters. Keys are not part of the string representation.
 *
 * @property apiKeys Local adapter credentials, not Google credentials. A nonempty list enables authentication.
 * @property rateLimit Optional rate limit for protected API routes, including unauthenticated adapter use.
 * @property maxBodyBytes Maximum inbound request body size in bytes; must be positive and less than `Int.MAX_VALUE`.
 * @property allowedOrigins Exact browser origins allowed by CORS. A wildcard requires authentication.
 */
class OpenAiPolicy @JvmOverloads constructor(
    val apiKeys: List<String> = emptyList(),
    val rateLimit: OpenAiRateLimit? = null,
    val maxBodyBytes: Int = DEFAULT_BODY_LIMIT_MIB * BYTES_PER_MIB,
    val allowedOrigins: Set<String> = emptySet(),
)

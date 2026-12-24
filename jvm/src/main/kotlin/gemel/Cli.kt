package gemel

import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlin.system.exitProcess

private const val DEFAULT_PORT = 8000
private const val DEFAULT_SECONDS = 60.0
private const val NANOS_PER_SECOND = 1_000_000_000.0
private val enabledValues = setOf("1", "true", "yes", "on")
private val help =
    """
    Usage: gemel-kotlin [--host IP] [--port PORT] [--api-key KEY] [--require-auth]
        [--timeout SECONDS] [--language LANGUAGE] [--temporary] [--diagnostics] [--debug]
        [--rate-limit-requests N] [--rate-limit-window SECONDS] [--allow-origin URL]
    Options with arguments accept --option value or --option=value.
    Prefer setting local API keys in GEMINI_API_KEYS, separated by commas.
"""
        .trimIndent()

/** CLI entry point for the JVM distribution. Run the installed launcher with `--help` for arguments. */
fun main(args: Array<String>) {
    try {
        val options = parseCli(args, System::getenv)
        if (options == null) {
            println(help)
        } else {
            runServer(options)
        }
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        exitProcess(2)
    }
}

private class CliOptions(environment: (String) -> String?) {
    var host = environment("GEMINI_HOST") ?: "127.0.0.1"
    var port = environment("GEMINI_PORT")?.let { readCliInteger(it, "GEMINI_PORT") } ?: DEFAULT_PORT
    var timeout = DEFAULT_SECONDS
    var language = "en"
    var temporary = false
    var diagnostics = false
    var debug = false
    var requireAuth = environment("GEMINI_REQUIRE_AUTH")?.lowercase() in enabledValues
    var rateLimitRequests: Int? = null
    var rateLimitWindow = DEFAULT_SECONDS
    val keys = mutableListOf<String>()
    val origins = mutableSetOf<String>()
}

private class CliArguments(private val values: Array<String>) {
    private var index = 0
    private var inlineValue: String? = null

    fun nextFlag(): String? {
        val raw = values.getOrNull(index++) ?: return null
        val delimiter = raw.indexOf('=')
        inlineValue = if (delimiter < 0) null else raw.substring(delimiter + 1)
        return if (delimiter < 0) raw else raw.substring(0, delimiter)
    }

    fun argument(flag: String): String {
        inlineValue?.let {
            return it
        }
        val value = values.getOrNull(index)
        require(value != null && canReadArgument(value)) { "Missing argument for $flag" }
        index++
        return value
    }

    private fun canReadArgument(value: String) =
        !value.startsWith('-') || isCliDecimal(value)

    fun requireSwitch(flag: String) {
        require(inlineValue == null) { "$flag does not take a value" }
    }
}

private fun parseCli(args: Array<String>, environment: (String) -> String?): CliOptions? {
    val options = CliOptions(environment)
    val input = CliArguments(args)
    while (true) {
        val flag = input.nextFlag() ?: break
        if (!options.applyArgument(flag, input) && !options.applySwitch(flag, input)) return null
    }
    require(options.timeout.isPositiveFinite() && options.rateLimitWindow.isPositiveFinite()) {
        "Timeout and rate limit window must be positive finite numbers"
    }
    if (options.keys.isEmpty()) {
        environment("GEMINI_API_KEYS")?.let { options.keys.addAll(it.split(',')) }
    }
    return options
}

private fun CliOptions.applyArgument(flag: String, input: CliArguments): Boolean {
    when (flag) {
        "--host" -> host = input.argument(flag)
        "--port" -> port = readCliInteger(input.argument(flag), flag)
        "--timeout" -> timeout = readCliDecimal(input.argument(flag), flag)
        "--language" -> language = input.argument(flag)
        "--api-key" -> keys += input.argument(flag)
        "--rate-limit-requests" -> rateLimitRequests = readCliInteger(input.argument(flag), flag)
        "--rate-limit-window" -> rateLimitWindow = readCliDecimal(input.argument(flag), flag)
        "--allow-origin" -> origins += input.argument(flag)
        else -> return false
    }
    return true
}

private fun CliOptions.applySwitch(flag: String, input: CliArguments): Boolean {
    when (flag) {
        "--require-auth" -> requireAuth = true
        "--temporary" -> temporary = true
        "--diagnostics" -> diagnostics = true
        "--debug" -> debug = true
        "-h",
        "--help" -> Unit
        else -> throw IllegalArgumentException("Unknown option; use --help")
    }
    input.requireSwitch(flag)
    return flag != "-h" && flag != "--help"
}

private fun Double.isPositiveFinite() = isFinite() && this > 0

private fun Double.seconds() = Duration.ofNanos((this * NANOS_PER_SECOND).toLong())

private fun runServer(options: CliOptions) {
    val backend =
        GeminiGuest(
            timeout = options.timeout.seconds(),
            language = options.language,
            temporary = options.temporary,
            diagnostics = options.diagnostics,
            debug = options.debug,
        )
    val server =
        OpenAiServer(
                backend = backend,
                host = options.host,
                port = options.port,
                policy =
                    OpenAiPolicy(
                        apiKeys = options.keys,
                        rateLimit =
                            options.rateLimitRequests?.let { OpenAiRateLimit(it, options.rateLimitWindow.seconds()) },
                        allowedOrigins = options.origins),
                requireAuth = options.requireAuth,
            )
            .start()
    val stopped = CountDownLatch(1)
    Runtime.getRuntime()
        .addShutdownHook(
            Thread {
                server.close()
                stopped.countDown()
            })
    println("Gemel Kotlin: ${server.address.hostString}:${server.address.port}")
    stopped.await()
}

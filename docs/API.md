# Use the Gemel API

Follow [installation](../README.md#-installation) and choose one artifact. `gemel-kotlin` provides the shared API, a JVM listener and CLI. `gemel-android` provides the shared API and the embedded loopback listener. Android apps that contact Gemini Web or use the embedded listener need the `android.permission.INTERNET` permission. Call blocking operations from a background thread on Android.

Gemel uses an unofficial Gemini Web guest protocol. It does not sign in to a Google account. A model entry in the catalog does not guarantee availability or quota for a later request.

## Start a guest conversation

Use `GeminiGuest.ask` for an independent turn and `GeminiGuest.newChat` when you want to keep context. Pick a model from `listModels()`, whose entries can change. Set `temporary = true` to request the provider's temporary mode; do not treat that setting as a guarantee about provider retention.

```kotlin
import gemel.GeminiGuest

fun askTwice() {
    val guest = GeminiGuest()
    val model = guest.listModels().firstOrNull { it.id == "auto" }
        ?: error("The catalog did not offer auto")
    val chat = guest.newChat(model = model.id)
    val first = chat.generate("Give one example of an evergreen tree.")
    println(first.text)
    println(chat.generate("What climate suits that tree?").text)
}
```

`ChatSession` commits a turn only after a successful request. Use one active request per session. `lastOutput` exposes the last committed answer; `chooseCandidate(position)` selects an alternative for the next turn. `reset()` discards local state and does not delete anything at the provider. `ttl` is evaluated at the start of the next turn, and `maxTurns` requires a reset once reached. If your application owns continuation state, use `GeminiGuest.generate` with `GenerationOptions` and the opaque identifiers in a `Turn`.

`InvalidModel` means the selector was invalid or absent from the catalog. `EmptyPrompt` covers blank or oversized input. `UsageLimitExceeded` and `TemporarilyBlocked` mean generation must stop; do not automatically retry them. `ProtocolMismatch` is a `RequestFailed` that identifies a guest response Gemel could not interpret. Catch `GeminiError` for Gemel's application-level failures and handle invalid arguments separately. `GeminiGuest.cancelRequests()` cancels active HTTP calls and retires that client; create a new client for later work.

## Stream and display an answer

A text delta is a chunk of the raw response, not a whole answer or a complete markup element. Accumulate it, project the running text for display, and use the final `ModelOutput` after success. The callback runs inside the blocking call; hand off updates to the UI thread. A partial stream can fail, so do not announce success or save a completed turn from the callback alone.

```kotlin
import gemel.ChatSession
import gemel.suggestionDisplayText

fun streamReply(chat: ChatSession, prompt: String, show: (String) -> Unit) {
    val raw = StringBuilder()
    val output = try {
        chat.stream(prompt) { delta ->
            raw.append(delta)
            show(suggestionDisplayText(raw.toString(), streaming = true))
        }
    } catch (failure: gemel.GeminiError) {
        show(suggestionDisplayText(raw.toString()))
        throw failure
    }
    show(suggestionDisplayText(output.text))
}
```

`ModelOutput.text` is the selected candidate's raw text. `selected` can be `null`, and a candidate can have citations, image references and parsed artifacts. Do not interpret model text as HTML, executable data or trusted instructions. The display helper omits recognized follow-up groups and preserves malformed or unrecognized text in the final projection. For each supported group, look for `type = "elicitation_group"` in `output.selected?.artifacts`: `message` is optional and represented as an empty string when absent, and `suggestions` contains maps with `label` and `query` strings. Treat them as untrusted display data; no query is submitted automatically. The HTTP adapter includes the artifacts in the completion message or in the terminal SSE data frame before `[DONE]`. The raw text and content deltas still contain the original markup.

## Attach a file or image

```kotlin
import gemel.Attachment
import gemel.ChatSession
import java.nio.file.Path

fun summarize(chat: ChatSession, trustedPath: Path): String {
    val document = Attachment.file(trustedPath)
    return chat.generate("Summarize this document.", attachments = listOf(document)).text
}
```

For in-memory bytes, use `Attachment.of(filename, bytes)` or `Attachment.image(bytes)`. Use `fromDataUri` or `imageDataUri` for base64 data with a matching MIME type. `imageUrl` makes a blocking HTTP(S) fetch to a public-address URL, does not follow redirects, and validates image type and size. The [behavior guide](BEHAVIOR.md) covers formats and limits. Generation uploads the accepted data to Gemini Web.

Only supply local paths your own application trusts. For message JSON from elsewhere, use `chat.generate(messages, allowLocalPaths = false)`. The HTTP adapter always disables local attachment paths. On Android, read file-picker `content://` data through `ContentResolver` with a size bound and pass validated bytes to `Attachment.of`; do not reinterpret a content URI as an ordinary path.

## Request tool proposals

Tool calls are data. Gemel checks the supported schema and validates arguments against it. Your app must separately authorize the action, enforce its own limits and decide whether to execute anything. `required` asks the model to propose a tool; it does not make the tool run.

```kotlin
import com.google.gson.JsonParser
import gemel.GeminiBackend
import gemel.ToolAdapter

fun proposeLookup(backend: GeminiBackend, model: String) {
    val declaration = JsonParser.parseString("""
        [{"type":"function","function":{"name":"lookup","description":"Look up a glossary term",
          "parameters":{"type":"object","properties":{"term":{"type":"string"}},"required":["term"]}}}]
    """.trimIndent())
    val tools = ToolAdapter.definitions(declaration)
    val selection = ToolAdapter.select(null, tools)
    val prompt = ToolAdapter.compilePrompt("What does photosynthesis mean?", tools, selection)
    val result = ToolAdapter.generate(backend, prompt, model, tools, selection)
    for (proposal in result.calls) {
        println(proposal.function.name)
    }
}
```

`ToolAdapter.parseCalls` validates an existing model response without a network call. `ToolAdapter.generate` may make one extra model call for eligible proposal-format recovery. It does not retry access blocks or quota failures. The HTTP adapter accepts OpenAI-style `tools` and `tool_choice`. For a tool result, return an assistant proposal with `content: ""`, then a `tool` message with the original `tool_call_id`; use `ToolValidation.validateHistory` to check a sequence locally.

## Call the OpenAI-compatible adapter

For a same-process client or unit test, `OpenAiAdapter.request` returns status, headers and bytes. It buffers the entire body, including SSE. For a custom live transport, implement `AdapterExchange` and use `dispatch`. The adapter writes to the exchange after `begin` and closes the exchange when it finishes.

The [README](../README.md#-local-http-server) shows how to launch the JVM CLI. From Kotlin on the JVM, bind to a numeric loopback address and use `use` to close the listener:

```kotlin
import gemel.OpenAiServer

fun checkJvmListener() {
    OpenAiServer(host = "127.0.0.1", port = 0).start().use { server ->
        val url = java.net.URL("http://127.0.0.1:${server.address.port}/healthz")
        check(url.readText() == "{\"status\":\"ok\"}")
    }
}
```

On Android, use the embedded listener on a worker thread. Have the app supply a locally generated key and share it only with the intended caller:

```kotlin
import gemel.EmbeddedOpenAiServer
import gemel.OpenAiPolicy

fun startEmbeddedListener(localKey: String): EmbeddedOpenAiServer =
    EmbeddedOpenAiServer(policy = OpenAiPolicy(apiKeys = listOf(localKey))).start()
```

Keep the returned instance, read `port` after `start()`, and call `close()` when the owning app component no longer needs it. It accepts connections only on `127.0.0.1`. For either listener, call `GET /healthz` for readiness without contacting Gemini Web or supplying a key. When keys are configured, send `Authorization: Bearer <local-key>` to the other routes, including `GET /v1/models` and `POST /v1/chat/completions`. These keys belong to your listener, not Google. Do not expose the experimental service to the internet. See [Android](ANDROID.md) for the sample and [behavior and coverage](BEHAVIOR.md) for route semantics and validation limits.

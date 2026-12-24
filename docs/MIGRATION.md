# Migrating to Gemel

Gemel is a Kotlin library for JVM and Android. Gemini Web is its upstream service, not the project name. Gemel 0.2.2 retains the 0.2.x signatures and adds an `elicitation_group` artifact type plus an optional `suggestionDisplayText` helper. Raw response text and deltas are unchanged. The migration steps below apply when upgrading from 0.1.x. Existing 0.2.x consumers can update the dependency version without a call-site migration.

| Surface | Current name |
|---|---|
| Kotlin and Java package | `gemel`, for example `import gemel.GeminiGuest` |
| JVM artifact | `io.gemel:gemel-kotlin:0.2.2` |
| Android artifact | `io.gemel:gemel-android:0.2.2` |
| JVM executable | `build/install/gemel-kotlin/bin/gemel-kotlin` or its `.bat` counterpart |
| Android sample application ID | `gemel.example` |

Remove the old dependency before adding the new one and recompile consumers of the old package. The new sample does not replace the older 0.1.10 APK or migrate its data. Only the version already delivered and tested on the device is called 0.1.10; the current library distribution contains no APK.

## Breaking changes in 0.2.0

Recompile clients of 0.1.x and update the calls below. Model behavior, the HTTP routes and CLI options are unchanged by these API changes.

| Old Kotlin API | 0.2.0 |
|---|---|
| `backend.generate(prompt, model, turn, temporary, attachments, onDelta)` | `backend.generate(prompt, GenerationOptions(model, turn, temporary, attachments), onDelta)` |
| `guest.streamText(prompt, model, turn, temporary, attachments, onDelta)` | `guest.streamText(prompt, GenerationOptions(model, turn, temporary, attachments), onDelta)` |
| `guest.streamText(prompt, model, onDelta)` | `guest.streamText(prompt, GenerationOptions(model), onDelta)` |
| Listener or adapter constructor key, body limit, origin and rate limit parameters | Put those settings in `OpenAiPolicy`. Use `OpenAiRateLimit(requests, window)` when a limit is needed. |
| `ToolAdapter.validateSchema`, `validateValue`, `validateHistory` | Use the corresponding members of `ToolValidation`. Proposal parsing and generation remain on `ToolAdapter`. |

`OpenAiAdapter` takes `backend`, `policy` and `requireAuth`. `OpenAiServer` also takes `host`, `port` and `workers`. `EmbeddedOpenAiServer` requires a policy with local API keys, accepts `backend`, `port` and `workers`, and still always requires authentication and binds to IPv4 loopback. Pass credentials through the existing CLI environment or a secret store, not in source.

A custom `GeminiBackend` now implements `generate(prompt: String, options: GenerationOptions, onDelta: ((String) -> Unit)?): ModelOutput`. Its Java implementation takes `String`, `GenerationOptions`, and `Function1<? super String, Unit>`. The `GenerationOptions` getters provide the previous separate values. Existing Kotlin source calling `backend.generate(prompt)` can still use the default options and no callback.

## English wording

CLI text and sample diagnostics are in English. Do not parse user-facing text to determine an error. Prefer HTTP status and the `error.type` field, or the Kotlin exception type. Existing flags, environment variable names, response keys, and exception classes remain the integration contract. The test fixtures keep localized inputs that exercise locale-sensitive behavior.

## Sessions and attachments

`chooseCandidate` updates the same `ModelOutput` the session returned. Snapshot the selected text if you need to retain it before changing candidates. `newChat` inherits the client's temporary mode unless overridden. Direct multipart calls can disable paths with `chat.generate(messages, allowLocalPaths = false)` while still accepting valid data URIs. In-process and network HTTP adapters reject message-supplied local file paths.

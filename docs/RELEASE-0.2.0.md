# Gemel 0.2.0: checks and known limits

This is a breaking library update for JVM and Android. See [migration](MIGRATION.md) for call-site changes. The Android sample is source code, not a new APK. The [behavior and coverage guide](BEHAVIOR.md) describes tested contracts and remaining verification limits.

## Static analysis

The pinned strict analysis reports 19 Detekt findings and no DiKTat findings. The production comparison with 0.1.23 records 17 new or changed findings and two carried over. The strict Detekt and regression checks therefore still exit nonzero. Rules and the comparison baseline were not relaxed.

| Findings | Why they remain |
|---|---|
| 11 `MagicNumber` in `Gemini.kt` | Ten fixed positions and one fixed value in the upstream request have no source or fixture evidence of their meaning. Their values and positions are unchanged. The named positions are those for which there is evidence of their purpose. Choosing names for the other literals would make the code look more certain than the evidence allows. |
| `TooGenericExceptionCaught` in `OpenAiAdapter.kt` | This is the outer callback and request boundary. Unexpected application failures must produce a sanitized error when possible rather than escape to the transport. |
| `TooGenericExceptionCaught` in `OpenAiCompletions.kt` | This catches unexpected failures after an SSE response has opened. The stream boundary preserves sent content and can emit a terminal error instead of claiming that generation succeeded. |
| `TooGenericExceptionCaught` in `OpenAiUpstreamErrors.kt` | A caller-supplied backend may throw exceptions outside the library's types. The HTTP boundary maps them to sanitized output without exposing arbitrary exception text. |
| `TooGenericExceptionCaught` in `ExampleActivity.kt` | The catch surrounds the diagnostic suite run and reports an interruption if it fails unexpectedly. Report export handles file-write failures separately. |
| `TooGenericExceptionCaught` in `ValidationSuite.kt` | The sample records a failed case and can continue local validation. Cancellation and upstream refusals have separate handling. |
| Three `TooManyFunctions` | `GeminiGuest` (27), `ChatActivity` (25) and `ValidationSuite` (30) exceed the configured threshold of 11. Further splits need to preserve their transport, lifecycle and diagnostic boundaries. Moving functions without changing ownership would only move the finding; Android lifecycle changes also need a device check. |

## Tooling and verification boundaries

- Pinned Android Gradle Plugin 8.10.1 emits deprecations for `isCrunchPngs`, `isUseProguard` and `isWearAppUnbundled`. The lint invocation also emits a Gradle deprecation for an attribute read with a null key. These are in the pinned build tooling. A tested newer plugin eliminated those emissions but introduced warnings about the project's Android SDK configuration. The release does not silently change the SDK behavior to trade warnings.
- The sample uses Android's deprecated `Window.setDecorFitsSystemWindows` on its existing platform branch. Replacing it can change how content, system bars and the keyboard fit. The current sample has compile, shrinker and lint coverage, not a new device check, so that behavior is preserved. Seeing the same warning in debug and release compilation does not make it two separate issues.
- Local JVM and Android artifact checks do not prove current Android device behavior, hosted GitHub Actions execution, or live provider compatibility of these exact binaries. Earlier live tests are recorded separately and do not stand in for those checks. Zero lint findings is a scoped analyzer result, not a claim that the library has no vulnerabilities.
- No undocumented recovery after HTTP 405 or any replay of a refusal, generation, upload or partly delivered stream. The only connection retry is a bounded repeat of the same bootstrap GET before any HTTP response, within its existing timeout. DNS, TLS and cancellation are not retried.

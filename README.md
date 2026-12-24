<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/banner-dark.svg">
    <img alt="Gemel: Gemini Web guest sessions for Kotlin, on JVM and Android" src="assets/banner-light.svg" width="100%">
  </picture>
</p>

<p align="center">
  <a href="https://github.com/Llucs/gemel/actions/workflows/verify.yml"><img src="https://img.shields.io/github/actions/workflow/status/Llucs/gemel/verify.yml?style=flat&amp;label=Build+Status&amp;labelColor=3C4043&amp;branch=main&amp;event=push" alt="Build Status" height="28"></a>
  <a href="https://github.com/Llucs/gemel/actions/workflows/verify.yml"><img src="https://img.shields.io/github/check-runs/Llucs/gemel/main?style=flat&amp;label=Tests+Passing&amp;labelColor=3C4043&amp;nameFilter=jvm-contracts" alt="Tests Passing" height="28"></a>
  <a href="https://github.com/Llucs/gemel/actions/workflows/verify.yml"><img src="https://img.shields.io/github/check-runs/Llucs/gemel/main?style=flat&amp;label=Detekt+%2F+Quality&amp;labelColor=3C4043&amp;nameFilter=strict-quality" alt="Detekt / Quality" height="28"></a>
</p>

<p align="center">
  <a href="#-quick-start"><img src="https://img.shields.io/badge/dynamic/regex?style=flat&amp;label=Kotlin&amp;labelColor=3C4043&amp;url=https%3A%2F%2Fraw.githubusercontent.com%2FLlucs%2Fgemel%2Fmain%2Fbuild.gradle.kts&amp;search=kotlin%5C%28%22jvm%22%5C%29+version+%22%28%5B0-9%5D%5BA-Za-z0-9.%2B-%5D%2A%29%22&amp;replace=%241&amp;color=9334E6" alt="Kotlin" height="28"></a>
  <a href="#-installation"><img src="https://img.shields.io/badge/dynamic/regex?style=flat&amp;label=Android+Compatible&amp;labelColor=3C4043&amp;url=https%3A%2F%2Fraw.githubusercontent.com%2FLlucs%2Fgemel%2Fmain%2Fandroid%2Fbuild.gradle.kts&amp;search=minSdk%5Cs%2A%3D%5Cs%2A%28%5B0-9%5D%2B%29&amp;replace=API+%241%2B&amp;color=137333" alt="Android Compatible" height="28"></a>
  <a href="#-installation"><img src="https://img.shields.io/badge/dynamic/regex?style=flat&amp;label=JVM+Compatible&amp;labelColor=3C4043&amp;url=https%3A%2F%2Fraw.githubusercontent.com%2FLlucs%2Fgemel%2Fmain%2Fbuild.gradle.kts&amp;search=options%5C.release%5C.set%5C%28%28%5B0-9%5D%2B%29%5C%29&amp;replace=Java+%241%2B&amp;color=1A73E8" alt="JVM Compatible" height="28"></a>
  <a href="#-build-and-verify"><img src="https://img.shields.io/badge/dynamic/regex?style=flat&amp;label=Gradle&amp;labelColor=3C4043&amp;url=https%3A%2F%2Fraw.githubusercontent.com%2FLlucs%2Fgemel%2Fmain%2Fgradle%2Fwrapper%2Fgradle-wrapper.properties&amp;search=gradle-%28%5B0-9%5D%5BA-Za-z0-9.%2B-%5D%2A%29-%28%3F%3Abin%7Call%29%5C.zip&amp;replace=%241&amp;color=137333" alt="Gradle" height="28"></a>
</p>

<p align="center">
  <a href="https://github.com/Llucs/gemel"><img src="https://img.shields.io/github/stars/Llucs/gemel?style=flat&amp;label=GitHub+Stars&amp;labelColor=3C4043&amp;color=1A73E8" alt="GitHub Stars" height="28"></a>
  <a href="https://github.com/Llucs/gemel/forks"><img src="https://img.shields.io/github/forks/Llucs/gemel?style=flat&amp;label=GitHub+Forks&amp;labelColor=3C4043&amp;color=1A73E8" alt="GitHub Forks" height="28"></a>
  <a href="https://github.com/Llucs/gemel/graphs/contributors"><img src="https://img.shields.io/github/contributors/Llucs/gemel?style=flat&amp;label=Contributors&amp;labelColor=3C4043&amp;color=1A73E8" alt="Contributors" height="28"></a>
  <a href="https://github.com/Llucs/gemel/issues"><img src="https://img.shields.io/github/issues-raw/Llucs/gemel?style=flat&amp;label=Open+Issues&amp;labelColor=3C4043&amp;color=1A73E8" alt="Open Issues" height="28"></a>
</p>

<p align="center">
  <a href="https://github.com/Llucs/gemel/pulls"><img src="https://img.shields.io/github/issues-pr-raw/Llucs/gemel?style=flat&amp;label=Pull+Requests&amp;labelColor=3C4043&amp;color=1A73E8" alt="Pull Requests" height="28"></a>
  <a href="https://github.com/Llucs/gemel/commits/main/"><img src="https://img.shields.io/github/last-commit/Llucs/gemel/main?style=flat&amp;label=Last+Commit&amp;labelColor=3C4043&amp;color=5F6368" alt="Last Commit" height="28"></a>
  <a href="https://github.com/Llucs/gemel"><img src="https://img.shields.io/github/repo-size/Llucs/gemel?style=flat&amp;label=Repository+Size&amp;labelColor=3C4043&amp;color=5F6368" alt="Repository Size" height="28"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Llucs/gemel?style=flat&amp;label=License&amp;labelColor=3C4043&amp;color=5F6368" alt="License" height="28"></a>
</p>

<p align="center">
  <a href="#-quick-start"><b>Quick start</b></a> ·
  <a href="#-installation"><b>Installation</b></a> ·
  <a href="#-local-http-server"><b>Local server</b></a> ·
  <a href="#-build-and-verify"><b>Build</b></a> ·
  <a href="#-status-privacy-and-further-reading"><b>Docs</b></a>
</p>

Gemel is a Kotlin library for applications that need to work with the **Gemini Web guest session** on the JVM or Android. Integrate the library directly or use its local OpenAI-compatible HTTP adapter.

> [!IMPORTANT]
> Gemel uses an **unofficial guest protocol**, not Google's supported Gemini API. Provider behavior and availability can change. The library does not sign in to Google, execute proposed tools, or render model-generated artifacts.

<p align="center"><img src="assets/divider.svg" alt="" width="100%"></p>

## ✨ What you get

<table>
<tr>
<td width="50%"><b>💬 Conversations</b><br>Manages conversation state, turn IDs and selected candidates</td>
<td width="50%"><b>⚡ Streaming</b><br>Consume text as it arrives</td>
</tr>
<tr>
<td width="50%"><b>📎 Attachments</b><br>Files, data URIs and images, validated before use</td>
<td width="50%"><b>🧰 Tool calls</b><br>Proposals are validated; your app decides whether to run them</td>
</tr>
<tr>
<td width="50%"><b>🔎 Rich responses</b><br>Candidates, citations and structured artifacts</td>
<td width="50%"><b>🔌 OpenAI-compatible</b><br>A local HTTP adapter for existing clients</td>
</tr>
</table>

## 🧭 How it works

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/how-it-works-dark.svg">
    <img alt="Your Kotlin app calls Gemel directly, and OpenAI clients reach it over local HTTP. Gemel talks to a Gemini Web guest session." src="assets/how-it-works-light.svg" width="100%">
  </picture>
</p>

<p align="center"><img src="assets/divider.svg" alt="" width="100%"></p>

## 📦 Installation

| Target | Choose one dependency | Runtime |
|---|---|---|
| JVM | `io.gemel:gemel-kotlin:0.2.1` | Java 11 or later |
| Android | `io.gemel:gemel-android:0.2.1` | Android 8.0 / API 26 or later |

### 1. Add the local repository

The distribution includes a **local Maven repository** named `repository/`. It holds the released 0.2.1 JAR and AAR, built before the source refactor now on `main`. A build from `main` writes different binaries to `build/bundle-repo/` under the same 0.2.1 coordinates. Pick one repository for these coordinates and record which artifact you test.

To use the released package, copy `repository/` to your project's root and add it to `dependencyResolutionManagement.repositories` in `settings.gradle.kts`:

```kotlin
maven { url = uri(rootDir.resolve("repository")) }
google()
mavenCentral()
```

### 2. Add the dependency

On the JVM, add the following to your module's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("io.gemel:gemel-kotlin:0.2.1")
}
```

On Android, use the Android artifact instead and set `android.defaultConfig.minSdk` to at least `26`. Do not install both artifacts in the same application. Keep the Maven metadata: it declares Gson, OkHttp, Commons Compress, XZ, and jsoup, as well as Ktor CIO and the Android Zstd dependency for the AAR. Copying only a JAR or AAR does not resolve these dependencies. The distribution does not include an APK.

<p align="center"><img src="assets/divider.svg" alt="" width="100%"></p>

## 🚀 Quick start

### Check the setup (offline)

Verify the integration without a network request:

```kotlin
import gemel.OpenAiAdapter

fun main() {
    val health = OpenAiAdapter().request("GET", "/healthz")
    check(health.status == 200)
    check(health.text() == "{\"status\":\"ok\"}")
}
```

Success means `main` finishes without an `IllegalStateException`; it prints nothing.

### Send your first prompt

To send a normal request, select a model from the guest catalog and start a session. This example **contacts Gemini Web** and sends a synthetic prompt. Call blocking operations off the Android UI thread.

```kotlin
import gemel.GeminiGuest

fun main() {
    val guest = GeminiGuest()
    val model = guest.listModels().firstOrNull { it.id == "auto" }
        ?: error("The guest catalog did not offer auto")
    val chat = guest.newChat(model = model.id)
    val output = chat.generate("Reply only with the number 8172.")
    println(output.text)
}
```

On success, the program prints the text returned by the model.

### Streaming and attachments

Call `chat.stream(prompt) { delta -> ... }` to consume text as it arrives. `ChatSession` manages turn IDs and selected candidates. Callers that manage state can pass an explicit `Turn` in `GenerationOptions` to `GeminiGuest.generate`. Build attachments with `Attachment.file`, `Attachment.fromDataUri`, or the image helpers. Explicitly disable message-supplied filesystem paths with `chat.generate(messages, allowLocalPaths = false)`. The HTTP adapter always rejects local attachment paths.

<p align="center"><img src="assets/divider.svg" alt="" width="100%"></p>

## 💻 Local HTTP server

Start the JVM CLI and check that it is listening:

```bash
./gradlew installDist
build/install/gemel-kotlin/bin/gemel-kotlin --host=127.0.0.1 --port=8000
```

In another terminal:

```bash
curl --fail http://127.0.0.1:8000/healthz
```

Use `--help` for the complete flag list and the `.bat` launcher on Windows. Configure local credentials with `GEMINI_API_KEYS` (comma-separated) or repeated `--api-key`. They are credentials for **your listener**, not for Google. Set `--require-auth` to require a key on loopback, and use `--host` and `--port` to override `GEMINI_HOST` and `GEMINI_PORT`. Do not expose the experimental listener to the internet. Android's `EmbeddedOpenAiServer` requires authentication, binds only to IPv4 loopback, and should be closed when no longer in use.

### Routes

| Route | Note |
|---|---|
| `GET /healthz` | No `/v1` prefix |
| `GET /models` | Optional `/v1` prefix |
| `POST /chat/completions` | Optional `/v1` prefix |
| Conversation create, read, send and delete | Optional `/v1` prefix |

Use paths without a trailing slash. A redirect preserves the query and does not execute the operation. For tool proposals, return each result with its original `tool_call_id` and use `content: ""` on the preceding assistant message instead of `null`. Gemel validates proposed calls; the application decides whether and how to execute one.

<p align="center"><img src="assets/divider.svg" alt="" width="100%"></p>

## 🗂️ Project layout

| Source | Responsibility |
|---|---|
| `src/main/kotlin/gemel` | Guest client, session and response parsing, attachment and tool validation, and transport-neutral HTTP adapter |
| `jvm/src/main/kotlin/gemel` | JVM listener and CLI |
| [`embedded/`](embedded/) | Ktor loopback listener and socket integration tests |
| [`android/`](android/) | Android packaging of the shared core and Ktor listener |
| [`android-example/`](android-example/) | Sample chat and device diagnostics, separate from the library |

## 🔧 Build and verify

Use JDK 17 for Gradle. For Android builds, configure `ANDROID_HOME` and install SDK Platform 35 and Build Tools 35.0.0. The Gradle Wrapper and dependency repositories may need network access on first use. Local tests do not call Gemini Web.

```bash
./gradlew verifyBehavior :embedded:verifyListener installDist
./gradlew publishJvmPublicationToBundleRepository
./gradlew -PwithAndroid=true :android:publishAndroidReleasePublicationToBundleRepository
./gradlew qualityAnalysis --continue
./gradlew qualityRegression
```

The publication tasks build the checkout into `build/bundle-repo/`; they do not update the released binaries in `repository/`. `qualityAnalysis` checks the source with pinned Detekt and DiKTat versions and writes reports to `build/reports/quality/`; it fails on findings. With Python 3.9 or later installed, `qualityRegression` checks changed Kotlin production files against the reviewed 0.1.23 baseline. A passing regression check does not mean the existing findings are gone. See [Engineering quality](docs/QUALITY.md#current-source-checks) for the latest recorded source findings and their scope. Live smoke tests are separate, opt-in tasks and use synthetic inputs.

## 📚 Status, privacy, and further reading

- [Validation](docs/VALIDATION.md) distinguishes local tests, earlier live calls, Android build validation, and on-device observations. Building or shrinking an AAR is not an Android runtime test.
- [Android guide](docs/ANDROID.md) describes the sample's file picker, timing panel, and diagnostics, and what still needs a device check.
- [Behavior and coverage](docs/BEHAVIOR.md) documents supported contracts, how they are tested, and verification limits.
- [0.2.1 release notes](docs/RELEASE-0.2.1.md) describe the original package. See [current source validation](docs/VALIDATION.md#current-source-validation) for newer evidence.
- [Migration](docs/MIGRATION.md) covers the 0.2.0 API changes, artifact names, and English diagnostics.
- [Contributing](AGENTS.md) links build and review procedures, reusable skills, and [architecture decisions](docs/architecture/README.md).

Requests and attachments you submit go to Gemini Web. Use content you are allowed to share, treat model output as untrusted data, and do not use human-readable error messages as machine identifiers. Gemel does not switch identities or routes to get around a refusal, challenge, or quota.

## 📄 License

Copyright 2026 Llucs. Licensed under the [Apache License 2.0](LICENSE).

<p align="center"><img src="assets/divider.svg" alt="" width="100%"></p>

<p align="center">
  <img src="assets/gemel-mark.svg" alt="Gemel symbol" width="56"><br>
  <sub>Unofficial project, not affiliated with or endorsed by Google.</sub>
</p>

# Gemel validation

A passing local test, a normal call to Gemini Web and a run on an Android device are different kinds of evidence. [Engineering quality](QUALITY.md) documents analysis and the local candidate benchmark. The [behavior and coverage guide](BEHAVIOR.md) lists the contracts under test and the limits of those checks.

## Current source validation

The offline results below were first recorded against post-refactor `main` at `a726c98`, not the original 0.2.1 binaries in `repository/`. The 0.2.2 package includes that runtime refactor and the later follow-up suggestion change described below. See the [0.2.2 release notes](RELEASE-0.2.2.md) for checks against the bundled artifacts.

- `verifyBehavior` passed **1,137 assertions**. `GuestRequestWireTest.kt` checks all 80 positions in each of four serialized guest requests against committed fixtures. It validates the random UUID's position and format before normalizing only that value for byte comparison.
- `:embedded:verifyListener` passed over real JVM loopback sockets with a controlled backend, including required authentication, body limits, progressive SSE and a redirect that preserves the raw query without mutating state.
- The exact post-refactor JAR and the classes extracted from the AAR each passed **101 Java 11 contract cases**, plus targeted session-expiry and SSE checks. Selected public ABI checks passed. Independent JVM and Android consumers compiled the README examples; the local JVM example ran, and the live example was compiled only. Independent consumers also compiled the API guide snippets for their respective platforms, and the JVM guide listener answered `/healthz` on loopback.
- The Android sample resolved the freshly built AAR and passed compilation, R8 and release lint. The [GitHub Actions run](https://github.com/Llucs/gemel/actions/runs/51504437974) passed JVM contracts and packaged consumers; strict quality failed. [Engineering quality](QUALITY.md#current-source-checks) records the local findings separately. The `a726c98` verification did not include a device or live run.

### Follow-up suggestions in 0.2.2

The `suggestion-groups.jsonl` fixtures check the observed self-closing child shape, one escaped representation, and malformed or over-limit groups. Cumulative previews are checked at every split of the valid samples. The wire replay verifies unchanged raw response text and joined deltas; local HTTP tests verify the additive metadata in JSON and the terminal SSE frame. These local checks cover the projector used by the sample, not an Android device run of the new UI.

### Post-refactor JVM live smoke

One Java 11 smoke on December 24, 2026 used the post-refactor JAR built from the runtime source on `main` (`0d3ddbf`), before the 0.2.2 packaging update. One guest session and one generation with a synthetic marker returned the exact requested text, in one delta, and completed normally with the selected candidate marked done. Bootstrap, catalog and generation returned HTTP 200. Elapsed times from starting the probe: bootstrap headers at 0.402 s, catalog headers at 0.672 s, generation headers at 0.863 s, first body bytes at 0.866 s, first complete text frame at 11.283 s, first delta at 11.289 s, and completion at 12.278 s. No second prompt, attachment or failure probe. This is one normal call, not a benchmark or evidence for the exact packaged 0.2.2 bytes.

### Post-refactor Android observation

On December 24, 2026, a user reported building the sample from then-current `main` and running it on an Android phone. One guest-mode chat with Auto returned a complete reply with seven stream events; the timing panel showed about 24.0 s to first text and 25.0 s total. The APK hash and exact resolved library hash were not provided. This is app-level chat evidence, not a device check of the exact bundled 0.2.2 AAR, file-picker flows, cancellation or HTTP streaming.

Separate same-day, same-network phone observations on 0.1.17 and 0.1.23 showed about 20.3 s and 14 s to first text, respectively. Both showed 3.5 Flash Lite; the 0.1.23 screenshot shows Auto selected and 3.5 Flash Lite resolved. The current sample selected Auto; its resolved model was not provided. These are single calls in each case, not a controlled benchmark. The JVM smoke shows that its first useful frame arrived well after startup and initial body bytes; neither set of observations establishes a client latency regression or isolates the cause of the wait.

## Earlier local regression and artifact checks

`verifyBehavior` exercises committed behavioral fixtures and local contracts. The suite covers prompts, history, artifacts, attachments, framing, diagnostics, CLI behavior and errors. It also exercises concurrent turns, rollback, limits and TTL. A check count is not a count of distinct features. `:embedded:verifyListener` uses real JVM loopback sockets with a controlled upstream and checks authentication, body limits and progressive SSE. The first delta reaches the client before the second delta is released by the upstream.

The 0.1.22 baseline passed 872 checks and 101 scenarios per published JAR and AAR (the AAR classes ran on Java 11, not Android). A standalone Android app resolved the exact AAR and passed R8 and release lint (zero errors, three app warnings). No new provider call, device run or APK was part of 0.1.22 validation.

## 0.1.25 SSE transport cancellation

- The response writer previously treated cancellation from a client-side SSE flush as an upstream failure and attempted another write. It now handles a cancelled output sink like an I/O disconnect. It stops writing and closes the exchange. A cancellation originating from the synthetic backend still returns the same upstream error and one `[DONE]`. The healthy-path wire contract is unchanged, and the change adds no logging.
- The local suite passed **896 checks**, including failed writes, cancelled flushes, and upstream cancellation. The embedded listener passed its loopback checks. The older intermittent redirect assertion was not reproduced; this release does not make a redirect behavior change.
- A separate Java 11 probe failed against both exact 0.1.24 libraries (two attempts to write) and passed with both exact 0.1.25 libraries (one attempt). The 101 existing cases and the session-expiry probe also passed on both exact 0.1.25 libraries. The JVM signature comparison with 0.1.24 found no removed public declarations across 44 existing top-level classes per artifact.
- The standalone JVM and Android consumers resolved the exact artifacts and compiled both README examples. The Java 11 local example and CLI health check ran. The separate Android release build passed Kotlin compilation, R8 and lint (no errors; the same three sample warnings). No new APK, device test or provider call.
- Bundled JAR SHA-256: `045a4264082eb2b70e1c57bb6714e99f66d4435fe3b69e99d6b97a30d20bbe2a`. Bundled AAR SHA-256: `74ad241269c6d78d66dba51e8385abcc0ba3ecb58ada3bf072eb4fec07480327`.

## 0.1.24 session and quality checks

- A rejected overlapping request previously reset the last committed result if the session TTL elapsed while a stream was active. The 0.1.24 guard now rejects the overlap before touching committed state. The new synthetic test failed before the fix. A separate Java 11 probe reproduced it in both delivered 0.1.23 binaries and passed with both exact 0.1.24 binaries.
- Stream decoding now separates frame selection, frame state, candidate state and metadata extraction. Added tests verify standard container precedence, fallback ties and preserving candidate ordering and selection. The local suite passed **891 checks**. The loopback POST redirect returned 307, an empty body and the exact origin-relative Location including the raw query; the test checks all three and reports actual values on failure. Bounded repeat runs did not reproduce the intermittent 0.1.23 assertion failure. This is not a listener bug fix.
- The exact new JAR and the exact AAR classes each passed **101 existing Java 11 contract cases** in addition to the session probe. The JVM signature comparison found no removed public declarations across 44 existing top-level classes per artifact relative to 0.1.23. Reads of AAR classes on Java 11 are separate from Android execution.
- Both README examples compiled in standalone projects using the bundled repository. The local example and installed CLI health check ran under Java 11. The Android release consumer used the exact AAR and passed Kotlin compilation, R8 and lint (no errors; two pluralization warnings and one drawing-allocation warning in the sample). No APK was assembled, installed or distributed, and no current device or provider test was run.
- The opt-in regression gate found no new issues in two changed production files, which still contain 28 reviewed findings. The full analysis still reports 551 Detekt and 806 DiKTat findings across production and tests. See [Engineering quality](QUALITY.md) for severity, scope and next priorities.
- Bundled JAR SHA-256: `5f52de4508d325cdbcb0071640d14cf84e6c3c6fa307576dbf0d4cab71038705`. Bundled AAR SHA-256: `b97ea9dc665d514b5f432d7b54db01d084efacec792b4d7d2a0b3f948117b67b`.

## 0.1.23 quality changes

- `verifyBehavior` passed **880 checks** and the real loopback Ktor tests passed. Added checks cover the English CLI wording and session behavior during a rejected second call or failed caller callback. One run made concurrently with Android shrinking failed the embedded redirect assertion; the standalone rerun and ten consecutive diagnostic reruns passed. The cause of that one failure was not established.
- The exact bundled JAR and AAR classes each passed **101 separate scenarios under Java 11**. A clean source build produced the same class and resource payloads; the archive containers and their metadata are not claimed to be byte-for-byte reproducible. Comparing the bytecode found no removed public JVM signatures in 42 existing top-level classes per artifact. This is not a source or full ABI proof for every dependency combination.
- Both README snippets compiled in independent JVM and Android consumer projects that resolved the local Maven coordinates. The JVM health snippet ran on Java 11, and the installed JVM CLI returned HTTP 200 at `/healthz`. The live snippet was compiled only.
- The standalone Android release consumer resolved the exact AAR, compiled the sample and both snippets, and passed R8 and lint (zero errors; two pluralization warnings and one drawing-allocation warning in the sample). No APK was generated or installed. No new provider call or device run took place.
- Bundled JVM JAR SHA-256: `68865f57451a9852e41010c75bd723c6406f234c17174c39ccf9bfe72184b9b5`. Bundled Android AAR SHA-256: `2c42ef2f714e791ca60f9c9c61c7bb8dcc5545029c26d5d3cbf4ae64b32dd047`.

## Earlier releases

| Version | Finding and verified scope |
|---|---|
| 0.1.22 | The 0.1.21 parser missed chart axis mappings in two of seven local examples with nonbreaking or thin spaces. The fix passed all seven committed examples, preserved raw text, and verified selected candidate metadata in JSON and terminal SSE. Leading whitespace in `<skills>` is also supported. No artifact was rendered or loaded. |
| 0.1.21 | HTTP 307 redirects preserve raw query order, duplicates, empty values, plus signs and escapes. A canonical route handles a query; unknown routes still return 404. Redirects do not mutate conversations. `Location` stays origin-relative without reflecting the request Host. CLI subprocesses verified environment values and explicit flag precedence. |
| 0.1.20 | Enforces active string and array size limits; counts Unicode code points for strings and elements for arrays. Supports Boolean boundaries as 0 and 1 for those four limits without changing numeric range validation. The suite covered 15 scenarios, including four invalid limit types that return an early HTTP 400, before contacting the backend. Both exact artifacts passed 85 Java 11 scenarios each and the Android consumer passed R8 and lint. |
| 0.1.19 | Fixed five of eight differences in HTML entity handling, including legacy entities and out-of-range characters. The raw response remains unchanged. Attributes are decoded as inert values, not executed or fetched. Both artifacts passed 70 Java 11 checks each; Android consumer R8/lint passed. |
| 0.1.18 | Verifies remaining count and bytes before extracting ZIP members. The 11th file returns the limit error before decoding, in both JSON and SSE request modes. The limits remain ten files and 100 MiB. Four synthetic request cases and exact/insufficient byte budgets were exercised; both artifacts passed 39 Java 11 checks each, and the Android consumer passed R8 and lint. |
| 0.1.17 | Fixed five of 13 differences in numeric tool proposals, including exact integers above 2^53 and finite decimal/exponent values. Checks included inclusive and exclusive limits, nested `enum`, oversized exponent and invalid types. Both artifacts passed 31 Java 11 checks each; the Android consumer passed R8 and lint. Three multi-frame candidate metadata replays also entered regression coverage. |
| 0.1.16 | The library coordinates, executable and sample were standardized. An external Java 11 program ran 18 scenarios with each artifact. The retained result now follows candidate selection; sessions inherit temporary mode, preserve memory attachments when local paths are disabled, and do not consume a turn for rejected local paths. A standalone Android build passed R8 and lint; its internal verification build was not installed or distributed. |
| 0.1.15 | A read failure before or after the first SSE delta returns `upstream_error` and one `[DONE]`, with no false success. Previously sent text is kept. Non-streaming requests return HTTP 502. A disconnected client is not sent additional writes. Nine local cases passed in both artifacts under Java 11, including the two socket failure cases on the JVM Ktor listener. The Android consumer passed R8 and lint; no new device run. |
| 0.1.14 | Four over-limit prompts and five invalid schemas returned the expected HTTP errors. The prompt cap remains 200,000 Unicode code points. Rejection happens before starting SSE or calling the backend. Exact Android consumer passed R8 and lint. |
| 0.1.13 | ZIP Stored, Deflate, BZip2 and LZMA preserved expected names and bytes in both artifacts under Java 11. Archive paths, size and CRC remain checked. Encrypted archives are not opened; the LZMA dictionary is bounded to 32 MiB. Android consumer built with R8 and lint and passed historical 16 KiB APK alignment; it was not installed or distributed. |
| 0.1.12 | A mixed TXT/PNG/ZIP batch preserved names, extension case on collisions, ordering, MIME and content. Four invalid input cases failed before contacting the backend. Synthetic continuation verified restored IDs, selection, deltas, rollback and reset. Both Java 11 artifacts and standalone Android R8/lint passed; no device run. |
| 0.1.11 | Parser replay checked eight synthetic `script`/`style` cases, long captions and two previously received responses against their expected outputs. Parser replay does not make a network call. Both Java 11 artifacts and standalone Android R8/lint passed. |
| 0.1.10 | Standalone Android app resolved the exact AAR, passed R8 and lint and produced an internal verification build (API 26 minimum, API 35 target, only `INTERNET`, four Zstd ABIs, 16 KiB alignment). A separate signed 0.1.10 APK was distributed and tested as described below. Gemel contains no native JNI of its own. |
| 0.1.9 | Four tool and citation field cases that failed under R8 in 0.1.8 passed after explicit protocol serialization, using JVM classfile-mode R8 and Java 11. The Android app shrinker still failed in this version on missing dependencies; JVM class checks did not establish Android release readiness. A live tool test also stopped on HTTP 502; there was no retry. |
| 0.1.8 | Kept multipart assistant and tool-result text separate in continuation prompts. Local tests verified nested schemas, tool order, IDs, and rejection of missing or duplicate results. In two separate live messages, Java 11 received the expected proposals and repeated the synthetic results `7`, `ativo` and `73853`. The test calculated the result locally; the model and library did not execute a tool. |
| 0.1.7 | JVM CLI added `--option=value`, rejected missing or unexpected values, and accepted whitespace around `GEMINI_PORT`. Subprocess tests checked local auth and malformed JSON. A Java 11 installed launcher also passed one live catalog and chat request with marker `93804`. |
| 0.1.6 | Preserved trailing slashes in unquoted image attributes and supported valid international domains without changing the URL text. Local checks included two candidates and JSON/SSE selected candidate metadata. Exact AAR classes passed 14 of 16 follow-up cases on Java 11; two URL cases with raw spaces or control characters did not meet the expected results. A normal live call produced two matching markup artifacts; a prior call rewrote markup and did not pass literal comparison. |
| 0.1.5 | Corrected trailing-slash conversation routing: 307 does not execute DELETE or POST, 405 has `Allow`, and unknown suffixes give 404. Six cases passed per JVM route alias. Exact published AAR classes also passed the listener checks on Java 11. Rebuilt clean ZIP passed 310 checks. |

## Earlier live calls from the JVM

These calls used synthetic inputs, not the user's data, files, account or credentials. Local listener keys were not sent upstream. These observations are cumulative, not a repeat of every test with the current bytes. Earlier timeouts, HTTP 502 responses and an incomplete SSE response were not counted as successes. Provider challenges and quotas were not induced.

| Case | Observed result |
|---|---|
| Catalog, chat and history | The catalog included `auto`. A normal generation delivered text and at least one delta; the next turn retrieved the marker `8172` in the same conversation. This does not guarantee multiple deltas. |
| Temporary mode | A request using temporary mode returned a response. This is not evidence of provider retention policy. |
| Attachments | The provider found markers in synthetic TXT and PDF, a ZIP extracted by the client, and DOCX, XLSX and PPTX. It identified the colors of synthetic PNG, GIF and WebP images. |
| Public image URL | Kotlin downloaded a public green PNG, verified its pixels and sent it. The provider identified green. An earlier URL at another host returned HTTP 403 and was not retried. |
| Tool proposals and format correction | The provider proposed a sum with arguments 7 and 5. The caller calculated 12 and sent the result; the next response mentioned 12. A separate malformed proposal was corrected after one bounded formatting request. No tool was executed by the library. |
| 0.1.4 explicit attachment with restored history | The response recovered `74681` from the attached synthetic TXT. Upload completed at 1.331 s and the generation request started at 1.336 s. The call used the typed method used after Android file selection, not the picker UI. |
| 0.1.5 AAR classes, Java 11 | The embedded loopback listener returned `auto`, text containing `5179` and `[DONE]`. This was JVM execution of AAR classes, not Android. |
| 0.1.4 checklist | The provider returned a checklist with ID `58312`. The parser extracted the expected structured object. |
| HTTP JSON and conversations | A request returned valid JSON and the expected number. A separate request created a local conversation, sent one turn, read the retained turn and deleted the conversation. |

## Android device runs

| Version | Evidence |
|---|---|
| 0.1.0, API 37 | Six successes, seven failures. Five local cases and live catalog passed. Temporary mode hit `SocketException`; streaming and TXT/PNG uploads hit `UnknownHostException`. SSE, tools and HTTP conversations did not reach HTTP because the loopback TCP connection timed out. The cause was not established. |
| 0.1.2, API 37 | Seven local checks passed including loopback TCP/HTTP. The recorded run passed live catalog (1.42 s), direct chat (9.10 s), temporary (39.13 s), two streamed turns with preserved context (51.82 s), TXT (26.77 s), PNG (14.31 s), and combined PDF/ZIP (35.29 s). The partial report ended there. Later steps, including the DOCX/XLSX/PPTX batch, were not confirmed. |
| 0.1.3, API 37 | A live greeting using `3.5 Flash Lite` showed an Attach control (then labeled `Anexar`), first displayed text in 17.682 s and completion in 18.724 s. Partial diagnostics confirmed seven local checks, catalog (1.378 s) and direct chat (28.043 s). Temporary mode started without a recorded outcome. No confirmation of file selection, cancellation or later cases. |
| 0.1.4 | AAR identity, APK build and signature were checked. The emulator lost its connection during installation. No device test of the new timing panel was recorded for this version. |
| 0.1.10 | The separately delivered APK answered one greeting using `3.5 Flash Lite` and displayed the timing panel (then labeled `Tempos`). It recorded guest setup 1.322 s, catalog 1.721 s, generation start 1.738 s, first bytes 2.339 s, first complete text frame 3.776 s, callback 3.783 s, first draw 3.799 s and completion 4.825 s. Complete frame to first draw took 23 ms. This does not verify an upgrade install, picking a file, cancellation or typical latency. |

## Historical artifact identities

These hashes refer to earlier artifacts, not those in the current release.

| Version | Artifact | SHA-256 |
|---|---|---|
| 0.1.22 | JAR | `310f3cb5d338598c55e4ef3d4bd037781c0b12680097afb386ade342fc5c9a9f` |
| 0.1.22 | AAR | `e0fddefaf75661b490f984d23489648d2bde1a5119425738ef3a7f4744381b17` |
| 0.1.21 | JAR | `6b946d1fb25eecde86c39efea97019fe96261a8b0e32d22446e221d0cb5adc43` |
| 0.1.21 | AAR | `32d1619cba2da267dc3b3c686bd96caadd944e44b3c637905cf2bbc28a5c747f` |
| 0.1.20 | JAR | `11ee85b66c99f874c5f75dfaee452d69b22949bde7739e55e554a70e5de658ec` |
| 0.1.20 | AAR | `382a0990c61a3fe0964a6d6d4f9ec561fa9ad2c44ee52b04d618d372c4d9a9fc` |
| 0.1.19 | JAR | `e7d62bc80f84b355009faed827a9bab391b51e1b54945164b594a232b8d97d6e` |
| 0.1.19 | AAR | `6033fc863a7878e9f4c59cdfb75d83926dfe8c6c3e60a62fe6ec2ad33c00ff5a` |
| 0.1.18 | JAR | `703dc5ae34bf9890a1ce1244b9041a7cafd7510a862867d7b47ce0052abdbec3` |
| 0.1.18 | AAR | `9103a9aec1cf7dbeacfce18fb0117c735d545da7a951183b835318a2b8d11dfd` |
| 0.1.17 | JAR | `ac5106a82dc327b9577364a93505018e7a50bc48e6b94ba9bf030d6f6ff23c30` |
| 0.1.17 | AAR | `6a3523da4e3c9e2ac9c9fb827781e182f2395efb02c2d397e3573bbb55015945` |
| 0.1.16 | AAR | `8ef5b3434590eb8b624d06a4b60a7fa3c6ee4f10ad325e0a8df790d41a4002bf` |
| 0.1.15 | AAR | `32b5a95281ddd53e620314db2d18da0e42e82664f6da731c2bfcc634be1df434` |
| 0.1.14 | AAR | `d6264ae5299b2bfe331d40acbc3f6787efdafc5517d803944ab2b15266a62641` |
| 0.1.13 | AAR | `f2d6b4db1fd05e88b97fb5f7a356a49dc8361c1a72da1350247419d08fc26ead` |
| 0.1.12 | AAR | `8717ea6f2cff30032e5c06248c02473b035ce75fb91442b0075ef596851355df` |
| 0.1.11 | AAR | `e8cf6b1436b14b42ea7c3cc20dd95b3350140cdf5199a65130284af086f64a24` |
| 0.1.10 | AAR | `15b867c0a8b499338174f84d5e67eaf9b9a3d2e74deb017f9ec57c1129e927cd` |

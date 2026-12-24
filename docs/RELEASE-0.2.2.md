# Gemel 0.2.2

Gemel 0.2.2 packages the refactored JVM and Android libraries, with follow-up artifacts and expanded public API documentation. The local Maven repository now serves `io.gemel:gemel-kotlin:0.2.2` and `io.gemel:gemel-android:0.2.2`, while retaining the original 0.2.1 artifacts for existing pins. Existing public 0.2.x signatures and raw response text are unchanged. See the [migration guide](MIGRATION.md) for upgrades from 0.1.x.

## What changed since the original 0.2.1 package

- The guest client separates request serialization, request setup and transport, including cancellation and timing. Local fixtures compare all 80 positions in four serialized requests against committed expected results, normalizing only the random UUID after validating it.
- The Android sample separates conversation state, attachments, transcript rendering and validation steps. The release includes sample source, not an APK.
- Recognized follow-up groups become structured `elicitation_group` artifacts. The Android sample hides only recognized groups from the displayed reply; raw text and deltas remain available. Suggestions are data and are never submitted by Gemel.
- KDoc covers the public Kotlin entry points, inputs and response types. The [API guide](API.md) walks through the main integration flows.
- Documentation separates original release artifacts, source builds, current findings and historical evidence.

## Verification and limits

- Source verification passed 1,137 assertions and the embedded JVM loopback listener checks. The installed CLI answered the local health check on Java 11.
- Each bundled artifact passed 101 Java 11 contract checks, plus session expiration, cancelled streams and suggestion shape and preview checks. Both targets matched the reviewed selected public ABI, with only the new display helper added. An independent build from the ZIP source produced a byte-identical AAR and identical JVM JAR contents; JVM ZIP metadata can differ between builds.
- Independent JVM and Android projects compiled the README and API guide examples against the bundled JAR and AAR. The JVM health and listener examples ran locally without contacting Gemini Web. The Android sample compiled release and instrumentation sources against the exact AAR and passed R8 and lint (zero lint findings). No APK was assembled or installed as part of these checks.

| Artifact | SHA-256 |
|---|---|
| `gemel-kotlin-0.2.2.jar` | `c4ac0bb05d1ff26947503d24a4729efa21c984d8552df1063822b38046ca6877` |
| `gemel-android-0.2.2.aar` | `3a82e12a56d1707287907cf8623980c2b896b7b64ddde3e6f1ce9a84eee42770` |

See [validation](VALIDATION.md#current-source-validation) for separately scoped local, JVM live and Android device evidence. The live JVM and Android observations predate the suggestion change. They verify the earlier refactored build, not the exact bundled 0.2.2 artifacts or the new display behavior on a phone.

The strict quality gates remain nonzero because the known findings have not been hidden or suppressed. See [engineering quality](QUALITY.md#current-source-checks). Raw responses keep their markup. The display projection leaves malformed and unrecognized groups visible as plain text. Gemel does not render model HTML or execute suggestions. The unofficial guest service can change without notice; transport or service refusals are not worked around.

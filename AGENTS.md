# Working on Gemel

Gemel is a standalone Kotlin library with a Gemini Web guest client and an OpenAI-style local HTTP adapter. `src/main/kotlin/gemel` holds the shared client, wire parser, history, attachment and tool validation, and HTTP adapter. `jvm/` adds the CLI and JVM HTTP server; `embedded/` integrates Ktor for JVM embedders. `android/` builds the Android AAR and IPv4 loopback listener; `android-example/` is a separate sample consumer. See [architecture decisions](docs/architecture/README.md) and the [behavior and coverage guide](docs/BEHAVIOR.md).

## Verify changes

Use JDK 17 and the checked-in Gradle wrapper. Maven consumer bytecode targets Java 11. Android builds use API 35 and Build Tools 35.0.0. The first build may need access to the declared dependency repositories.

```sh
./gradlew --warning-mode all verifyBehavior :embedded:verifyListener installDist
./gradlew --warning-mode all --continue qualityAnalysis qualityRegression
./gradlew -PwithAndroid=true :android:publishAndroidReleasePublicationToBundleRepository
./gradlew -PwithAndroid=true -PpublishedAndroid=true -PminifiedAndroid=true \
  :android-example:minifyReleaseWithR8 :android-example:lintRelease
```

`verifyBehavior` uses committed fixtures and local fake backends. Use committed behavioral fixtures with paired inputs and expected outputs; add deterministic checks for new behavior or fixes. `:embedded:verifyListener` uses real loopback sockets. The Android consumer must resolve the published AAR rather than the source project. A build is not a device run. Keep normal verification offline with respect to Gemini Web; live tasks are opt-in and never run in CI.

## Documentation is part of the change

Every commit that changes behavior, public API, examples, structure, commands, artifact identity or reported results must update every affected document, snippet and source comment **in that same commit**. Internal refactors count when they change a documented owner, path or limitation. Do not defer the update to a follow-up or rewrite historical release evidence as current.

Before committing, review the staged diff against the [documentation checklist](skills/documentation/SKILL.md#before-each-commit). Check `README.md`, all applicable guides and architecture pages in `docs/`, relevant `skills/`, examples, and affected KDoc or diagrams. Verify changed claims against the staged code, configuration or exact artifacts. Fix stale references before committing. In the handoff, list the docs updated, or state what you checked and why none were affected.

## Contribution rules

- Write Gemel-owned code comments, docs, UI copy and diagnostics in English. Keep machine contract strings, genuine external text and meaningful locale fixtures unchanged. Update the migration guide for public API changes and record evidence or reasons for behavioral differences.
- Follow the formatting, design and performance rules in [Kotlin quality](skills/kotlin-quality/SKILL.md), and the first-reader and example checks in [documentation](skills/documentation/SKILL.md). Prefer simple code with clear ownership over layers added for form or to satisfy a metric.
- Fix the cause of a finding. Do not turn off rules, hide warnings with suppressions, remove source from checks or update the quality baseline to admit new debt. A classification is not an exclusion. Report exact remaining findings, why they remain, and toolchain warnings separately.
- Do not work around upstream refusals, challenges or rate limits. Keep auth, origin, file and resource limits intact. Do not log secrets, cookies, prompts or attachment contents. Model tool calls are proposals, never automatic execution.
- For release handoff, rebuild a fresh extraction, compare both artifacts and verify hashes, ABI and real consumer builds using the packaged binaries. Record what ran and what did not.
- Do not publish dependencies, upload artifacts, distribute an APK, or run a live provider test without separate approval. Local publication tasks only populate `build/bundle-repo`.

Procedures: [Kotlin quality](skills/kotlin-quality/SKILL.md), [testing](skills/testing/SKILL.md), [documentation](skills/documentation/SKILL.md), [security](skills/security/SKILL.md).

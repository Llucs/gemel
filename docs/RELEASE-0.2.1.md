# Gemel 0.2.1

This packaging and documentation update keeps the public API and behavior of 0.2.0. Use `io.gemel:gemel-kotlin:0.2.1` on the JVM and `io.gemel:gemel-android:0.2.1` on Android. The version changed because the sources and binary packages were rebuilt; do not mix library versions in one application. See [migration](MIGRATION.md) for the earlier breaking change from 0.1.x.

## Verification and limits

The distribution includes a local Maven repository, source, committed behavioral fixtures and an Android sample project. It does not include an APK. [Behavior and coverage](BEHAVIOR.md) describes the local contract checks. [Validation](VALIDATION.md) separates fixture tests, real JVM sockets, packaged artifact tests, Android device observations and earlier live calls. None of these proves that the release has no vulnerabilities.

The outstanding analysis and toolchain limitations from [0.2.0](RELEASE-0.2.0.md) applied to the original 0.2.1 distribution. See [current source checks](QUALITY.md#current-source-checks) for findings after the refactor on `main`. The patch does not relax analyzer settings or change the quality baseline. No new device or live provider results are implied by an updated artifact.

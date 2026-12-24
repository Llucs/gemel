# Engineering quality

Use [the README](../README.md#-installation) for the build and local Maven coordinates. The checked-in `repository/` includes the current 0.2.2 release and the original 0.2.1 artifacts. Local builds write to `build/bundle-repo/` without changing the bundled files. Use the intended version and repository, and record the artifact hash when results depend on the exact binary.

## Engineering standards

Prefer cohesive Kotlin files, four-space indentation, explicit public contracts, and narrow functions that separate parsing, validation, state, and I/O. Keep a function inline if extracting it would only add another name to remember. Use KDoc to explain public constraints or side effects that are not clear from a signature. Keep comments short and use them for ordering, compatibility, or safety decisions. Runtime text and project documentation are in English; reference fixtures keep the locale-specific data they exercise. This includes provider language settings, expected labels, international URLs and Portuguese text used to exercise localized behavior.

These decisions use the [Kotlin conventions](https://kotlinlang.org/docs/coding-conventions.html), [Android Kotlin style guide](https://developer.android.com/kotlin/style-guide), and [ECC Kotlin patterns](https://github.com/affaan-m/ECC/tree/main/skills/kotlin-patterns). The documentation uses the task-first approach of [The Good Docs Project](https://www.thegooddocsproject.dev/template/readme), [README Best Practices](https://github.com/jehna/readme-best-practices), and [Best README Template](https://github.com/othneildrew/Best-README-Template), without copying template badges or open-source license claims.

## Static analysis

```bash
./gradlew qualityAnalysis --continue
```

[Detekt](https://github.com/detekt/detekt) covers complexity, error handling, and general smells. [DiKTat](https://github.com/saveourtool/diktat) checks imports, 120-column lines, horizontal spacing, and multiple statements on one line. Its configuration explicitly disables unrelated rules because omitted rules remain active by default. This avoids redundant enforcement and blanket KDoc requirements. The build verifies the checksum of each pinned Maven Central analyzer executable before it runs, uses read-only analysis, and records XML reports in `build/reports/quality/`. The checks are intentionally not a dependency of `build`, so building the library does not require downloading the analyzers. The checks fail on findings; they are not a green signal while findings remain.

Detekt 1.23.8 uses its bundled Kotlin 2.0.21 compiler. The project compiles with Kotlin 2.1.21, so the check is source analysis, not type-resolved verification. DiKTat 2.0.0 runs separately to avoid coupling either analyzer to the project's Kotlin or Android plugins. The tool repositories' implementations and tests informed this separation. Report outputs can include offending source paths; do not publish them as a substitute for the source or build results.

### Current source checks

The recorded post-refactor run on `main` (`a726c98`) found **6 Detekt findings** (five broad exception catches and one function-count finding for `GeminiGuest`) and **0 DiKTat findings**. The changed-production comparison against 0.1.23 reports **5 new or changed** and **1 preexisting** finding. The 0.2.2 release source reproduced those counts, including after the suggestions parser and API documentation. Strict analysis and the comparator still fail. These are local counts. In the [GitHub Actions run for that revision](https://github.com/Llucs/gemel/actions/runs/51504437974), the JVM and packaged-consumer jobs passed and strict quality failed. See [current source validation](VALIDATION.md#current-source-validation) for what the tests covered.

### Historical measurements

The following releases were checked with the same analyzer versions, task options and rule settings:

| Check | 0.1.22 all files | 0.1.23 all files | 0.1.24 all files | 0.1.25 all files | 0.1.25 production |
|---|---:|---:|---:|---:|---:|
| Detekt | 560 | 555 | 551 | 552 | 530 |
| DiKTat | 853 | 816 | 806 | 805 | 576 |

Default Detekt on 0.1.22 reported 1,089 findings with its line-length check enabled. Do not compare that value directly with the selected configuration. These historical counts are findings, not confirmed defects. The 0.1.25 baseline contained these groups:

1. **Failure handling:** Review the six swallowed-exception warnings in the HTTP adapter first. Some catches intentionally translate a failure or stop writing to a disconnected client. Distinguish those from paths that unintentionally hide a failure before changing them. Review broad catches alongside local malformed-request and interrupted-stream tests.
2. **Complexity:** The 21 production complexity findings include message preparation (74), rich-content parsing (71), HTTP routing (62) and HTTP completion handling (49). Split each along a tested behavior boundary, one at a time. In 0.1.24 the stream decoder's `consume` is no longer above the threshold (43 in 0.1.23).
3. **Style:** The 576 production DiKTat entries are labeled errors by the style tool, not runtime errors. This includes 335 long lines, 235 multi-statement lines, and six import/spacing findings. Detekt reports 404 numeric literals. Name wire constants when they explain a protocol field or bound; do not change a rule or touch unrelated code just to improve the count.

### Changed-production regression check

```bash
./gradlew qualityRegression
python3 scripts/quality_regression_test.py
```

The regression check requires Python 3.9 or later. Use `-PqualityPython=/path/to/python` if the default `python3` command is unavailable. It runs the same pinned analyzers, verifies the reports and compares Kotlin production files with the 0.1.23 snapshot in `config/quality/production-baseline.json`. A file is changed if its source hash differs or if it did not exist in 0.1.23. No Git checkout is needed. A finding retains its identity if its rule, severity, message and trimmed source line match; moving a line does not create a new finding. Numbers of identical findings matter, so a duplicate does not inherit the allowance for the original.

The task fails on new or changed findings in those files, changed analyzer settings or missing/invalid analyzer results. It leaves the baseline alone. Use the report generated from the exact version under review for its counts. Tests and unchanged production files remain visible in `qualityAnalysis`, but are outside the regression gate. This is source analysis, not a proof of behavior, security or a clean repository.

The baseline was generated from the delivered 0.1.23 source ZIP (`427688eb2fabcb9ab9c3985372bc9519d181e5e701b6515a12cee292bb8dbab3`) and its complete reports with the same pinned analyzer flags. If a later baseline is needed, run full analysis on a reviewed release and use `python3 scripts/quality_regression.py snapshot --root SOURCE --reports REPORTS --baseline NEW_FILE --release VERSION`. `snapshot` refuses to overwrite a file. Review the report and baseline differences before replacing the approved file; do not refresh it to accept new debt. For a source archive analyzed with the current tasks, use `--settings-root` to identify the checkout whose analyzer task and configuration were reviewed.

## Changes and verification

The CLI separates argument parsing from startup. `ChatSession` owns turn state and `StreamState` owns response decoding. JVM and Android packaging remain separate. The public 0.2.0 API changes are documented in [Migration](MIGRATION.md). Tests exercise callback failure, protection against a second call during streaming and continued use after a failed turn. A rejected concurrent call no longer resets the previous result if the configured TTL expires during the active stream. A cancelled SSE output sink stops the response without a second write, while upstream errors keep their existing wire format. See [Validation](VALIDATION.md) for exact artifact checks and limits.

When changing coordinates, prerequisites, public examples or sample behavior, update the [README](../README.md) and linked guide in the same change. Verify snippets in separate consumers against the exact artifacts you document, using `repository/` for bundled releases and `build/bundle-repo/` for local source builds. Run the local health check. Compile the live example without running it during offline checks. Record any newer live or device results separately. Update the [behavior coverage guide](BEHAVIOR.md) when tested contracts or verification limits change.

## Performance verification

`scripts/CandidateReplayBenchmark.java` replays prebuilt synthetic frames. It checks candidate count, order and selection as it measures the whole parser. The refactor replaces a separate search for each candidate index with indexed iteration in accumulated order.

For the 0.1.22 to 0.1.23 comparison, both exact release JARs were measured on the same host with Java 11, `-Xms128m -Xmx256m -XX:+UseSerialGC -XX:ActiveProcessorCount=2`, dependencies held fixed, and fresh JVMs. Each case had three alternating process pairs, eight warmup batches per process and 11 measured batches. Values are medians of process medians, in microseconds per frame:

| Candidates | 0.1.22 | 0.1.23 |
|---:|---:|---:|
| 2 | 7.25 µs | 6.98 µs |
| 32 | 53.89 µs | 51.74 µs |
| 512 | 854.69 µs | 398.38 µs |

Process medians overlapped for 2 and 32 candidates. An earlier run with the first refactor build was slightly slower at two candidates. The 512-candidate case isolates scaling under artificial stress; it is not typical response size or evidence of faster Android or network operations. To repeat, compile the supplied benchmark with `javac --release 11` and the library plus its dependencies on the classpath. Run `CandidateReplayBenchmark` with `2`, `32`, or `512`, putting only one tested Gemel JAR on the runtime classpath. The columns printed are candidate count, minimum, median and maximum nanoseconds per frame.

A separate interleaved replay with the same settings compared the exact 0.1.23 and 0.1.24 JARs. Medians were 6.95 to 6.53 µs (2 candidates), 50.71 to 52.47 µs (32) and 400.66 to 374.81 µs (512). The first two cases had overlapping process ranges, and the 32-candidate sample was slightly slower. The large synthetic case was faster in this replay, not evidence of faster typical or on-device responses.

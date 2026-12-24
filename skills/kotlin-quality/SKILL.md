---
name: kotlin-quality
description: Write and review Gemel Kotlin with consistent style, focused design, and the pinned quality checks.
---

# Kotlin quality

## Layout and names

Follow the [Kotlin coding conventions](https://kotlinlang.org/docs/coding-conventions.html) and the [Android Kotlin style guide](https://developer.android.com/kotlin/style-guide). Use four spaces, no tabs, opening braces on the same line, one statement per line and explicit imports. Wrap long calls at argument boundaries and favor the Android guide's 100-column read target in Android code; the checked-in analyzer config defines enforced limits. Keep related overloads and helpers together in a file named for their responsibility. Use PascalCase for types, lowerCamelCase for functions and properties, and UPPER_SNAKE_CASE for named constants. Do not reformat unrelated files as part of a fix.

Write names for what values mean. For a positional wire field, cite the protocol evidence or fixture that establishes its purpose before naming it. Matching a literal proves layout, not meaning. If its purpose is unknown, retain the value and position and say that the meaning is unconfirmed. Prefer KDoc for a non-obvious public contract and short comments for a constraint the code cannot express; do not narrate the implementation.

## Types, ownership and cost

Use the [ECC Kotlin patterns](https://github.com/affaan-m/ECC/tree/main/skills/kotlin-patterns) as examples, not as a requirement to adopt a library, a pattern, or a new dependency. Prefer read-only state, typed options and narrow visibility. Validate at the input boundary; model meaningful alternatives explicitly and prefer safe null handling to `!!`. Keep cancellation visible. Use structured concurrency if introducing coroutine work, and don't move blocking I/O onto the Android UI thread. Use scope functions only when the receiver and return value are obvious; write a named local or a direct loop when clearer.

Keep the shared protocol, session and adapter rules independent of JVM and Android listener types. Extract a component when it owns a distinct job, state or boundary. Don't create an interface, wrapper or extra layer just to shuffle functions below a threshold. Reuse code where the behavior really is shared; remove obsolete paths only after checking callers. On hot paths, avoid repeated scans, copies, boxing and intermediate collections; use the simplest form that fits the input. Back a speed or allocation claim with comparable before/after runs, workload, environment and measurement method. Preserve existing observable behavior unless the change is intentional, tested and explained in [migration](../../docs/MIGRATION.md).

Apply the [documentation checklist](../documentation/SKILL.md#before-each-commit) in the same commit when ownership, public contracts or reported quality results change.

## Quality gates and report

[Detekt](https://github.com/detekt/detekt) checks design, complexity and risky patterns; [DiKTat](https://github.com/saveourtool/diktat) checks Kotlin style. Run the pinned `./gradlew --warning-mode all --continue qualityAnalysis qualityRegression`. Read `build/reports/quality/detekt.xml`, `diktat.xml` and the production comparator. Classifying a finding as carried over, toolchain-owned or deliberate does not exclude it from a strict report. Do not loosen rules, suppress findings, skip source sets or edit a baseline to accept new debt.

Report test/build failures, strict findings, comparator counts and toolchain warnings separately. For each unresolved finding or group with the same cause, give its rule, location, what was tried or why a fix is unsafe, and the next verification if one exists. A nonzero quality gate stays nonzero even if compilation and tests pass. For API changes, verify descriptors on the exact published JAR and AAR and compile consumers; see [testing](../testing/SKILL.md).

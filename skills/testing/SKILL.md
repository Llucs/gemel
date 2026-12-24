---
name: testing
description: Match Gemel changes to deterministic behavior, real listener and exact packaged consumer tests.
---

# Testing and release evidence

Apply the [documentation checklist](../documentation/SKILL.md#before-each-commit) in the same commit when tested contracts, verification scope or reported results change.

1. Treat committed input/expected-output fixtures and documented public contracts as the baseline. Compare observable results for the same inputs, including boundary and failure cases. Separate intended contract changes from regressions and explain platform or safety limits. If normalizing nondeterminism, validate the original shape first and normalize only that field. Keep the historical fixture unchanged; put new cases in separate tests. Report the scope of comparisons, not just a test total.
2. Use deterministic synthetic failures or local fake backends. Inject clocks, waiting and failures when testing timing. Run `./gradlew verifyBehavior :embedded:verifyListener`. Check SSE errors before and after a first delta, distinguish upstream failure from sink cancellation and verify terminal events. For redirects, check status, zero body, the exact raw path and query, auth and no mutation. Do not induce remote refusal or use a live provider to get test coverage.
3. For a release, publish the JVM JAR and Android AAR to `build/bundle-repo`, then rebuild from a fresh extraction of the final ZIP with its Maven repository moved aside. Compare the resulting artifacts by hashes or by every entry's contents when archive metadata makes the bytes differ. Verify the ZIP, bundled Maven metadata/checksums, exact JAR/AAR hashes, Java 11 artifact probes and selected ABI with `scripts/check_public_abi.py`. Compare affected old and new public signatures when documenting a migration.
4. Compile copied README snippets in independent consumers against the exact shipped artifacts and run the local JVM health check. Use the exact packaged AAR, not a project substitution, for the sample Kotlin and instrumentation compilation, `:android-example:minifyReleaseWithR8` and `:android-example:lintRelease`. Check which AAR hash resolved and read the lint report. For docs-only repacks, verify that executable source, build config, fixtures and every Maven entry are byte-for-byte unchanged; rerun the affected documentation and consumer checks.
5. Report source/fixture, real local socket, exact package, Android device, live provider and hosted CI evidence separately. Report known failures or unrun checks and why. Compilation, a JVM replay of AAR classes, and R8/lint are not device proof; a synthetic case is not live evidence.

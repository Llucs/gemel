---
name: documentation
description: Keep Gemel's README, examples, architecture, migration and behavior evidence accurate and useful.
---

# Documentation

## Before each commit

Update every affected document and example in the same commit as the change it describes. Review the staged diff, search for old names and assertions, follow incoming links, and use this checklist:

| If the change affects | Check and update as applicable |
|---|---|
| Public behavior, API, defaults or limits | `README.md`, `docs/BEHAVIOR.md`, `docs/MIGRATION.md`, affected guides, examples and public KDoc |
| Findings, quality gates or tool warnings | README status links or claims, `docs/QUALITY.md`, and any affected scope in `docs/BEHAVIOR.md` |
| Tests, fixtures or validation evidence | `docs/VALIDATION.md`, `docs/BEHAVIOR.md` and the affected platform guide; name the test and what it proves |
| Packaging, versions, repositories or prerequisites | README Installation and Build, `docs/QUALITY.md`, migration and platform guides, and release notes when shipping a release |
| Ownership, file paths or architectural boundaries | KDoc, source comments, `docs/architecture/`, README diagrams or layout, and references in other guides |
| Commands, flags, task names or setup | README, affected guides, `AGENTS.md`, relevant skills and code snippets |

Check changed links, render changed pages, copy and compile affected snippets, and run the checks that substantiate edited claims. Distinguish original release snapshots from current source and label results by revision and environment. If no docs are affected, state what you reviewed and why in the handoff. If a claim cannot be verified, qualify it or record the gap rather than making it current by assumption.

## README: orient, install, use, verify

Start with the problem Gemel solves, who should use it, what JVM and Android support, and the unofficial guest-protocol limit. Describe implemented behavior only. Use [The Good Docs Project README guide](https://www.thegooddocsproject.dev/template/readme) to order information by the reader's first tasks: prerequisites, installation, configuration, a first successful run, then build and verification. State what success looks like. Clearly separate a local first check from an example that contacts Gemini Web.

Use the section coverage in [Readme Best Practices](https://github.com/jehna/readme-best-practices) to check for missing setup, development, features and configuration. Give the exact current artifact names and version, local Maven layout, dependencies and platform minimums; document which settings go in which file or environment variable. Add support, license and contribution details only when backed by the repository or its owner. Put implementation details, migration, device notes and detailed coverage in their own files rather than duplicating them in the README.

Adopt the scan-friendly structure of [Best-README-Template](https://github.com/othneildrew/Best-README-Template), not its decoration. Use short paragraphs, clear headings and language-tagged code blocks. Use a table when readers need to compare choices and a diagram only when it explains a relationship better than text. Use a contents list only if it helps readers find a section. Do not ship empty sections, template placeholders, invented license or contact details, badges without checked targets, or unsupported metrics and compatibility claims.

## Keep docs tied to implementation

- Use English for Gemel-owned prose, comments, UI labels and human diagnostics. Do not translate machine contract strings (flags, environment variables, routes, JSON keys or error identifiers), genuine external text or committed fixtures. Keep locale-sensitive samples when their language or characters are what the test measures. Use KDoc for non-obvious public behavior, not for restating a signature.
- Review the README as a first-time consumer from a clean extraction. Verify commands, relative links and targets of external references. Compile the copied snippets in independent JVM and Android consumers against the exact packaged artifacts; run the offline first check, and never run a live example just to validate wording. Update examples, paths and claims in the same change as the behavior they describe.
- Link new architecture decisions from `docs/architecture/README.md` and state the rejected alternative or tradeoff and consumer impact. Update `docs/MIGRATION.md` when public signatures change.
- For behavior changes, update [coverage](../../docs/BEHAVIOR.md) and the affected validation docs. Name the fixture or test that supports each new claim. Keep fixture, runtime, toolchain and provider evidence separate; see [testing](../testing/SKILL.md).

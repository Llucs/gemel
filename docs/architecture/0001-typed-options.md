# 0001: Typed public options for 0.2.0

## Context

The 0.1.x generation and listener APIs combined long positional lists with nullable options and default overloads. A caller could swap same-typed values without a type error. Tool validation and the proposal adapter also shared a single entry point even though they do different work.

## Decision

Pass generation settings in `GenerationOptions`. Give HTTP authentication, body limits, origins and rate limits a single `OpenAiPolicy`, using `OpenAiRateLimit` for a window and request count. Place schema, value and history validation in `ToolValidation`; leave proposal and generation APIs on `ToolAdapter`.

## Consequences

This changes method descriptors and constructors. Choose a clean API rather than keeping the old overloads in 0.2.0. Recompile consumers and implement the new `GeminiBackend.generate` signature in custom backends. The [migration guide](../MIGRATION.md) maps exact old calls to their replacements. This redesign does not change the existing HTTP routes, CLI flags or tool execution responsibilities.

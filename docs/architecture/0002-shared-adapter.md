# 0002: Keep the shared adapter independent of its listeners

## Decision

Keep conversation state, request validation, response mapping and SSE behavior in the shared adapter. The JVM and Android listeners translate their own request and socket types at the boundary. The Android embedded listener binds to `127.0.0.1` and requires authentication; it is not a remote Android service.

## Consequences

Exercise parser and adapter contracts with synthetic inputs, then run a separate real Ktor loopback check for HTTP redirect, authentication, streaming and lifecycle. A standalone Android consumer build checks AAR packaging and shrinker rules. Neither a JVM replay of AAR classes nor an R8/lint pass proves Android device behavior. Do not turn a server refusal into a re-bootstrap or replay.

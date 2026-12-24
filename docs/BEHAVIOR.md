# Behavior and coverage

Gemel's local checks compare supplied inputs with committed expected outputs. Run `./gradlew verifyBehavior :embedded:verifyListener` from the project root. The fixtures do not require a provider account or traffic to Gemini Web. A passing check applies to its inputs and environment, not to every upstream response or Android device.

| Contract | What the local checks exercise | Limits |
|---|---|---|
| Conversations and sessions | Restored turn identifiers, candidate selection, rollback, concurrent turns, expiration and reset. | Provider-side availability and retention are not guaranteed. |
| Guest request serialization | Four fixtures compare all 80 positions in serialized requests; only the validated random UUID is normalized. | The fixtures establish wire layout for these inputs, not the meaning of unconfirmed fields or live compatibility. |
| Streaming and model data | Catalog records, progressive deltas, frame and metadata decoding, and terminal SSE after an upstream interruption. A cancelled output sink receives no additional writes. | Parsers keep input and traversal bounds. New or malformed upstream frames can be rejected. |
| Rich content and attachments | Text, widget and chart parsing, Unicode and entity bounds, file type and size limits, ordered ZIP expansion, and HTTP local-path rejection. | Artifacts are parsed but never rendered or executed. Image downloads keep address, redirect and format restrictions. |
| JSON and tool proposals | Strict JSON, schema and history validation, tool argument order and IDs, and one bounded correction for invalid output format. | The caller decides whether to execute a proposed tool. Upstream refusals are not retried. |
| Local HTTP and CLI | Loopback startup, authentication, routing, query-preserving redirects without mutation, request limits, JSON, and SSE over real JVM sockets. | Android listener packaging is tested separately. Compile, shrink and lint checks do not establish Android runtime behavior. |
| Transport safety | Synthetic cancellation, DNS/TLS failure and HTTP status cases, including one bounded pre-response bootstrap retry on eligible connection failures. | No undocumented HTTP recovery, upload or generation replay. No provider refusal is an integration-test target. |

See [current source validation](VALIDATION.md#current-source-validation) for the latest recorded checks and [0.2.1 release notes](RELEASE-0.2.1.md) for the original distribution. When changing a documented contract, add a fixture or local failure case that demonstrates what changed, then update this guide and the affected example. Keep unresolved coverage gaps visible.

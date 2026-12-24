# Architecture decisions

## Current source ownership

- `GuestRequestWire` builds the positional generation payload. `GuestRequests` builds HTTP requests and handles bootstrap, catalog and uploads. `GuestTransport` owns network calls, cancellation and timings.
- `ChatActivity` coordinates the sample UI. `ChatScreen` creates the views, `ChatConversation` holds the guest, session and model, `ChatAttachments` manages file selection, and `ChatTranscript` renders messages and measures drawing.
- `ValidationSuite` coordinates the sample checks. `ValidationLoopback`, `ValidationFixtures` and `ValidationLiveChecks` hold their respective checks; `ValidationReport` formats results.

## Decision records

- [0001: Typed public options for 0.2.0](0001-typed-options.md)
- [0002: Keep the shared adapter independent of its listeners](0002-shared-adapter.md)

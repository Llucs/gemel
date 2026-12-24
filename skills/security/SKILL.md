---
name: security
description: Review Gemel boundaries defensively without testing or bypassing upstream protections.
---

1. Check request size, permitted inputs, authentication and per-caller isolation before invoking the backend. Never reflect an untrusted Host header in a redirect or accept message-supplied local paths in HTTP input.
2. Keep attachment and expansion limits; do not allow URL fetches into private networks. Test rejection with deterministic local or synthetic inputs rather than probing other systems.
3. Keep tool outputs as validated proposals; the embedding application chooses whether to run anything. Do not include secrets or user content in logs or fixtures.
4. Do not retry HTTP refusals, access challenges, quota errors, TLS/DNS failures or streamed generation. The only guest transport replay is one bounded retry of the original bootstrap GET for eligible connection errors. Keep cancellation and error reporting observable in tests.

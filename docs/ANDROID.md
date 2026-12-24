# Gemel Chat on Android

The library targets Android 8.0 / API 26 or later. The distribution includes the sample source, not an APK. A new sample built from source uses `gemel.example`; it does not replace the separate 0.1.10 APK. The sample omits recognized follow-up groups from the displayed reply without changing the API text. It buffers an unfinished group in the streaming preview and keeps unrecognized content as plain text when the turn ends. Suggestions are not automatically submitted.

A source-built sample from post-refactor `main` completed one reported live chat on an Android phone before this display change. The current bundled AAR has separate build evidence; that device run was not tied to its artifact hash. See [Validation](VALIDATION.md).

## Chat and files

1. Open **Gemel Chat** and send `Remember the number 8172 and reply only with OK.`
2. Send `What number did I ask you to remember? Reply only with the number.` The second turn passes if it returns `8172`. Streaming can deliver all text in one chunk.
3. Tap **Attach** and select a synthetic text file in the Android document picker. Confirm its name and size, remove it, then select it again. Selecting a file does not send it.
4. Ask Gemini to reply with the number in the attached file without including that number in the prompt. Tap **Send** and verify the reply.

The sample allows up to five selected items, at most 20 MiB total including extracted files, and up to ten files after ZIP expansion. It accepts text, PDF, DOCX, XLSX, PPTX, JPEG, PNG, GIF, WebP, and ZIP members in these formats. It does not ask for broad storage access. The activity may restore recent visible chat history after recreation, but unsent attachments must be selected again. **New conversation** clears the local chat.

Gemini Web receives the text and files you send. Test with synthetic content. The app does not automatically resend a failed message.

## Timing and diagnostics

Open **Timing** after a chat message to see the first available headers, bytes, complete text frame, parsed text, UI assignment, first draw callback, and end of response, when observed. The first bytes can contain framing rather than text. The first draw callback is not a measurement of when physical pixels appear.

**Diagnostics** offers local and explicitly live checks. The local run checks the library without calling Gemini Web. By default the sample uses the `:android` source module. To check the packaged AAR, run `./gradlew -PwithAndroid=true :android:publishAndroidReleasePublicationToBundleRepository`, then build the sample with `-PwithAndroid=true -PpublishedAndroid=true`. The live option sends synthetic content and distinguishes local TCP/HTTP, DNS, and upstream failures. Reports record the API level, run time, library identity, and check outcomes, not the chat conversation. They include the AAR SHA-256 only in packaged mode. Reports are saved or copied by the user, never sent automatically. **Cancel tests** stops starting new diagnostic steps and preserves the partial report.

`PASSED`, `FAILED`, `SERVICE REFUSED`, and `SKIPPED` describe different outcomes. Skipped tests and refusal responses are not passes. The embedded listener binds `127.0.0.1`, requires a local key, and keeps local cleartext HTTP restricted to loopback. It uses HTTPS for Gemini Web.

## What an on-device run would prove

Verify file selection, URI reading, preview/removal, and successful submission with a consumer of the current AAR. Verify cancellation during a generation and recovery for the next request in a device test that exercises the relevant cancellation path; the diagnostics cancel button is not proof of chat cancellation. These checks cover Android behavior, not end-to-end service coverage or general performance. Earlier on-device evidence is versioned in [Validation](VALIDATION.md).

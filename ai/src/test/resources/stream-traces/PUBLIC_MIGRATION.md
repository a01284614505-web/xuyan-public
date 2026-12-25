# Public fixture migration (204)

**The historical `generated/` directory in the private development tree contains real provider responses. It is intentionally not read, copied, or published by this preparation branch. The old private staging repository must remain private. The generator produces fresh synthetic protocol events, not a redaction of old data.**

## Repeatable clean migration

1. Maintain the developer's original private tree unchanged. Make a fresh private scratch/export of the *audited final 204 source*, without carrying any commit history. Exclude the complete old `ai/src/test/resources/stream-traces/generated/` directory on the initial copy. Do not copy private ZIPs, secrets, generated build directories, or old screenshots/doc attachments.
2. From repository root, generate new events only in the empty target:

   ```sh
   python3 ai/src/test/resources/stream-traces/generate_synthetic.py \
     ai/src/test/resources/stream-traces/generated
   ```

   The generator refuses a nonempty target and never reads previous fixtures or calls any network service. It uses invented IDs, text, reserved `example.invalid` URLs, synthetic signatures, and a JPEG marker-only byte fixture (not an actual image). It covers all existing twelve replay paths: Claude ordinary/mixed server tools, Gemini ordinary/mixed/continued search/inline image, Chat Completions plain/structured metadata and Responses ordinary/server-tool lifecycle. 
3. Generate semantic snapshots with the decoder/handler of the final release candidate, not by copying previous expected files:

   ```sh
   cd ai
   UPDATE_STREAM_TRACE_SNAPSHOTS=true ../gradlew testDebugUnitTest \
     --tests me.rerere.ai.provider.stream.StreamTraceReplayTest
   ../gradlew testDebugUnitTest \
     --tests me.rerere.ai.provider.stream.StreamTraceReplayTest
   ```

   First pass must satisfy all existing semantic assertions before writing snapshots; second comparison must pass without the update flag. Do not weaken the assertions. If a synthetic event does not match protocol semantics, adjust the generator to match the decoder's documented shape; rerun from a fresh empty target. Inspect all new expected.json files for synthetic-only data and ensure no old blob SHA remains.
4. Compare all twelve expected paths, verify 24 generated files total, inspect for personal data/credentials, verify only small synthetic inline bytes, then run the full JVM regression, Android test-source compilation and release-build workflow. No live paid API requests are part of this verification.
5. Review asset licenses separately and verify source/actual APK correspondence before public release. The new public source root must not have any ancestor containing the historical private corpus. This replacement set was generated from scratch and replay-verified at the 204 candidate source. It contains all 24 generated files. When transferring it to the new clean export, exclude the original directory entirely first, then import only this verified replacement set. The entire public source tree is not yet approved.

## Coverage retained

- Client parallel tool calls with unique IDs and synthetic distinct queries; non-empty **synthetic visible reasoning**.
- Claude server-tool start/result metadata; mixed client/server ordering.
- Google function call and search continuation signatures, including trailing empty-text signature; inline JPEG MIME/base64 path via marker-only synthetic bytes.
- OpenRouter structured reasoning format/signature; OpenAI Responses summary snapshots and server-call completed/failed statuses with no invented search output.
- Decoder stable snapshot includes tool arguments, metadata, citations, usage, image MIME/byte count/hash; never requires a real provider image or token.

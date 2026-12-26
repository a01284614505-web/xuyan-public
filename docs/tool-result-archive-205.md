# Tool-result archive (205)

Settings → Preferences → General → Local tool result storage. Capacity is 64 MiB by
default; choose 32, 64, 128, or enter 8–512 MiB. The displayed usage is the sum of
compressed archive and legacy search-file lengths, not APK size. Clearing removes
only stored originals, not the database, tool-call/result IDs, retained previews,
attachments, or credentials. Capacity reduction evicts least-recently-used originals.
Restarting the app does not clear these app-private no-backup files.

External search/scrape original text is archived before the existing query-focused
extract and JSON projection. The returned citation ID is the stable source/content
hash within the conversation and assistant scope. Each result may be a source
excerpt already, not necessarily an entire web page. Existing 204 search IDs
continue to use the legacy local cache and history fallback until those originals
expire. The archive cap includes legacy search files; no new legacy writes.

All other client tool text outputs above 32,768 code units or UTF-8 bytes use
a bounded preview and original source reference, whether or not there is a shell.
Non-text parts stay in the output and tool pairing stays intact. A paged
read_tool_result (and existing read_search_result for search) opens only a result
ID in the current assistant/conversation, up to 3000 Unicode code points with
an 8192-byte serialized JSON cap. The reader does not call a model or network.
Each call reads a stream, not a complete decompressed source in memory.
The preview explicitly states whether a source could not be retained, and an
expired/missing ID returns a bounded error instead of fabricated data or automatic
re-execution. Very large sources above 32 Mi UTF-16 code units are not retained;
the preview still succeeds. The cap constrains retained compressed file lengths;
temporary write space can be up to one additional candidate file, and crash
remnants are removed on the next archive operation. Deduplication and atomic
rename are process-safe within the app. No media are archived here. A persistent reasoning run with all client tools disabled keeps its existing tool-free protocol even when local archive entries remain.

These limits apply to locally dispatched tool results; provider-native search and
server tools are outside this client boundary. This feature does not calculate
tokens, modify request-budget approval semantics, or send data to another provider.


## Review safeguards
Revision-bound memory tools keep their own existing JSON receipt and source
invalidation logic; they must never spill to the generic archive, and the generic
reader rejects old development-only memory entries. Search citations accept the
short-ID, UUID and scoped archive ID formats. Both local read aliases consume the
same search/lookup per-user-turn data allowance. Once exhausted, the model receives
an explicit no-source stop notice retaining the exact page ID and unconsumed
offset, until a later user turn; stored history and paired tool results are left
intact. The allowance is independent of the optional strict token-budget mode.

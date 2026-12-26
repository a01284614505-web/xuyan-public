# Deferred attachments (205)

Every user attachment, including a tiny file, is retained in the existing managed
local upload folder and in its original message. Provider-bound messages show a
bounded reference with name, type, byte size (when present) and an attachment ID;
documents are not automatically read or injected. No new database column, duplicated
attachment file, or server storage is required. A reference is derived from the
conversation, assistant, selected user message and attachment occurrence plus the
managed file name, so it can be rederived after restart/native backup restore
when the original message and managed file still exist. Edited or branched histories
derive their own selected-path references.

For tool-capable nonpersistent chats outside isolated RP, the model receives
read_attachment(id, offset, limit), which only resolves references from the
selected path of that request. No external connection, path argument, arbitrary
file access, or extra model/OCR invocation occurs. URL outputs and paths outside
the existing app-private upload directory cannot be read using this tool. Existing
explicit workspace/Rootfs authorization is unchanged and independent.

* UTF-8 text/source files: streaming Unicode-character pages (up to 2000 characters,
  serialized page under 8192 UTF-8 bytes), maximum readable offset 16 Mi characters.
* PDF: on-demand extraction using the existing local PDF parser, at most 2 MiB
  file, 256 pages, 16 MiB cumulative decoded bytes, and 2 Mi UTF-16 output code units.
  Malformed/unsupported files may be refused. No OCR.
* DOCX/PPTX/EPUB: existing local parsers, at most 4 MiB compressed file, at most
  16 MiB actual expanded ZIP bytes and 1024 entries; up to 2 Mi UTF-16 extracted
  text. XLS/XLSX, legacy binary Office, non-UTF-8 text, unknown binary formats and
  on-demand audio/video decoding are unsupported.
* Images: vision-capable model can receive on demand at offset 0, max 4 MiB file.
  On the initial current-input request only, supported images and Google audio/video
  may be included directly (max 2 files, 4 MiB each and 8 MiB combined). Thereafter
  they become references. A non-tool or isolated/persistent chat receives no
  attachment-reader tool; on the first request only it may see a short local UTF-8
  preview of at most two documents (1000 characters each). Historical files never
  receive this fallback. In particular, automatic re-OCR of past attachment images
  is not performed.
* Read output pages are exposed on the next request from the last unconsumed
  tool batch only, max 2 text results or 1 image. Older read results are small
  receipts preserving the original tool call/result pair in the provider copy;
  they are not replayed as full attachment pages. The saved message/tool UI remains
  intact. Models can reread a page on demand. Companion/background and compression
  requests use references without attaching the original media.
* Clearing original attachments follows the existing file manager/backup semantics;
  removed/missing originals and invalid IDs return explicit errors. No automatic
  network fetch. No new attachment-file copies are created. One bounded extracted
  complex text may be cached in memory per current request, cleared on process exit.

The source branch is not an APK build; test ordinary chats, RP/isolated RP, streaming
tool results, restore, mixed media, and small-screen behavior in the next integrated build.

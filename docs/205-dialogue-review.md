# 205 conversation/Responses review

Reviewed integration baseline `53818061ddd571ef442c4679933911faa77828a3`.

## Duplex and persistence

- Immediate user messages are written with their real message ID in the original
  conversation. The running request has an immutable history snapshot; later user
  input is appended to durable history, not silently injected into an earlier
  in-flight HTTP request.
- A completed tool batch yields at the next valid provider request boundary
  before any next model step. All its call/result pairs stay together and the
  next request keeps that tool message and later real user messages even if
  the selected history limit is small. Approval resumption targets the original
  assistant node rather than the newer user suffix.
- Stop and stale/deleted sessions are guarded by the task/session incarnation,
  and finalization flushes current history even on cancellation. An external side
  effect is not an exactly-once distributed transaction; sudden process failure
  during a tool action remains an unverified edge case.
- This is consistent with the logical turn/steer model described in the
  [Codex app-server documentation](https://learn.chatgpt.com/docs/app-server#steer-an-active-turn),
  but is not a claim to implement its wire protocol.

## Public Responses summaries

The [official Responses stream events](https://developers.openai.com/api/reference/resources/responses/streaming-events)
identify a summary part with item ID, output index, and summary index; a done
event supplies completed text. Compatible gateways sometimes omit identity or
the lifecycle.

- An explicitly provided nonblank provider item ID now persists in the reasoning
  metadata even without the item lifecycle. Conflicting index mappings do not
  steal an earlier item; the explicit item ID is still used for its own event.
- A reasoning lifecycle missing identity no longer terminates the stream. Its
  public text can be deferred by output index and bound later to a genuine ID.
  If identity never arrives, the summary is UI-only and excluded from replay.
  An event missing both meaningful identity and an output index cannot safely
  be correlated; it is not reconstructed or guessed.
- A completed summary no longer appends later duplicate deltas; a later
  authoritative item/terminal snapshot may still correct the public text without
  a duplicate display part. A deferred completed snapshot replaces rather than
  concatenates an already-seen partial delta.
- Non-streaming reasoning missing an ID keeps only genuine public summary text
  as local-only; it never forwards an opaque state or constructs a fake ID.
- Request/response payload logging defaults to disabled at the OpenAI provider
  boundary. Responses SSE and error logging obey that flag; non-stream parsing
  no longer prints the response body unconditionally. Explicit opt-in diagnostics
  still require care around sensitive content.

Tests: existing Responses request, stream, and persistent reasoning suites plus
seven synthetic compatibility cases. No network model calls or actual content
traces; Android compilation, device interaction and real gateway behavior are
not claimed by these JVM tests.

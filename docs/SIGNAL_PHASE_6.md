# Signal direct conversations

This is a development build. The standard APK includes Signal. Account setup and
the foreground connection are described in [Signal validation](SIGNAL_VALIDATION.md).
Earlier phase notes describe earlier snapshots.

## Processing a message

The account owns a single IO queue and an encrypted journal. All commands validate
the account and conversation. Text, edits and reactions enter through MessagingEngine.
Signal-specific timer and deletion commands operate on the selected inbox.
SignalWire uses the [Android message schema](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/protowire/SignalService.proto).
SignalCrypto creates separate libsignal packets per device. Retry preserves prepared
ciphertext until a device-list mismatch explicitly rejects the batch.

SignalEvents applies authenticated direct content and sent transcripts with the
same rules. The author comes from the authenticated source. Edits keep a stable
local row and map revision timestamps to it. Receipts for earlier revisions
cannot mark a newer edit read. Only one edit, reaction, timer change or remote
deletion can be pending per chat. Its result is applied locally after acceptance.
A failed update can be retried or dismissed. Dismissing an unconfirmed update
cannot recall a packet that reached the service.

Disappearing text starts its local timer at send acceptance or incoming read.
A single deadline job handles the next expiration. While the process is stopped,
encrypted data stays on disk until the next open. An occupied IO queue can delay
cleanup. Expiration removes the row and adjusts the preview and unread count.
Tombstones prevent ordinary replay and history imports from restoring removed
rows. SQLite metadata and encrypted remnants can persist. These timers cannot
prevent copying, screenshots or a recipient retaining a message.

Search decrypts pages of 64 rows on the account queue and returns up to 100 matches.
It creates no plaintext search index. Search results do not mark messages read.

## Boundaries for future work

Keep future attachments and voice notes behind a dedicated content decoder.
Authenticate and validate pointers before any download. Scope encrypted blobs,
transfer state, cancellation and expiration to the same account and message ID.
Use Signal's maintained attachment implementation and include the authenticated
pointer in the existing encrypted send and transcript paths. Never put media
bytes into the text outbox, search results or Telegram caches.

Call signaling needs its own authenticated dispatch path and a compatible
Signal calling implementation. Keep per-device offers, answers, hangups and
timeouts separate from durable chat history. Never retry a stale offer as text.
Media and calls remain disabled. No new service, worker or dependency is installed.

## Validation limits

The provider suite uses generated identities, real libsignal sessions and local
transport. Live opt-in tests only check TLS, rejection of unauthenticated access
and provisioning QR issuance. A consenting client exchange is still required
to validate delivery, reconnects and timer interoperability. Changes arriving
before their target can be lost, except that direct delete tombstones handle
deletion before original arrival. Local deletion is device-only. Earlier edit
bodies are not retained for an edit history view.

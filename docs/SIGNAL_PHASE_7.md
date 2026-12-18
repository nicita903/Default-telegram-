# Signal direct attachments

The standard debug build includes Signal. Link through Add account → Signal.
In a direct conversation, the plus button opens the DEFAULT gallery or Android
file picker. Attach up to ten items of known size, each at most 100 MiB. This
is a local limit. The service can impose smaller limits. Original files are
sent without transcoding or metadata removal, so photos can contain location
data. Use a dedicated test account and non-sensitive files during validation.

## Data flow

1. The picker supplies short-lived content access. DEFAULT streams the original
   into a padded, encrypted file under Android no-backup storage. It records
   the pointer, filename and pending state in the account's encrypted journal.
2. On connection, the provider requests a signed upload form from libsignal
   AuthMessagesService. It supports CDN 2 and 3 HTTPS locations at Signal's
   corresponding hosts. Unexpected origins and redirects fail closed.
3. After upload, the encrypted outbox sends the pointer and caption together
   to the recipient devices. A retry reuses prepared libsignal packets.
   An interrupted upload can require a new form and retransmission. Completing
   a CDN upload alone never marks a message sent.
4. Downloads start on request. Only ciphertext is written. A partial response
   must start at the stored offset. A full HTTP response replaces the partial.
   The reader verifies HMAC and SHA-256 before making content available.
5. The viewer uses verified streams. Thumbnails are sampled in memory.
   Android MediaDataSource serves video reads. Backward seeks reopen the
   stream, reverify and decrypt from the beginning. Large videos may seek
   slowly. GIF playback uses Android ImageDecoder up to 12 MiB. Larger GIFs
   have a still preview. Unsupported codecs depend on device decoders.

## Privacy and lifecycle

View-once sending requires a single supported photo or video without a reply
or caption. Sent transcripts omit the pointer. The receiver consumes the
journal entry before opening the protected viewer. A failed decode can
therefore consume the only view. The open event is queued for linked devices.
Viewed receipts to the peer follow read receipt and Ghosty settings. The
sender cannot prevent external capture or simultaneous offline opens on
different devices. No view-once thumbnails, library entries or exports are
offered. Unopened entries have a 30-day local deadline.

Timed messages remove associated files on expiry. As in Phase 6, cleanup
after a stopped process runs on reopening. Save a copy deliberately writes
plaintext to the selected Android document destination. Export is disabled
for timed and view-once items. Downloads shows the latest 100 locally cached
incoming items. The contact library includes pending and remote files.

## Source and redistribution

The attachment stream, digest and padding code is adapted from Signal Android
at revision a012ce59ad3838d4fa90c0e899cf4c59774abb6f. It uses the full
MAC and encrypted digest path. The Android service's backup and incremental
MAC paths are excluded. The AGPL-3.0-only terms and corresponding source
obligations need review before distributing this build.

- [Signal attachment streams](https://github.com/signalapp/Signal-Android/tree/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/java/org/whispersystems/signalservice/api/crypto)
- [Signal attachment padding](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/java/org/whispersystems/signalservice/internal/crypto/PaddingInputStream.java)
- [Signal CDN API](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/network/src/main/java/org/signal/network/api/CdnApi.kt)
- [Signal message schema](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/protowire/SignalService.proto)

## Validation still needed

The local tests cover libsignal session encryption, simulated transport,
file integrity, replay, cancellation and range resumption. A live provisioning
QR test does not validate authenticated attachment exchange. Use separate
screens for DEFAULT and the official primary phone. Check both directions,
albums, captions, expiration, view-once, interrupted on-device transfers and
memory during playback. Do not collect logs or screenshots containing
account data, signed addresses or messages.

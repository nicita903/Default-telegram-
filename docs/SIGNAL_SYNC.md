# Linked-device sync and unified lists

Phase 4 snapshot. See [login and message validation](SIGNAL_VALIDATION.md) for updated history support, live tests and limitations.

Build with `./gradlew "-Pdefault.enableSignal=true" :app:assembleDebug`.
The standard variant excludes the native Signal dependency. Use a dedicated test
account and review [the direct text preview](SIGNAL_MESSAGING.md) before linking.

## What appears in DEFAULT

- Chats shows All, Telegram and Signal when a Signal directory is available.
  The list keeps pinned conversations first and sorts unpinned activity by
  timestamp across providers. A long press pins or unpins a Signal row locally.
  Contact-only entries stay in Contacts until a supported message exists.
- In Contacts, tap the contact to open its conversation or tap its portrait
  for a profile card. The contact photo and name come from the primary
  device's contact record. No Signal bio, presence, last seen or Telegram
  profile actions are inferred. Similar names and phone numbers never join
  two identities. Contact pickers used by Telegram settings stay isolated.
- Manage Signal shows contact progress, manual refresh and privacy controls.
  A missing previous archive is separate from a contact download error.
  During a network outage, a previously verified local journal can open in
  cached mode. Reconnect verifies the account before enabling transmission.

## Protocol and storage

The primary device receives encrypted CONTACTS and BLOCKED requests through
libsignal's authenticated sync transport. Requests are issued at bootstrap
or by manual refresh. Incremental events are processed on the foreground
connection. The link's own public identity key is required for self traffic.
No Android address book is uploaded. Only Signal's direct CDN hosts are
allowed for contact snapshots. Redirects and HTTP caching are disabled.
Verify the encrypted digest and MAC before decrypting and parsing the
length-delimited contacts and inline photos. Limits are 16 MiB for clear
contact data and 512 KiB per retained photo. Larger photos are skipped.

Account-scoped encrypted journal records store names, photos, previews, pins,
unread counts, device state, pending updates and message history. The directory
uses opaque keys in the shared list. Incremental direct messages update a
single peer summary. Complete snapshots can remove missing contacts while
preserving their chats. Only ACI-backed records are supported. Phone-only
block entries, storage service profiles and historical archive import remain
unsupported. Metadata such as index structure and timestamps remains visible
locally. A sync failure can leave cached contact or block data stale.

The inbox handles direct sent transcripts and repeated read events including
read-before-arrival. After service acceptance, a separate encrypted queue
mirrors sent text to the user's other devices. A transcript failure cannot
requeue the original recipient message. Read forwarding respects the local
read-receipt setting and global Ghosty suppression. Incoming unsupported
content may be acknowledged without storage. Do not rely on this preview for
disappearing messages, groups, attachments, calls or background delivery.

## References

Signal Android revision `a012ce59ad3838d4fa90c0e899cf4c59774abb6f` was used for
the [wire schema](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/protowire/SignalService.proto),
[contact processing](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/app/src/main/java/org/thoughtcrime/securesms/jobs/MultiDeviceContactSyncJob.kt)
and [attachment verification](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/java/org/whispersystems/signalservice/api/crypto/AttachmentCipherInputStream.kt).
Signal's [history transfer description](https://signal.org/blog/a-synchronized-start-for-linked-devices/)
explains the separate encrypted archive. This client does not negotiate that
transfer or receive a one-time archive key.

## Validation boundary

On a dedicated live test account, the isolated ARM64 package authenticated,
restored, requested sync, received a complete contact snapshot and an empty
block list, and restored one contact and one decodable image in a fresh
process. No text was sent or received. The device was revoked and removed.
The local tests exercise protocol fixtures, a network failure during restart,
provider filters, pins, unread counts, transcript replay and stable row keys.
Real unknown-sender texts, linked-device message copies, read receipt delivery,
nonempty blocks, identity changes and contact deletion still need live testing.

A separate offline debug activity scrolled 2,000 synthetic entries using the
Signal row composable for five seconds after warm-up. Across 496 measured
frames the median was 6.74 ms and p95 was 21.21 ms. Process PSS increased
from 118,844 to 141,656 KiB. This run excludes real photos, a connected inbox
and Telegram traffic. It cannot establish steady-state memory or release
performance. Both temporary packages were removed.

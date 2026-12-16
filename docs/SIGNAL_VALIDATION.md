# Signal login and message validation

The opt-in build uses `./gradlew "-Pdefault.enableSignal=true" :app:assembleDebug`.
Open account management and choose Connect Signal. The standard QR links for
new traffic. The experimental history option requests a separate transfer
during linking. Approve only a trusted device on the primary phone.

## Implementation audit

- Phase 1 provided the provider registry, capabilities and scoped identities.
  Its unavailable provider and the flag-off build have no Signal transport.
- Phase 2 implemented native encrypted QR provisioning, registration, device
  verification, Keystore persistence and revocation. Test doubles for the
  socket and device service are confined to tests.
- Phase 3 uses real libsignal sessions and authenticated chat, a persistent
  outbox, an encrypted journal and the DEFAULT conversation controls. The
  local session tests exercise real cryptography with in-memory stores.
- Phase 4 receives authenticated self sync events, primary contact snapshots
  and linked-device transcripts. ACI-backed peers feed Chats and Contacts.
  Phone-only records, groups, media, disappearing messages and background
  delivery remain outside the supported subset.

## Current changes

Note to Self uses a sent transcript encrypted for the account's other devices.
It never uses direct recipient sending or schedules a second mirror. The
status advances only after the service accepts the sync. Replaying a transcript
does not increment unread counts. Opening the composer creates no message.

The app watches validated Android network changes only while a linked inbox is
in the foreground. An offline cache remains read-only until service verification
succeeds. A revoked device loses its provider authorization. A cached journal
can still contain sensitive local history until explicitly erased.

## Optional history

The primary must accept the [backup5 capability](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/app/src/main/java/org/thoughtcrime/securesms/linkdevice/LinkDeviceViewModel.kt)
and supply a 32-byte ephemeral backup key in provisioning field 14. DEFAULT
uses the authenticated [transfer archive endpoint](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/network/src/main/java/org/signal/network/api/LinkDeviceApi.kt)
for a bounded five-minute window. It downloads ciphertext only from the
allowed Signal CDN hosts and validates the transfer with libsignal before
decoding supported frames. Import is transactional and scoped to the
linked account. The transfer key is held in memory only. Closing the process
during transfer requires a new link. Unlinking erases the local journal.

The importer caps encrypted archives at 16 MiB, decompressed data at 128 MiB
and individual frames at 1 MiB. It skips archived, hidden, blocked, unregistered
and expiring conversations. It accepts supported plain direct text, excluding
attachments, edits as separate revisions, deleted content and pending sends.
It does not replace existing identities or import their trust decisions.
Large histories may delay live inbox updates while the transaction runs.
The standard QR cannot fetch old message history retrospectively.

## Evidence and open issues

A separate full Android debug package ran the production Signal engine through
a temporary instrumentation entry point. The QR was rendered on the PC via
an in-memory pipe. Two attempts returned to idle before registration. A fresh
attempt linked and restored successfully. The operator confirmed one DEFAULT
Note to Self appeared in official Signal. The encrypted journal contained one
incoming direct message, five sent copies for another conversation and the
outgoing self note. The test sent no recipient texts. After a foreground socket
disconnect and reauthentication, counts were unchanged and both queues empty.
Temporary instrumentation was excluded from the deliverable. The device link
was revoked and the validation package removed.

The operator's additional Note to Self after process shutdown did not appear
during the observed restart windows. No cause was established. The test did
not prove queued delivery of a specific text, direct-recipient outbound
interoperability, transport recovery during a physical outage or receipt
delivery. The full account UI was not exercised end to end.

No live archive transfer was requested. A separate local experiment encrypted
the public libsignal v0.109.2 canonical backup fixture with temporary test keys.
The validator accepted it and the importer extracted two supported rows.
Automated tests cover corruption, rollback, overlap with live rows, cached
re-verification, opt-in provisioning and self-transcript deduplication.

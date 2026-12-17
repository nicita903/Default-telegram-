# Signal login and message validation

The standard build uses `./gradlew :app:assembleDebug`. To omit Signal, set
`-Pdefault.enableSignal=false`. Account linking is always optional.
Choose **Add account → Signal** from navigation or the account screen.

### Primary phone registration

Choose **Use phone number**, select a country and enter your number. Continue creates a
production verification session. SMS and voice delivery require separate user actions.
Use the external browser for any CAPTCHA and choose DEFAULT for the return link. Enter the
code in DEFAULT. Registration is a separate confirmation and can replace your current
primary phone. Use a dedicated test number. Never share a code, PIN or challenge token.

The Signal Android [verification and registration API](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/network/src/main/java/org/signal/network/api/RegistrationApiV2.kt)
supports foreground message fetching without an FCM push token. DEFAULT uses that direct
HTTPS API for both session and registration calls, with the existing Signal trust root.
The Java registration wrapper in libsignal 0.109.2 unconditionally sets a GCM token.
Libsignal generates the ACI and PNI keys and signs the prekeys. A 423 with SVR2 credentials
can be answered with an existing PIN using the attested Signal enclave. The PIN recovery
code follows [Signal Android SVR2](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/java/org/whispersystems/signalservice/api/svr/SecureValueRecoveryV2.kt)
and its AGPL-3.0-only [HmacSIV decryptor](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/core/util-jvm/src/main/java/org/signal/core/util/crypto/HmacSIV.java).
Wrong PIN attempts can exhaust recovery. There is no new PIN enrollment, SVR backup write,
push-only verification, additional MFA, old profile restoration or primary history import.

A primary uses device ID 1. The Android Keystore vault stores the completed account.
Interrupted verification must restart. If the registration response is lost, check your
existing primary before retrying. DEFAULT does not automatically resubmit registration.
Log out erases local keys and messages without deleting the Signal account or sending
a linked-device DELETE. Regaining access requires registration.

Optional contact discovery needs explicit consent and Android Contacts permission.
On first connection and manual refresh, eligible local and Google numbers are checked
with [libsignal CDSI](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/network/src/main/java/org/signal/network/api/CdsApi.kt).
Names remain local. Only ACI results can be opened. Phone number discoverability is
off for new registrations. New message traffic starts with an authenticated foreground
chat connection. Closing the app stops this connection.

### Primary validation on 2026-12-17

An isolated ARM64 debug build registered a dedicated number. The operator confirmed
the official browser CAPTCHA, SMS verification and Connected state. The nonempty
credential and journal files were checked without reading their contents. After a
force-stop and cold launch, the operator confirmed Connected without another code.
The isolated primary app remained installed. The standard APK has its own sandbox.

The Android tests exercised both provider routes, the primary warning, country selection,
invalid number rejection, cancellation, live QR generation and Telegram authentication UI.
JVM tests checked both key stores, private field separation, the official public KBS
vector, tamper rejection and the guard against unlinking device 1. The live test did
not exercise voice delivery, locked-account recovery, contact discovery, message exchange
on the new primary, or local logout.

### QR linking

Choose **Show QR code** to link, or manage an existing link here. The standard QR links for
new traffic. The experimental history option requests a separate transfer
during linking. Approve only a trusted device on the primary phone.

## Outgoing text and profiles

Account lists the active sessions. Select Signal for privacy, contact discovery,
username lookup and logout. My profile uses the existing account pager. Signal
owner names, bios and avatars are read through libsignal and the encrypted
journal. Accounts without a decryptable profile show a provider fallback.
Name and bio editing requires an eligible Signal profile or service confirmation
that the primary has no profile. Avatar upload is unavailable.

The composer queues text through MessagingEngine and SignalProvider. A queued
row is Pending until service acceptance. Delivered and Read require receipts.
Replies can use a restored incoming session after checking its identity, sender
chain and registration. A missing session triggers device discovery. Only a
confirmed batch rejection for mismatched devices permits replacing the saved
ciphertext after a fresh key lookup. Retries after an ambiguous response keep
the original message timestamp, recipient and ciphertext. After five transport
failures the entry moves to the encrypted failed queue. A late receipt removes
the retry entry. A failed self transcript cannot requeue the recipient message.

The multi-device test previously inserted a device list into the receiving
journal. It now tests the reverse direction directly from the restored sessions.
Local tests also cover lost acknowledgments, repeated retry taps, duplicate
ciphertext rejection and late delivery. No registered device was used to verify
the new send path, fetch or edit a live profile, or exchange recipient texts.
A Signal rate-limit challenge requires additional verification. DEFAULT reports
it as a failure and does not attempt to bypass it.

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

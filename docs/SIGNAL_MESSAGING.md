# Signal direct text preview

Phase 3 snapshot. See [linked-device sync and unified lists](SIGNAL_SYNC.md) for subsequent changes.

Signal is disabled in the default build. Build the opt-in debug variant with
`./gradlew "-Pdefault.enableSignal=true" :app:assembleDebug`.
Use a dedicated test account. Linking grants DEFAULT access to account keys
and incoming traffic. Unlink from account management after testing.

## Scope

Open Manage Signal after linking. Recipient lookup requires an exact Signal
username including its numeric suffix. Only direct text conversations with
an account identifier (ACI) are supported. The account workspace reuses
DEFAULT's message bubble, composer and wallpaper. It has its own conversation
list. Telegram history and identifiers stay separate.

The authenticated chat connection runs in the foreground. An encrypted
outbox retains pending text and reuses prepared ciphertext across transient
failures. A device mismatch can require new sessions and a new encrypted
batch. Service acceptance, delivery and read receipts are distinct events.
Read receipts and typing are optional and suppressed by global Ghosty mode.
Compare safety numbers before accepting a new identity. Confirmation
cancels pending messages for the old identity.

## Security and limits

The Android journal encrypts row values before SQLite receives them. Android
Keystore wraps the journal key. The database is in no-backup storage. Index
structure, record counts, timestamps and direction can reveal metadata.
Copying text deliberately transfers it to the OS clipboard.

Outgoing traffic uses identified sending. There is no outgoing sealed sender,
background delivery, synchronization of sent copies across the sender's own
devices, or long-term signed prekey rotation. Unsupported payloads can be
acknowledged without being displayed or retained on this device. This
includes disappearing messages, stories, groups and attachments.

## Validation boundary

The isolated Android test linked with primary approval, restored after process
termination, connected to authenticated chat, uploaded prekeys and unlinked.
Username lookup found no recipient. No user text was queued or sent.
The local SignalCryptoTest uses libsignal with in-memory storage and local
devices. It cannot verify delivery through the production service.

Before release, verify bidirectional text against a consenting second account,
including multiple recipient devices, receipts, replies, identity replacement,
offline enqueue, restart, reconnection and replay. Verify history and pagination
on Android, check both themes and Ghosty suppression, and review key lifecycle
and service compatibility before using personal accounts.

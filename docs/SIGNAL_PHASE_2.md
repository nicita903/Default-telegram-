# Native Signal account linking in DEFAULT

## Scope and build

On branch `fix`, the standard build excludes the Signal module, repository and account UI.
The opt-in build requires JDK 21, the existing DEFAULT native prerequisites and access to
Signal's Maven repository. Run from PowerShell in the repository root.

```powershell
.\gradlew.bat "-Pdefault.enableSignal=true" :app:assembleDebug :providers:signal:test
```

Open the account dialog and choose **Connect Signal** and **Show QR code**. On a primary
device use Signal's Linked Devices screen. Use a dedicated test account for development.
The link creates a real device and can change account-wide capabilities. No messages will
be consumed or acknowledged. This build has no message sync, one-time prekey replenishment,
backup import, contact sync, push, calling, encrypted device name or conversation UI.
Unlink before disabling the build flag. Omitting the flag does not revoke a remote device
or erase its record.

## Native dependencies and provenance

The opt-in module uses org.signal:libsignal-client and the Android app adds
org.signal:libsignal-android. Both are pinned to 0.109.2 from
[Signal's Maven repository](https://build-artifacts.signal.org/libraries/maven/).
SHA-256 digests of the resolved files matched direct downloads during development.

| Artifact | SHA-256 |
| --- | --- |
| Client JAR | `504265e9b1254e4a6af3abc4d4a02a85c14ece5e72c7293ae94516e5fc93f17d` |
| Android AAR | `7530b95a46c3f47ecee1e5024fe08b235cd58759478b95ddd14a33dba3f1eb68` |
| Signal Messenger CA (DER) | `ddb0f92bb95c8d6fd202ea6e8cc5ccd182b544f8cd696f47d580659ddc9df65a` |

The public CA was exported from Signal Android's
[whisper.store](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/app/src/main/res/raw/whisper.store).
Only the Signal account HTTPS client uses it. Keep hostname validation on and review CA
rotation on upgrades. Provisioning uses libsignal's production network stack directly.
The AAR contains arm64-v8a, armeabi-v7a, x86 and x86_64. The opt-in APK targets arm64-v8a
to match the checked Telegram native inventory. Desktop and testing JNI binaries are excluded.
The local r28c NDK strips symbols when available. Core library desugaring is enabled only
for this build. Protobuf decoding uses protobuf-javalite, and Android supplies org.json.

[libsignal](https://github.com/signalapp/libsignal/tree/v0.109.2) disclaims third-party support.
Its [AGPLv3 license](https://github.com/signalapp/libsignal/blob/v0.109.2/LICENSE) is included in
the opt-in APK along with the AAR acknowledgments. Signal Android is also AGPLv3.
Review licensing of the combined work, corresponding source, third-party notices and service
access terms before distribution. The project has not selected a distribution license.

## Account lifecycle

- Reference implementations include [provisioning](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/java/org/whispersystems/signalservice/api/provisioning/ProvisioningSocket.kt),
  [message fields](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/libsignal-service/src/main/protowire/Provisioning.proto)
  and [registration V2](https://github.com/signalapp/Signal-Android/blob/a012ce59ad3838d4fa90c0e899cf4c59774abb6f/lib/network/src/main/java/org/signal/network/api/RegistrationApiV2.kt).
- A one-use libsignal receiver waits at most 90 seconds. Leaving the QR screen cancels
  the pending socket. Acceptance starts a non-interruptible registration step to avoid
  discarding a committed credential. Recovery after process death or a lost registration
  response may require removing an orphan device on the primary phone.
- The provider checks identity key pairs, creates EC and Kyber signed prekeys with
  libsignal, and submits only public registration material and the approval code.
  No backup capabilities are advertised. Sync-only fields are discarded.
- One local slot stores a random local account ID, service IDs, device credentials,
  registration IDs, identity keys, profile key and signed prekey records in a single
  AES-256-GCM envelope in noBackupFilesDir/signal. Android Keystore generates the
  non-exportable key. There is no message database. Key loss or invalid ciphertext
  requires explicit local deletion. No plaintext fallback is available.
- On startup after app unlock, and when reopening a linked account, an authenticated GET
  must list the assigned device before displaying Linked. This is a point-in-time
  verification. No persistent connection or revocation polling runs. The provider has
  no messaging capabilities. An authenticated DELETE targets only the secondary device.
  If that fails, local-only deletion requires separate confirmation and leaves remote
  revocation to the primary phone.

## Validation boundaries

Ordinary tests use real libsignal keys, envelope encryption/decryption and signatures with
in-memory storage and simulated service responses. Set `DEFAULT_SIGNAL_LIVE_TEST=1` for
`:providers:signal:test` to also obtain a temporary production address, round-trip a QR
in memory, disconnect, and check that the HTTPS endpoint requires authentication.
The live tests never approve a link or submit registration.

An isolated Android test installation verified Keystore persistence across process restarts,
tamper rejection, deletion and live address cancellation on arm64. The installed DEFAULT
app was left untouched. Still required for end-to-end validation are primary approval,
actual device registration, authenticated restoration after a cold start, remote unlink
and visual review of both themes. Do not equate the local tests with those checks.

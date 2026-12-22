package com.vector.messenger.signal

import org.json.JSONArray
import org.json.JSONObject
import org.signal.libsignal.metadata.SealedSessionCipher
import org.signal.libsignal.metadata.certificate.CertificateValidator
import org.signal.libsignal.net.*
import org.signal.libsignal.protocol.*
import org.signal.libsignal.protocol.ecc.*
import org.signal.libsignal.protocol.kem.*
import org.signal.libsignal.protocol.message.*
import org.signal.libsignal.protocol.state.*
import java.util.UUID

internal typealias Packet = SingleOutboundMessage<CiphertextMessage>
internal fun <T> RequestResult<T, *>.value(): T = when (this) {
    is RequestResult.Success -> result
    is RequestResult.NonSuccess -> throw Rejected(error)
    is RequestResult.ApplicationError -> throw Rejected(cause)
    is RequestResult.RetryableNetworkError -> throw networkError
}
internal class Rejected(error: Any? = null) : Exception() {
    val reason = when (error) {
        is ServiceIdNotFoundException -> "Recipient unavailable or missing Signal prekeys."
        is RateLimitChallengeException -> "Signal requires an anti-spam challenge before sending."
        is MismatchedDeviceException -> "Recipient devices changed. Retry to refresh their keys."
        is UnexpectedResponseException -> "Signal returned an unexpected response."
        else -> "Signal could not complete this request."
    }
}

internal fun replenish(db: SignalJournal, record: JSONObject, service: AuthKeysService) {
    val counts = service.getPreKeyCount().get(30, java.util.concurrent.TimeUnit.SECONDS).value()
    fun fill(prefix: String, kind: ServiceId.Kind, ecCount: Int, pqCount: Int) {
        if (minOf(ecCount, pqCount) >= 10) return
        val keys = SignalSessions(db, record, prefix)
        val ec = mutableListOf<PublicEcPreKey>()
        val pq = mutableListOf<PublicKemPreKey>()
        db.atomic {
            val cursor = "$prefix/next"
            val start = db[cursor]?.decodeToString()?.toInt() ?: 2
            check(start < 0xffff00)
            repeat(32) {
                val id = start + it
                if (ecCount < 10) {
                    val key = PreKeyRecord(id, ECKeyPair.generate())
                    keys.storePreKey(id, key)
                    ec.add(PublicEcPreKey(key))
                }
                if (pqCount < 10) {
                    val key = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
                    val signature = keys.identityKeyPair.privateKey.calculateSignature(key.publicKey.serialize())
                    val item = KyberPreKeyRecord(id, System.currentTimeMillis(), key, signature)
                    keys.storeKyberPreKey(id, item)
                    pq.add(PublicKemPreKey(item))
                }
            }
            db[cursor] = (start + 32).toString().encodeToByteArray()
        }
        if (ec.isNotEmpty()) service.setOneTimeEcPreKeys(kind, ec).get(30, java.util.concurrent.TimeUnit.SECONDS).value()
        if (pq.isNotEmpty()) service.setOneTimeKemPreKeys(kind, pq).get(30, java.util.concurrent.TimeUnit.SECONDS).value()
    }
    fill("aci", ServiceId.Kind.ACI, counts.aciEcPreKeyCount, counts.aciKemPreKeyCount)
    if (record.has("pni")) fill("pni", ServiceId.Kind.PNI, counts.pniEcPreKeyCount, counts.pniKemPreKeyCount)
}

/** The outbox records the exact ratchet output before the first network write. */
internal class SignalCrypto(val db: SignalJournal, val keys: SignalSessions) {
    private val validator by lazy {
        // Signal-Desktop config/production.json serverTrustRoots, reviewed 2026-12-15.
        CertificateValidator(listOf("BXu6QIKVz5MA8gstzfOgRQGqyLqOwNKHL6INkv3IHWMF",
            "BUkY0I+9+oPgDCn4+Ac6Iu813yvqkDr/ga8DzLxFxuk6").map { ECPublicKey(it.unbase()) })
    }

    fun devices(peer: String) = db.json("devices/" + token(peer))?.getJSONArray("ids")?.let { ids ->
        List(ids.length()) { ids.getInt(it) }
    } ?: keys.establishedDevices(peer)

    fun establish(peer: String, identity: IdentityKey, bundles: List<PreKeyBundle>) {
        if (peer == keys.self) require(identity == keys.identityKeyPair.publicKey && bundles.none { it.deviceId == keys.local.deviceId })
        require(bundles.isNotEmpty() && bundles.map { it.deviceId }.distinct().size == bundles.size)
        db.atomic {
            keys.checkPeer(peer, identity)
            val ids = JSONArray()
            bundles.forEach { bundle ->
                require(bundle.identityKey == identity && bundle.deviceId in 1..127)
                val remote = SignalProtocolAddress(peer, bundle.deviceId)
                val session = keys.loadSession(remote)
                if (!session.hasSenderChain() || session.remoteRegistrationId != bundle.registrationId ||
                    session.remoteIdentityKey != identity || session.localIdentityKey != keys.identityKeyPair.publicKey)
                    SessionBuilder(keys, remote, keys.local).process(bundle)
                ids.put(bundle.deviceId)
            }
            db.put("devices/" + token(peer), JSONObject().put("ids", ids))
        }
    }

    fun storyPackets(peer: String, body: ByteArray,
        certificate: org.signal.libsignal.metadata.certificate.SenderCertificate): List<SingleOutboundSealedSenderMessage> = db.atomic {
        check(keys.pending(peer) == null && peer != keys.self)
        check(certificate.senderUuid == keys.self && certificate.senderDeviceId == keys.local.deviceId &&
            certificate.senderE164.isEmpty)
        validator.validate(certificate, System.currentTimeMillis())
        val sealed = SealedSessionCipher(keys, UUID.fromString(keys.self), null, keys.local.deviceId)
        devices(peer).map { id ->
            val address = SignalProtocolAddress(peer, id)
            val session = SessionCipher(keys, keys.local, address)
            SingleOutboundMessage(id, session.remoteRegistrationId, sealed.encrypt(address, certificate, body))
        }.also { check(it.isNotEmpty()) }
    }

    fun packets(peer: String, plaintext: ByteArray, outbox: String?): List<Packet> = db.atomic {
        check(keys.pending(peer) == null)
        val saved = outbox?.let { db.json(it) }
        val cached = saved?.optJSONArray("packets")
        if (cached != null) {
            check(saved.getString("identity") == keys.known(peer)!!.serialize().base64())
            return@atomic List(cached.length()) {
                val item = cached.getJSONObject(it)
                val bytes = item.getString("data").unbase()
                val message: CiphertextMessage = if (item.getBoolean("pre")) PreKeySignalMessage(bytes) else SignalMessage(bytes)
                SingleOutboundMessage(item.getInt("device"), item.getInt("registration"), message)
            }
        }
        val packets = devices(peer).map { id ->
            val cipher = SessionCipher(keys, keys.local, SignalProtocolAddress(peer, id))
            SingleOutboundMessage(id, cipher.remoteRegistrationId, cipher.encrypt(plaintext))
        }
        check(packets.isNotEmpty())
        if (saved != null) {
            val encoded = JSONArray()
            packets.forEach {
                encoded.put(JSONObject().put("device", it.deviceId).put("registration", it.registrationId)
                    .put("pre", it.message is PreKeySignalMessage).put("data", it.message.serialize().base64()))
            }
            db.put(outbox, saved.put("packets", encoded).put("identity", keys.known(peer)!!.serialize().base64()))
        }
        packets
    }

    // Only call with content authenticated by decrypt(). The PNI identity signs the sender's ACI key.
    fun verifiedPhoneIdentity(sender: String, proof: ByteArray): String? {
        val fields = runCatching { Fields(proof) }.getOrNull() ?: return null
        val uuid = fields.blobs[1]?.takeIf { it.size == 16 } ?: return null
        val pni = ServiceId.Pni.parseFromFixedWidthBinary(byteArrayOf(1) + uuid).toServiceIdString()
        val signature = fields.blobs[2]?.takeIf { it.size == 64 } ?: return null
        if (keys.pending(pni) != null || keys.pending(sender) != null || db.blocked(pni) || db.blocked(sender)) return null
        val phoneKey = keys.known(pni) ?: return null
        val accountKey = keys.known(sender) ?: return null
        return pni.takeIf { phoneKey.verifyAlternateIdentity(accountKey, signature) }
    }

    fun decrypt(envelope: Fields): Pair<String, Fields>? {
        val content = envelope.blobs.getValue(8)
        val type = envelope.numbers.getValue(1).toInt()
        if (type == 6) {
            val sealed = SealedSessionCipher(keys, UUID.fromString(keys.self), null, keys.local.deviceId)
            val result = sealed.decrypt(validator, content, envelope.numbers.getValue(10))
            if (result.groupId.isPresent) return null
            return result.senderUuid to SignalWire.parse(result.paddedMessage)
        }
        val peer = envelope.aci(19, 11) ?: return null
        val address = SignalProtocolAddress(peer, envelope.numbers.getValue(7).toInt())
        val cipher = SessionCipher(keys, keys.local, address)
        val plaintext = when (type) {
            1 -> cipher.decrypt(SignalMessage(content))
            3 -> cipher.decrypt(PreKeySignalMessage(content))
            else -> return null
        }
        return peer to SignalWire.parse(plaintext)
    }
}

package com.vector.messenger.signal

import org.json.JSONObject
import org.signal.libsignal.protocol.*
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator
import org.signal.libsignal.protocol.state.*
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore

internal class IdentityChanged(val peer: String, val replacement: IdentityKey) : Exception()

/** Libsignal calls these synchronously inside the same transaction as the inbox or outbox. */
internal class SignalSessions(
    private val db: SignalJournal, private val record: JSONObject, private val prefix: String = "aci"
) : InMemorySignalProtocolStore(
    pair(record.getString(prefix + "Identity").unbase()),
    record.getInt(if (prefix == "aci") "registrationId" else "pniRegistrationId")
) {
    companion object {
        private fun pair(bytes: ByteArray): IdentityKeyPair {
            val secret = try { ECPrivateKey(bytes) } finally { bytes.fill(0) }
            return IdentityKeyPair(IdentityKey(secret.getPublicKey()), secret)
        }
    }

    val self = record.getString(prefix)
    val local = SignalProtocolAddress(if (prefix == "aci") self else "PNI:$self", record.getInt("deviceId"))
    var conflict: IdentityChanged? = null
    private val last = KyberPreKeyRecord(record.getString(prefix + "PqLastResortPreKey").unbase())
    init {
        val signed = SignedPreKeyRecord(record.getString(prefix + "SignedPreKey").unbase())
        storeSignedPreKey(signed.id, signed)
    }

    private fun session(address: SignalProtocolAddress) = "$prefix/session/${token(address.name)}/${address.deviceId}"
    // Incoming prekey messages establish a usable reply session even before a directory lookup.
    fun establishedDevices(peer: String): List<Int> {
        val identity = known(peer) ?: return emptyList()
        return db.keys("$prefix/session/${token(peer)}/", limit = 128).mapNotNull { key ->
            val id = key.substringAfterLast('/').toIntOrNull() ?: return@mapNotNull null
            val session = loadSession(SignalProtocolAddress(peer, id))
            id.takeIf { id in 1..127 && session.hasSenderChain() && session.remoteIdentityKey == identity &&
                session.localIdentityKey == identityKeyPair.publicKey && session.remoteRegistrationId > 0 }
        }.sorted()
    }

    override fun loadSession(address: SignalProtocolAddress) = db[session(address)]?.let(::SessionRecord) ?: SessionRecord()
    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) { db[session(address)] = record.serialize() }
    override fun containsSession(address: SignalProtocolAddress) = db[session(address)] != null
    override fun deleteSession(address: SignalProtocolAddress) { db[session(address)] = null }
    override fun deleteAllSessions(name: String) {
        db.keys("$prefix/session/${token(name)}/", limit = 128).forEach { db[it] = null }
    }

    private fun identity(peer: String) = "identity/" + token(peer)
    fun known(peer: String) = db[identity(peer)]?.let { IdentityKey(it) }
    fun pending(peer: String) = db["changed/" + token(peer)]?.let { IdentityKey(it) }
    fun checkPeer(peer: String, key: IdentityKey) {
        if (peer == self) require(key == identityKeyPair.publicKey)
        val previous = known(peer)
        if (previous != null && previous != key) throw IdentityChanged(peer, key)
        if (previous == null) db[identity(peer)] = key.serialize()
    }

    override fun getIdentity(address: SignalProtocolAddress) = known(address.name)
    override fun isTrustedIdentity(address: SignalProtocolAddress, key: IdentityKey, direction: IdentityKeyStore.Direction): Boolean {
        if (address.name == self) return key == identityKeyPair.publicKey
        val old = known(address.name)
        if (old != null && old != key) {
            conflict = IdentityChanged(address.name, key)
            return false
        }
        return true
    }
    override fun saveIdentity(address: SignalProtocolAddress, key: IdentityKey): IdentityKeyStore.IdentityChange {
        checkPeer(address.name, key)
        return IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
    }
    override fun recordReceivedIdentity(address: SignalProtocolAddress, key: IdentityKey) {
        checkPeer(address.name, key)
    }

    fun safety(peer: String): String? {
        val key = pending(peer) ?: known(peer) ?: return null
        return NumericFingerprintGenerator(5200).createFor(2,
            ServiceId.Aci.parseFromString(self).toServiceIdBinary(), identityKeyPair.publicKey,
            ServiceId.Aci.parseFromString(peer).toServiceIdBinary(), key).displayableFingerprint.displayText
    }

    fun confirm(peer: String, compared: String) {
        require(compared == safety(peer))
        pending(peer)?.let {
            deleteAllSessions(peer)
            db["devices/" + token(peer)] = null
            db[identity(peer)] = it.serialize()
            db["changed/" + token(peer)] = null
        }
        db["verified/" + token(peer)] = known(peer)!!.serialize()
    }

    override fun loadPreKey(id: Int) = db["$prefix/ec/$id"]?.let(::PreKeyRecord) ?: throw InvalidKeyIdException("Missing prekey")
    override fun storePreKey(id: Int, key: PreKeyRecord) { db["$prefix/ec/$id"] = key.serialize() }
    override fun containsPreKey(id: Int) = db["$prefix/ec/$id"] != null
    override fun removePreKey(id: Int) { db["$prefix/ec/$id"] = null }
    override fun loadKyberPreKey(id: Int) = if (id == last.id) last else
        db["$prefix/pq/$id"]?.let(::KyberPreKeyRecord) ?: throw InvalidKeyIdException("Missing KEM prekey")
    override fun containsKyberPreKey(id: Int) = id == last.id || db["$prefix/pq/$id"] != null
    override fun storeKyberPreKey(id: Int, key: KyberPreKeyRecord) { db["$prefix/pq/$id"] = key.serialize() }
    override fun markKyberPreKeyUsed(id: Int, signedId: Int, base: ECPublicKey) {
        val marker = "$prefix/used/$id/$signedId/" + token(base.serialize().base64())
        if (db[marker] != null) throw ReusedBaseKeyException()
        db[marker] = byteArrayOf(1)
        if (id != last.id) db["$prefix/pq/$id"] = null
    }
}

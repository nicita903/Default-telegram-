package com.vector.messenger.signal

import com.google.protobuf.CodedInputStream
import org.json.JSONObject
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal fun ByteArray.base64(): String = Base64.getEncoder().encodeToString(this)

/** Public registration payload and private local record have separate allowlists. */
internal class DeviceRegistration(plaintext: ByteArray, requestHistory: Boolean = false) {
    // Never serialize the one-time transfer key into the durable account credential.
    internal val historyKey: ByteArray?
    private val random = SecureRandom()
    private val fields = mutableMapOf<Int, ByteArray>()
    private val attributes = JSONObject().put("fetchesMessages", true)
    val request = JSONObject().put("accountAttributes", attributes)
    val record = JSONObject().put("localId", UUID.randomUUID().toString())
    val username: String
    val password = ByteArray(18).also(random::nextBytes).let { bytes ->
        try { bytes.base64() } finally { bytes.fill(0) }
    }

    init {
        try {
            val input = CodedInputStream.newInstance(plaintext)
            var version = 0
            while (!input.isAtEnd) {
                val tag = input.readTag()
                val field = tag ushr 3
                when {
                    tag == 72 -> version = input.readUInt32()
                    field in listOf(1, 2, 3, 4, 6, 8, 10, 11, 12, 17, 18) || (field == 14 && requestHistory) -> {
                        require(tag and 7 == 2 && field !in fields)
                        fields[field] = input.readByteArray()
                    }
                    else -> require(input.skipField(tag))
                }
            }
            require(version == 1)
            val aci = requireNotNull(identifier(8, 17))
            val pni = identifier(10, 18)
            val number = fields[3]?.decodeToString()
            require((pni != null) == (number != null))
            require((pni != null) == (11 in fields) && (pni != null) == (12 in fields))
            if (number != null) require(number.matches(Regex("[+][1-9][0-9]{1,14}")))
            username = aci
            attributes.put("capabilities", JSONObject().put("optionalPhoneNumber", pni == null))
            val code = fields.getValue(4).decodeToString(throwOnInvalidSequence = true)
            require(code.isNotBlank())
            request.put("verificationCode", code)
            record.put("aci", aci).put("pni", pni).put("password", password)
            val profile = fields.getValue(6)
            require(profile.size == 32)
            record.put("profileKey", profile.base64())
            prepareKeys("aci", 1, 2, "registrationId")
            if (pni != null) prepareKeys("pni", 11, 12, "pniRegistrationId")
            historyKey = fields[14]?.also { require(it.size == 32) }?.copyOf()
        } finally {
            fields.values.forEach { it.fill(0) }
            fields.clear()
            plaintext.fill(0)
        }
    }

    private fun identifier(text: Int, binary: Int): String? {
        val uuid = fields[text]?.let { UUID.fromString(it.decodeToString()) }
        val bytes = fields[binary]?.let {
            require(it.size == 16)
            ByteBuffer.wrap(it).run { UUID(long, long) }
        }
        require(uuid == null || bytes == null || uuid == bytes)
        return (bytes ?: uuid)?.toString()
    }

    private fun prepareKeys(prefix: String, publicField: Int, privateField: Int, registration: String) {
        val privateBytes = fields.getValue(privateField)
        require(privateBytes.size == 32)
        val identity = ECPrivateKey(privateBytes)
        require(identity.getPublicKey().serialize().contentEquals(fields.getValue(publicField)))
        generatePreKeys(record, request, prefix, registration, identity, random)
    }

    companion object {
        internal fun generatePreKeys(record: JSONObject, request: JSONObject, prefix: String, registration: String,
                                     identity: ECPrivateKey, random: SecureRandom) {
            val privateBytes = identity.serialize()
            val attributes = request.getJSONObject("accountAttributes")
            val registrationId = 1 + random.nextInt(16380)
            attributes.put(registration, registrationId)
            record.put(registration, registrationId).put(prefix + "Identity", privateBytes.base64())
            privateBytes.fill(0)
            val ec = ECKeyPair.generate()
            val kem = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
            val now = System.currentTimeMillis()
            val signed = SignedPreKeyRecord(1, now, ec, identity.calculateSignature(ec.publicKey.serialize()))
            val pq = KyberPreKeyRecord(1, now, kem, identity.calculateSignature(kem.publicKey.serialize()))
            fun add(suffix: String, id: Int, key: ByteArray, signature: ByteArray, serialized: ByteArray) {
                request.put(prefix + suffix, JSONObject().put("keyId", id)
                    .put("publicKey", key.base64()).put("signature", signature.base64()))
                record.put(prefix + suffix, serialized.base64())
                serialized.fill(0)
            }
            add("SignedPreKey", signed.id, ec.publicKey.serialize(), signed.signature, signed.serialize())
            add("PqLastResortPreKey", pq.id, kem.publicKey.serialize(), pq.signature, pq.serialize())
        }
    }

    fun accept(response: JSONObject) {
        // V2 guarantees the device ID. Validate optional echoes before using the credential.
        if (response.has("uuid")) require(response.getString("uuid") == record.getString("aci"))
        if (response.has("pni")) require(response.opt("pni")?.takeUnless { it == JSONObject.NULL } == record.opt("pni"))
        val device = response.getInt("deviceId")
        require(device in 2..127)
        record.put("deviceId", device)
    }
}

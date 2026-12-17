package com.vector.messenger.signal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.signal.libsignal.protocol.ecc.ECPublicKey

class PrimaryRegistrationTest {
    @Test fun nationalAndInternationalFormats() {
        assertEquals("+442079460018", SignalNumbers.parse("020 7946 0018", "GB"))
        assertEquals("+12025550123", SignalNumbers.parse("+1 (202) 555-0123", "GB"))
        assertNull(SignalNumbers.parse("123", "US"))
        assertNull(SignalNumbers.parse("tel:2025550123", "US"))
        assertTrue(SignalNumbers.regions().contains("GB" to 44))
    }

    @Test fun identitiesAndSignedPrekeysAreSeparatedFromPrivateMaterial() {
        val registration = PrimaryRegistration("local-test", null, "GB", false)
        val body = registration.request
        val local = registration.record
        assertEquals(1, local.getInt("deviceId"))
        assertFalse(local.has("sessionId"))
        assertFalse(local.has("aci"))
        assertFalse(body.getJSONObject("accountAttributes").has("registrationLock"))
        assertTrue(body.getJSONObject("accountAttributes").getBoolean("fetchesMessages"))
        for (field in listOf("password", "profileKey", "entropy", "masterKey", "aciIdentity", "pniIdentity")) {
            assertFalse(body.toString().contains(local.getString(field)))
        }
        for (prefix in listOf("aci", "pni")) {
            val identity = ECPublicKey(body.getString(prefix + "IdentityKey").unbase())
            for (suffix in listOf("SignedPreKey", "PqLastResortPreKey")) {
                val signed = body.getJSONObject(prefix + suffix)
                assertTrue(identity.verifySignature(signed.getString("publicKey").unbase(), signed.getString("signature").unbase()))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            registration.accept(JSONObject().put("number", "+12025550123"), "+442079460018")
        }
    }

    @Test fun serializedPrimaryReopensBothIdentityStores() {
        val registration = PrimaryRegistration("local-test", null, "GB", true)
        val local = registration.record.put("aci", java.util.UUID.randomUUID().toString())
            .put("pni", java.util.UUID.randomUUID().toString())
        val db = SignalCryptoTest.Memory()
        for (prefix in listOf("aci", "pni")) {
            val store = SignalSessions(db, JSONObject(local.toString()), prefix)
            assertEquals(1, store.local.deviceId)
            val identity = store.identityKeyPair.publicKey.publicKey
            assertArrayEquals(registration.request.getString(prefix + "IdentityKey").unbase(), identity.serialize())
            val ec = store.loadSignedPreKey(1)
            val pq = store.loadKyberPreKey(1)
            assertTrue(identity.verifySignature(ec.keyPair.publicKey.serialize(), ec.signature))
            assertTrue(identity.verifySignature(pq.keyPair.publicKey.serialize(), pq.signature))
        }
    }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun officialSignalAndroidKbsVectorAndTamperRejection() {
        // Signal-Android app/src/test/resources/data/kbs_vectors.json, first public vector.
        val key = "44652df80490fc66bb864a9e638b2f7dc9e20649671dd66bbb9c37bee2bfecf1"
        val data = bytes("3f33ce58eb25b40436592a30eae2a8fabab1899095f4e2fba6e2d0dc43b4a2d9cac5a3931748522393951e0e54dec769")
        val master = SignalPin.decrypt(bytes(key), data)
        assertEquals("202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f", master.hexString())
        val keys = PrimaryRegistration("local-test", master, "US", false)
        assertEquals("2bf7988224ba35d3554966c65e8dc8c54974b034bdd44cabfd3f15fdb185e3c6",
            keys.request.getJSONObject("accountAttributes").getString("registrationLock"))
        assertTrue(master.all { it == 0.toByte() })
        data[4] = 0
        assertThrows(LinkFailure::class.java) { SignalPin.decrypt(bytes(key), data) }
        assertEquals("1234", SignalPin.normalize("  ١٢٣٤ ").decodeToString())
    }

    @Test fun primaryCannotBeUnlinkedAsSecondary() {
        assertThrows(IllegalArgumentException::class.java) { SignalService().unlink(JSONObject().put("deviceId", 1)) }
    }
}

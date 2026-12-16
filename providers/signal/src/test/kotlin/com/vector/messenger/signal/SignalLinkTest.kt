package com.vector.messenger.signal

import com.google.protobuf.CodedOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.provisioning.Provisioning
import org.signal.libsignal.provisioning.RecvProvisionCiphertextState
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class SignalLinkTest {
    private val aci = UUID.randomUUID().toString()
    private val pni = UUID.randomUUID().toString()
    private val identity by lazy { IdentityKeyPair.generate() }
    private var data: ByteArray? = null
    private var registered = 0
    private var verified = 0
    private var removed = 0
    private var offline = false
    private var offerHistory = false
    private var unreachable = false
    private var journal: SignalJournal? = null
    private var waiting = false
    private var tamper = false
    private var failWrite = false
    private var closed = false
    private var phoneNumber = true
    private var mismatched = false

    @After fun reset() { SignalProvider.verified(null) }

    private val vault = object : SignalVault {
        override fun journal(localId: String) = journal
        override fun exists() = data != null
        override fun prepare() = Unit
        override fun read() = data!!.copyOf()
        override fun write(data: ByteArray) {
            check(!failWrite)
            this@SignalLinkTest.data = data.copyOf()
        }
        override fun erase() { data = null }
    }

    private val service = object : DeviceService {
        override fun register(registration: DeviceRegistration) {
            registered++
            check(registration.username == aci && registration.password.length == 24)
            val payload = registration.request
            check(payload.has("pniSignedPreKey") == phoneNumber)
            check(payload.getJSONObject("accountAttributes").getJSONObject("capabilities")
                .getBoolean("optionalPhoneNumber") == !phoneNumber)
            assertFalse(payload.has("password"))
            assertFalse(payload.has("aciIdentity"))
            for (field in listOf("aciSignedPreKey", "aciPqLastResortPreKey")) {
                val key = payload.getJSONObject(field)
                val decoder = Base64.getDecoder()
                assertTrue(identity.publicKey.publicKey.verifySignature(decoder.decode(key.getString("publicKey")),
                    decoder.decode(key.getString("signature"))))
            }
            val response = JSONObject().put("deviceId", 2)
            if (phoneNumber) response.put("uuid", if (mismatched) pni else aci).put("pni", pni)
            registration.accept(response)
        }
        override fun verify(record: JSONObject) {
            if (unreachable) throw java.net.UnknownHostException()
            if (offline) throw LinkFailure.Network
            check(record.getInt("deviceId") == 2 && record.getString("aci") == aci)
            check(record.has("pniIdentity") == phoneNumber && record.has("aciIdentity"))
            verified++
        }
        override fun unlink(record: JSONObject) {
            if (offline) throw LinkFailure.Network
            removed++
        }
    }

    private val socket = object : ProvisionSocket {
        override suspend fun receive(show: (String) -> Unit): ByteArray {
            val state = RecvProvisionCiphertextState.generate()
            try {
                show(linkUri("id+/=", state.publicKey.serialize()))
                if (waiting) awaitCancellation()
                val output = ByteArrayOutputStream()
                CodedOutputStream.newInstance(output).apply {
                    writeByteArray(1, identity.publicKey.serialize())
                    writeByteArray(2, identity.privateKey.serialize())
                    writeString(4, "test-code")
                    writeByteArray(6, ByteArray(32))
                    writeString(8, aci)
                    writeUInt32(9, 1)
                    if (offerHistory) writeByteArray(14, ByteArray(32) { 42 })
                    if (phoneNumber) {
                        writeString(3, "+12025550123")
                        writeString(10, pni)
                        val phone = IdentityKeyPair.generate()
                        writeByteArray(11, phone.publicKey.serialize())
                        writeByteArray(12, phone.privateKey.serialize())
                    }
                    flush()
                }
                val bytes = Provisioning.encryptProvisionMessage(state.publicKey, output.toByteArray())
                if (tamper) bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
                return state.decryptEnvelope(bytes)
            } finally { closed = true }
        }
    }

    private fun TestScope.engine() = SignalLink(vault, socket, service, this)

    @Test fun offlineRestartRestoresOnlyVerifiedLocalDataWithoutNetworkAuthorization() = runTest {
        val db = SignalCryptoTest.Memory()
        journal = db
        val link = engine()
        link.connect()
        advanceUntilIdle()
        assertSame(LinkState.Linked, link.state.value)
        val peer = UUID.randomUUID().toString()
        db.record(SignalRow(peer, 45, false, "local", null))
        link.inbox.value!!.close()
        SignalProvider.verified(null)
        unreachable = true
        val restarted = engine()
        restarted.restore()
        advanceUntilIdle()
        assertSame(LinkState.Cached, restarted.state.value)
        assertTrue(SignalProvider.accounts.value.isEmpty())
        val cached = restarted.inbox.value!!
        assertEquals(1, cached.peers.value.single().unread)
        assertEquals("local", cached.peers.value.single().preview)
        cached.close()
        db["verifiedLink"] = null
        val unverified = engine()
        unverified.restore()
        advanceUntilIdle()
        assertNull(unverified.inbox.value)
        assertTrue(unverified.state.value is LinkState.Error)
    }

    @Test fun noPhoneDataAndMinimalV2Response() = runTest {
        phoneNumber = false
        val link = engine()
        link.connect()
        advanceUntilIdle()
        assertSame(LinkState.Linked, link.state.value)
        assertEquals(1, verified)
    }

    @Test fun wrongAccountEchoDoesNotCommit() = runTest {
        mismatched = true
        val link = engine()
        link.connect()
        advanceUntilIdle()
        assertTrue(link.state.value is LinkState.Error)
        assertEquals(0, verified)
        assertNull(data)
    }

    @Test fun registrationRestartAndUnlink() = runTest {
        val link = engine()
        link.connect()
        advanceUntilIdle()
        assertSame(LinkState.Linked, link.state.value)
        val owner = SignalProvider.accounts.value.single().id
        SignalProvider.verified(null)
        val restored = engine()
        restored.restore()
        advanceUntilIdle()
        assertEquals(owner, SignalProvider.accounts.value.single().id)
        assertEquals(2, verified)
        assertEquals(1, registered)
        restored.unlink()
        advanceUntilIdle()
        assertEquals(1, removed)
        assertNull(data)
        assertTrue(SignalProvider.accounts.value.isEmpty())
    }

    @Test fun historyRequiresOptInAndNeverEntersCredentials() = runTest {
        val link = engine()
        waiting = true
        link.connect()
        runCurrent()
        assertFalse((link.state.value as LinkState.Scan).uri.contains("backup5"))
        link.cancel()
        runCurrent()
        link.connectWithHistory()
        runCurrent()
        assertTrue((link.state.value as LinkState.Scan).uri.endsWith(",backup5"))
        link.cancel()
        runCurrent()
        waiting = false
        offerHistory = true
        journal = SignalCryptoTest.Memory()
        link.connectWithHistory()
        advanceUntilIdle()
        assertSame(LinkState.Linked, link.state.value)
        assertFalse(data!!.decodeToString().contains(ByteArray(32) { 42 }.base64()))
        assertTrue(link.inbox.value!!.history.value.startsWith("Waiting"))
        link.inbox.value!!.close()
    }

    @Test fun cachedVerificationRetriesDoNotPublishOrLoseTheCache() = runTest {
        journal = SignalCryptoTest.Memory()
        val link = engine()
        link.connect()
        advanceUntilIdle()
        link.inbox.value!!.close()
        SignalProvider.verified(null)
        val restored = engine()
        unreachable = true
        restored.restore()
        advanceUntilIdle()
        val cached = restored.inbox.value
        assertTrue(cached?.cached == true)
        restored.restore()
        advanceUntilIdle()
        assertSame(cached, restored.inbox.value)
        assertTrue(SignalProvider.accounts.value.isEmpty())
        unreachable = false
        restored.restore()
        // Closing the previous journal crosses the real IO dispatcher, outside the test scheduler.
        val verifiedState = restored.state.first { it != LinkState.Checking }
        assertSame(LinkState.Linked, verifiedState)
        assertFalse(restored.inbox.value!!.cached)
        restored.inbox.value!!.close()
    }

    @Test fun cancelAndExpire() = runTest {
        waiting = true
        val link = engine()
        link.connect()
        runCurrent()
        assertTrue((link.state.value as LinkState.Scan).uri.startsWith("sgnl://linkdevice?uuid=id%2B%2F%3D&pub_key="))
        link.cancel()
        runCurrent()
        assertTrue(closed)
        assertSame(LinkState.Idle, link.state.value)
        link.connect()
        advanceTimeBy(90_001)
        assertSame(LinkState.Expired, link.state.value)
        assertEquals(0, registered)
        assertNull(data)
    }

    @Test fun tamperedEnvelopeFailsBeforeRegistration() = runTest {
        tamper = true
        val link = engine()
        link.connect()
        advanceUntilIdle()
        assertTrue(link.state.value is LinkState.Error)
        assertEquals(0, registered)
    }

    @Test fun failedPersistenceRevokesRegistration() = runTest {
        failWrite = true
        val link = engine()
        link.connect()
        advanceUntilIdle()
        assertEquals(1, removed)
        assertTrue(link.state.value is LinkState.Error)
        assertNull(data)
    }

    @Test fun failedVerificationNeverPublishesAndOfflineRemovalIsExplicit() = runTest {
        offline = true
        val link = engine()
        link.connect()
        advanceUntilIdle()
        assertTrue(link.state.value is LinkState.Error)
        assertTrue(SignalProvider.accounts.value.isEmpty())
        link.unlink()
        advanceUntilIdle()
        assertNotNull(data)
        link.unlink(localOnly = true)
        advanceUntilIdle()
        assertNull(data)
        assertEquals(0, removed)
    }
}

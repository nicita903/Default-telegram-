package com.vector.messenger.signal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.signal.libsignal.protocol.*
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.*
import org.signal.libsignal.protocol.message.*
import org.signal.libsignal.protocol.state.*
import java.util.UUID

/** Only persistence and the transport are local. Key generation, X3DH/PQXDH and ratchets are libsignal. */
class SignalCryptoTest {
    @Test fun provisioningReceiptWithPniSourceIsNotAnAciConversation() {
        val bytes = java.io.ByteArrayOutputStream()
        com.google.protobuf.CodedOutputStream.newInstance(bytes).apply {
            writeUInt32(1, 5)
            writeByteArray(19, byteArrayOf(1) + ByteArray(16))
            writeByteArray(20, ByteArray(16))
            flush()
        }
        val receipt = Fields(bytes.toByteArray())
        assertTrue(receipt.isPni(19, 11))
        assertFalse(receipt.isPni(20, 13))
        assertEquals(UUID(0, 0).toString(), receipt.aci(20, 13))
    }

    internal class Memory : SignalJournal {
        private var values = mutableMapOf<String, ByteArray>()
        override fun get(key: String) = values[key]?.copyOf()
        override fun set(key: String, bytes: ByteArray?) {
            if (bytes == null) values.remove(key) else values[key] = bytes.copyOf()
        }
        override fun keys(prefix: String, before: String?, limit: Int) =
            values.keys.filter { it.startsWith(prefix) && (before == null || it < before) }.sortedDescending().take(limit)
        override fun <T> atomic(block: () -> T): T {
            val snapshot = values.toMutableMap()
            try { return block() } catch (e: Throwable) { values = snapshot; throw e }
        }
        override fun close() = Unit
    }

    private class Device(val device: Int = 1, val user: String = UUID.randomUUID().toString(),
                         val pair: IdentityKeyPair = IdentityKeyPair.generate()) {
        val db = Memory()
        val signed = ECKeyPair.generate()
        val kem = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val ecSig = pair.privateKey.calculateSignature(signed.publicKey.serialize())
        val pqSig = pair.privateKey.calculateSignature(kem.publicKey.serialize())
        val reg = 100 + device
        val bundle = PreKeyBundle(reg, device, PreKeyBundle.NULL_PRE_KEY_ID, null,
            1, signed.publicKey, ecSig, pair.publicKey, 1, kem.publicKey, pqSig)
        val record = JSONObject().put("aci", user).put("deviceId", device).put("registrationId", reg)
            .put("aciIdentity", pair.privateKey.serialize().base64())
            .put("aciSignedPreKey", SignedPreKeyRecord(1, System.currentTimeMillis(), signed, ecSig).serialize().base64())
            .put("aciPqLastResortPreKey", KyberPreKeyRecord(1, System.currentTimeMillis(), kem, pqSig).serialize().base64())
        fun restore() = SignalCrypto(db, SignalSessions(db, record))
        fun decrypt(packet: Packet, sender: Device): String = Fields(open(packet, sender).blobs.getValue(1)).text(1)!!
        fun open(packet: Packet, sender: Device): Fields = db.atomic {
            val s = restore().keys
            val cipher = SessionCipher(s, s.local, SignalProtocolAddress(sender.user, sender.device))
            val msg = packet.message
            val raw = if (msg is PreKeySignalMessage) cipher.decrypt(msg) else cipher.decrypt(msg as SignalMessage)
            SignalWire.parse(raw)
        }
    }

    @Test fun onlyAuthenticatedPhoneProofCanPromoteTextHistory() {
        val me = Device()
        val phone = Device(user = "PNI:" + UUID.randomUUID())
        val account = Device()
        val crypto = me.restore()
        val sync = SignalSync(me.db, me.user)
        val number = "+40721234567"
        sync.applyPhonebook(mapOf(phone.user to number), mapOf(number to "Name"), 1, false)
        me.db.record(SignalRow(phone.user, 10, true, "first", null))
        me.db.advance(phone.user, 10, SignalStatus.Sent)
        crypto.keys.checkPeer(phone.user, phone.pair.publicKey)
        crypto.keys.checkPeer(account.user, account.pair.publicKey)
        fun proof(signer: IdentityKeyPair) = SignalWire.encode {
            writeByteArray(1, ServiceId.parseFromString(phone.user).toServiceIdBinary().copyOfRange(1, 17))
            writeByteArray(2, signer.signAlternateIdentity(account.pair.publicKey))
        }
        assertNull(crypto.verifiedPhoneIdentity(account.user, proof(me.pair)))
        assertNull(crypto.verifiedPhoneIdentity(account.user, byteArrayOf(1)))
        val verified = requireNotNull(crypto.verifiedPhoneIdentity(account.user, proof(phone.pair)))
        assertEquals(phone.user, verified)
        me.db.atomic { assertTrue(sync.promotePhone(verified, account.user)) }
        assertNull(me.db[peerKey(phone.user)])
        assertEquals("Name", me.db.info(account.user).getString("name"))
        assertEquals("first", me.db.resolve(account.user, 10, true)?.body)
        assertEquals(account.user, sync.recipient(null, phone.user, number, setOf(number)))
        assertNull(me.db["verified/" + token(account.user)])
    }

    @Test fun pniRecipientUsesTypedPrekeysAndRealRatchet() {
        val sender = Device()
        val receiver = Device(user = "PNI:" + UUID.randomUUID())
        val peer = ServiceId.parseFromString(receiver.user)
        assertTrue(peer is ServiceId.Pni)
        val crypto = sender.restore()
        crypto.establish(receiver.user, receiver.pair.publicKey, listOf(receiver.bundle))
        val wire = SignalWire.message(100, "hello", null, sender.user)
        val packet = sender.restore().packets(receiver.user, wire, null).single()
        assertEquals("hello", receiver.decrypt(packet, sender))
        val sync = Fields(SignalWire.parse(SignalWire.sentCopy(receiver.user, 100, wire)).blobs.getValue(2))
        assertTrue(Fields(sync.blobs.getValue(1)).isPni(12, 7))
    }

    @Test fun encryptedAttachmentPointerSurvivesRatchetAndOfflineRetry() {
        val sender = Device()
        val receiver = Device()
        val path = java.io.File.createTempFile("signal-test", ".cipher")
        try {
            val clear = ByteArray(91000) { (it * 17).toByte() }
            val source = SignalSource("report.pdf", "application/pdf", clear.size.toLong()) { clear.inputStream() }
            val item = SignalFile.stage(source, path) {}.uploaded(3, "test_key")
            sender.restore().establish(receiver.user, receiver.pair.publicKey, listOf(receiver.bundle))
            sender.db.put("out/100", JSONObject().put("peer", receiver.user))
            val wire = SignalWire.message(100, "caption", null, sender.user, files = listOf(item))
            val sent = sender.restore().packets(receiver.user, wire, "out/100").single()
            val retry = sender.restore().packets(receiver.user, wire, "out/100").single()
            assertArrayEquals(sent.message.serialize(), retry.message.serialize())
            val opened = receiver.open(retry, sender)
            assertTrue(receiver.db.applyDirect(sender.user, receiver.user, 100, false, opened.blobs[1], null))
            val received = receiver.db.row(sender.user, rowId(100, false))!!
            assertEquals("caption", received.body)
            assertArrayEquals(clear, received.files.single().verified(path).use { it.readBytes() })
            assertThrows(DuplicateMessageException::class.java) { receiver.open(sent, sender) }
        } finally { path.delete() }
    }

    @Test fun encryptedDirectChangesAcrossSessionRestarts() {
        val a = Device()
        val b = Device()
        a.restore().establish(b.user, b.pair.publicKey, listOf(b.bundle))
        fun deliver(time: Long, content: ByteArray) {
            val packet = a.restore().packets(b.user, content, null).single()
            val opened = b.open(packet, a)
            assertTrue(b.db.applyDirect(a.user, b.user, time, false, opened.blobs[1], opened.blobs[11]))
        }
        deliver(10, SignalWire.timer(10, 30, 1))
        deliver(11, SignalWire.message(11, "test", null, a.user, 30, 1))
        val row = SignalRow(b.user, 11, true, "test", null)
        deliver(12, SignalWire.reaction(12, row, a.user, "👍"))
        deliver(13, SignalWire.edit(13, row, "edited"))
        val actual = b.db.row(a.user, rowId(11, false))!!
        assertEquals("edited", actual.body)
        assertEquals("👍", actual.theirs)
        assertEquals(30, actual.seconds)
        deliver(14, SignalWire.delete(14, actual))
        assertTrue(b.db.keys("m/").isEmpty())
    }

    @Test fun multiDeviceRestartOutOfOrderAndReplay() {
        val a = Device()
        val b = Device()
        val c = Device(2, b.user, b.pair)
        a.restore().establish(b.user, b.pair.publicKey, listOf(b.bundle, c.bundle))
        val packets = (1L..3L).map { a.restore().packets(b.user, SignalWire.message(it, "body$it", null, a.user), null) }
        for (i in listOf(2, 0, 1)) {
            assertEquals("body${i + 1}", b.decrypt(packets[i][0], a))
            assertEquals("body${i + 1}", c.decrypt(packets[i][1], a))
        }
        assertThrows(DuplicateMessageException::class.java) { b.decrypt(packets.first()[0], a) }
        // A receiving device has no outbound device-list cache.
        assertNull(b.db["devices/" + token(a.user)])
        assertEquals(listOf(1), b.restore().devices(a.user))
        val reply = b.restore().packets(a.user, SignalWire.message(4, "reply", null, b.user), null).single()
        assertEquals("reply", a.decrypt(reply, b))
        assertEquals(a.restore().keys.safety(b.user), b.restore().keys.safety(a.user))
    }

    @Test fun offlineRetryReusesCiphertextAfterRestart() {
        val a = Device()
        val b = Device()
        a.restore().establish(b.user, b.pair.publicKey, listOf(b.bundle))
        a.db.put("out/1", JSONObject().put("peer", b.user))
        val first = a.restore().packets(b.user, SignalWire.message(1, "hello", null, a.user), "out/1")
        val second = a.restore().packets(b.user, byteArrayOf(), "out/1")
        assertArrayEquals(first.single().message.serialize(), second.single().message.serialize())
        assertEquals("hello", b.decrypt(second.single(), a))
        assertThrows(DuplicateMessageException::class.java) { b.decrypt(first.single(), a) }
    }

    @Test fun failedRetryPreservesTheEnvelopeAndLateDeliveryCancelsRetry() {
        val sender = Device()
        val remote = Device()
        val db = sender.db
        val out = "out/" + index(15)
        val row = SignalRow(remote.user, 15, true, "one", null)
        db.record(row)
        db.put(out, JSONObject().put("time", 15L).put("peer", remote.user))
        sender.restore().establish(remote.user, remote.pair.publicKey, listOf(remote.bundle))
        val first = sender.restore().packets(remote.user, SignalWire.message(15, "one", null, sender.user), out).single()
        db.failSend(remote.user, 15, "timeout")
        assertTrue(db.row(remote.user, row.id)!!.retryable)
        assertFalse(db.retrySend(sender.user, 15))
        assertTrue(db.retrySend(remote.user, 15))
        assertFalse(db.retrySend(remote.user, 15))
        val second = sender.restore().packets(remote.user, byteArrayOf(), out).single()
        assertArrayEquals(first.message.serialize(), second.message.serialize())
        assertEquals("one", remote.decrypt(first, sender))
        assertThrows(DuplicateMessageException::class.java) { remote.decrypt(second, sender) }
        db.failSend(remote.user, 15, "timeout")
        db.advance(remote.user, 15, SignalStatus.Delivered)
        assertFalse(db.retrySend(remote.user, 15))
        assertNull(db[out])
        assertNull(db["failed/" + index(15)])
        assertEquals(SignalStatus.Delivered, db.row(remote.user, row.id)!!.status)
    }

    @Test fun replacementNeedsExplicitComparisonAndClearsSessions() {
        val a = Device()
        val b = Device()
        val replacement = Device(1, b.user)
        val crypto = a.restore()
        crypto.establish(b.user, b.pair.publicKey, listOf(b.bundle))
        val old = crypto.keys.safety(b.user)!!
        val change = assertThrows(IdentityChanged::class.java) {
            crypto.establish(b.user, replacement.pair.publicKey, listOf(replacement.bundle))
        }
        a.db["changed/" + token(b.user)] = change.replacement.serialize()
        assertThrows(IllegalArgumentException::class.java) { crypto.keys.confirm(b.user, old) }
        assertThrows(IllegalStateException::class.java) { crypto.packets(b.user, byteArrayOf(), null) }
        crypto.keys.confirm(b.user, crypto.keys.safety(b.user)!!)
        assertTrue(crypto.devices(b.user).isEmpty())
        assertEquals(replacement.pair.publicKey, a.restore().keys.known(b.user))
    }

    @Test fun receiptsCannotRegressOrAffectAnotherConversation() {
        val db = Memory()
        db.record(SignalRow("a", 123, true, "text", null))
        db.advance("b", 123, SignalStatus.Read)
        assertEquals(SignalStatus.Sending, db.row("a", rowId(123, true))!!.status)
        db.advance("a", 123, SignalStatus.Read)
        db.advance("a", 123, SignalStatus.Delivered)
        assertEquals(SignalStatus.Read, db.row("a", rowId(123, true))!!.status)
    }
}

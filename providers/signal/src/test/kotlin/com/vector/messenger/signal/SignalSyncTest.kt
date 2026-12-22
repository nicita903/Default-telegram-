package com.vector.messenger.signal

import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SignalSyncTest {
    private val db = SignalCryptoTest.Memory()
    private val self = UUID.randomUUID().toString()
    private val peer = UUID.randomUUID().toString()
    private val sync = SignalSync(db, self)
    private fun encode(write: CodedOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        CodedOutputStream.newInstance(out).apply { write(); flush() }
        return out.toByteArray()
    }

    private fun contact(aci: String, name: String) = encode {
        writeByteArrayNoTag(encode {
            writeString(9, aci)
            writeString(1, "+12025550123")
            writeString(2, name)
            writeByteArray(3, encode { writeUInt32(2, 2) })
        })
        writeRawBytes(byteArrayOf(3, 4))
    }

    @Test fun localNumbersPreferSelectedRegionAndRecoverFromBadAndroidNormalization() {
        assertEquals("+40721234567", SignalNumbers.contactNumber("0721 234 567", "", "RO"))
        assertEquals("+37369123456", SignalNumbers.contactNumber("069\u00a0123\u2011456", "+1069123456", "MD"))
        assertEquals("+40721234567", SignalNumbers.contactNumber("+40 721 234 567", null, "MD"))
        assertEquals("+40721234567", SignalNumbers.contactNumber(null, "+40721234567", "US"))
        assertNull(SignalNumbers.contactNumber("invalid", "", "RO"))
    }

    @Test fun linkedPhonebookDoesNotReplacePrimaryContactsOrSnapshot() {
        val phone = "+12025550123"
        sync.contacts(contact(peer, "From primary"), true, 10)
        sync.applyPhonebook(mapOf(peer to phone), mapOf(phone to "Local"), 20, linked = true)
        assertEquals("Local", db.info(peer).getString("localName"))
        assertNull(db["snapshot"])
        sync.contacts(contact(peer, "Updated"), true, 15)
        assertEquals("Local", db.info(peer).getString("localName"))
        sync.applyPhonebook(emptyMap(), emptyMap(), 30, linked = true)
        assertFalse(db.info(peer).has("localName"))
        assertTrue(db.info(peer).getBoolean("contact"))
        assertEquals("Updated", db.info(peer).getString("name"))
    }

    @Test fun pniOnlyResultStaysTypedAndNeverFallsBackFromABlockedAccount() {
        val pni = "PNI:" + UUID.randomUUID()
        val phone = "+40721234567"
        val requested = setOf(phone)
        assertEquals(pni, sync.recipient(null, pni, phone, requested))
        assertEquals(peer, sync.recipient(peer, pni, phone, requested))
        assertNull(SignalSync(db, self, pni).recipient(null, pni, phone, requested))
        assertNull(sync.recipient(null, pni, phone, emptySet()))
        db["blocked/" + token(peer)] = byteArrayOf(1)
        assertNull(sync.recipient(peer, pni, phone, requested))
        db["localBlock/" + token(pni)] = byteArrayOf(1)
        assertNull(sync.recipient(null, pni, phone, requested))
    }

    @Test fun cacheKeyIsStableButDetectsNamesAndNumbers() {
        val a = mapOf("1" to "One", "2" to "Two")
        assertEquals(phonebookFingerprint(a), phonebookFingerprint(a.toList().reversed().toMap()))
        assertNotEquals(phonebookFingerprint(a), phonebookFingerprint(a + ("3" to "Three")))
        assertNotEquals(phonebookFingerprint(a), phonebookFingerprint(a + ("1" to "New")))
    }

    @Test fun restrictedDiscoveryCannotCreateARecipient() {
        val phone = "+12025550123"
        val requested = setOf(phone)
        assertNull(sync.recipient(null, null, phone, requested))
        assertNull(sync.recipient(peer, null, "+12025550124", requested))
        assertNull(sync.recipient(self, null, phone, requested))
        db["blocked/" + token(peer)] = byteArrayOf(1)
        assertNull(sync.recipient(peer, null, phone, requested))
        assertNull(db[peerKey(peer)])
    }

    @Test fun sharedLinksRequireAcceptedPersistentContentInTheSameConversation() {
        fun message() = SignalRow(peer, 100L, false, "See HTTPS://example.org/test", null)
        assertTrue(message().canListLink(peer))
        assertFalse(message().canListLink(self))
        assertFalse(SignalRow(peer, 101L, true, "https://example.org", null).canListLink(peer))
        assertFalse(SignalRow(peer, 102L, false, "http information", null).canListLink(peer))
        for ((key, value) in listOf("once" to true, "seconds" to 30, "deadline" to Long.MAX_VALUE,
            "status" to SignalStatus.Failed.name)) {
            val row = message()
            row.data.put(key, value)
            assertFalse(key, SignalRow(row.data).canListLink(peer))
        }
    }

    @Test fun localBlockAndRequestRestrictSending() {
        db.put(peerKey(peer), db.info(peer).put("request", true))
        assertTrue(db.restricted(peer))
        db.put(peerKey(peer), db.info(peer).put("request", false))
        assertFalse(db.restricted(peer))
        db["localBlock/" + token(peer)] = byteArrayOf(1)
        assertTrue(db.blocked(peer))
        assertTrue(db.restricted(peer))
    }

    @Test fun snapshotDeltaAndDeletionPreserveConversationAndSeparateNames() {
        val other = UUID.randomUUID().toString()
        sync.contacts(contact(peer, "Same") + contact(other, "Same"), true, 10)
        assertEquals(2, db.keys("contact/").size)
        assertEquals("+12025550123", db.info(peer).getString("phone"))
        sync.contacts(contact(peer, "Changed"), false, 12)
        sync.contacts(contact(peer, "Old"), false, 11)
        assertEquals("Changed", db.info(peer).getString("name"))
        assertEquals(2, db.keys("avatar/").size)
        db.record(SignalRow(other, 50, false, "local", null))
        sync.contacts(contact(peer, "Latest"), true, 15)
        assertFalse(db.info(other).getBoolean("contact"))
        assertNull(db["avatar/" + token(other)])
        assertNotNull(db.row(other, rowId(50, false)))
    }

    @Test fun truncatedSnapshotRollsBack() {
        val bad = contact(peer, "Changed") + byteArrayOf(20, 1)
        assertThrows(Exception::class.java) { db.atomic { sync.contacts(bad, true, 10) } }
        assertTrue(db.keys("contact/").isEmpty())
    }

    @Test fun sentTranscriptReplayDoesNotDuplicateOrCountAsUnread() {
        val data = SignalWire.parse(SignalWire.message(123, "test", null, self)).blobs.getValue(1)
        val sent = encode { writeByteArray(1, encode {
            writeString(7, peer); writeUInt64(2, 123); writeByteArray(3, data)
        }) }
        sync.apply(sent, 150)
        SignalSync(db, self).apply(sent, 160)
        assertEquals(SignalStatus.Sent, db.row(peer, rowId(123, true))!!.status)
        assertEquals(1, db.keys("m/").size)
        assertEquals(0, db.info(peer).optInt("unread"))
    }

    @Test fun repeatedReadBeforeAndAfterArrivalIsIdempotent() {
        db.record(SignalRow(peer, 50, false, "latest", null))
        db.record(SignalRow(peer, 20, false, "older", null))
        assertEquals(2, db.info(peer).optInt("unread"))
        val reads = encode {
            for (time in listOf(20L, 30L)) writeByteArray(5, encode {
                writeString(3, peer); writeUInt64(2, time)
            })
        }
        sync.apply(reads, 60)
        db.record(SignalRow(peer, 30, false, "middle", null))
        sync.apply(reads, 61)
        assertEquals(1, db.info(peer).getInt("unread"))
        assertEquals("latest", db.info(peer).getString("preview"))
    }

    @Test fun blockAndUnblockRespectEventOrder() {
        val block = encode { writeByteArray(6, encode { writeString(3, peer) }) }
        val empty = encode { writeByteArray(6, byteArrayOf()) }
        sync.apply(block, 20)
        sync.apply(empty, 19)
        assertTrue(db.blocked(peer))
        sync.apply(empty, 21)
        assertFalse(db.blocked(peer))
    }

    @Test fun transcriptAndReadCopiesRoundTripWithBinaryAddresses() {
        val content = SignalWire.message(99, "test", null, self)
        val sent = SignalWire.sentCopy(peer, 99, content)
        val affected = mutableSetOf<String>()
        sync.apply(SignalWire.parse(sent).blobs.getValue(2), 99, affected)
        assertEquals(setOf(peer), affected)
        assertEquals("test", db.row(peer, rowId(99, true))!!.body)
        db.record(SignalRow(peer, 100, false, "reply", null))
        val read = SignalWire.readCopy(peer, listOf(100))
        sync.apply(SignalWire.parse(read).blobs.getValue(2), 101)
        assertEquals(0, db.info(peer).optInt("unread"))
    }

    @Test fun alteredContactCiphertextWithRecomputedDigestStillFailsMac() {
        val encrypted = ByteArray(64)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(encrypted)
        val pointer = Fields(encode {
            writeByteArray(3, ByteArray(64))
            writeUInt32(4, 1)
            writeByteArray(6, digest)
        })
        assertThrows(IllegalArgumentException::class.java) { SignalContacts.verify(pointer, encrypted) }
    }

    @Test fun requestContainsOnlyControlFields() {
        val content = SignalWire.parse(SignalWire.syncRequest(1))
        assertEquals(setOf(2), content.blobs.keys)
        val request = Fields(content.blobs.getValue(2))
        assertEquals(setOf(4, 8), request.blobs.keys)
        assertEquals(1L, Fields(request.blobs.getValue(4)).numbers[1])
    }
}

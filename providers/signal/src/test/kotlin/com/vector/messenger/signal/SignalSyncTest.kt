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
            writeString(2, name)
            writeByteArray(3, encode { writeUInt32(2, 2) })
        })
        writeRawBytes(byteArrayOf(3, 4))
    }

    @Test fun snapshotDeltaAndDeletionPreserveConversationAndSeparateNames() {
        val other = UUID.randomUUID().toString()
        sync.contacts(contact(peer, "Same") + contact(other, "Same"), true, 10)
        assertEquals(2, db.keys("contact/").size)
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

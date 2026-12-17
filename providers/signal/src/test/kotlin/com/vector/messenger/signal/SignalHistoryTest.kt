package com.vector.messenger.signal

import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.signal.libsignal.protocol.ServiceId

class SignalHistoryTest {
    private val self = UUID.randomUUID().toString()
    private val peer = UUID.randomUUID().toString()
    private val db = SignalCryptoTest.Memory()

    private fun proto(write: CodedOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        CodedOutputStream.newInstance(out).apply { write(); flush() }
        return out.toByteArray()
    }

    private fun frames() = proto {
        fun frame(field: Int, record: CodedOutputStream.() -> Unit) =
            writeByteArrayNoTag(proto { writeByteArray(field, proto(record)) })
        writeByteArrayNoTag(proto { writeUInt64(1, 1) })
        frame(2) { writeUInt64(1, 1); writeByteArray(5, byteArrayOf()) }
        frame(2) {
            writeUInt64(1, 2)
            writeByteArray(2, proto { writeByteArray(1, ServiceId.Aci.parseFromString(peer).toServiceIdBinary()) })
        }
        frame(3) { writeUInt64(1, 3); writeUInt64(2, 2) }
        fun text(chat: Long, sender: Long, time: Long, read: Boolean = false, expires: Boolean = false) {
            frame(4) {
                writeUInt64(1, chat)
                writeUInt64(2, sender)
                writeUInt64(3, time)
                if (expires) writeUInt64(5, 60000)
                if (sender == 1L) writeByteArray(9, proto {
                    writeByteArray(1, proto {
                        writeUInt64(1, 2)
                        writeByteArray(5, byteArrayOf())
                    })
                }) else writeByteArray(8, proto { writeBool(3, read) })
                writeByteArray(11, proto { writeByteArray(2, proto { writeString(1, "fixture") }) })
            }
        }
        text(3, 2, 10, read = true)
        text(3, 2, 11)
        text(3, 1, 12)
        text(3, 2, 13, expires = true)
        text(3, 7, 14)
        text(7, 2, 15)
    }

    private fun load(bytes: ByteArray) = db.atomic {
        SignalHistory(self, db).importFrames(bytes.inputStream()) { true }
    }

    @Test fun directHistoryOverlapsLiveEventsWithoutInflatingCounters() {
        db.record(SignalRow(peer, 11, false, "live", null))
        assertEquals(2, load(frames()))
        assertEquals(0, load(frames()))
        assertEquals("live", db.row(peer, rowId(11, false))!!.body)
        assertEquals(1, db.info(peer).getInt("unread"))
        assertEquals(SignalStatus.Delivered, db.row(peer, rowId(12, true))!!.status)
        assertEquals(3, db.keys("m/").size)
    }

    @Test fun malformedFrameRollsBackChanges() {
        assertThrows(Exception::class.java) { load(frames() + byteArrayOf(3, 1)) }
        assertTrue(db.keys("m/").isEmpty())
    }

    @Test fun invalidArchiveDoesNotYieldPlaintext() {
        assertThrows(Exception::class.java) { SignalHistory.open(self, ByteArray(32), ByteArray(96)) }
    }

    @Test fun selfTranscriptReplaysRemainOutgoingAndRead() {
        val data = SignalWire.message(50, "self", null, self)
        val sync = SignalWire.parse(SignalWire.sentCopy(self, 50, data)).blobs.getValue(2)
        repeat(2) { SignalSync(db, self).apply(sync, 50) }
        assertEquals(SignalStatus.Sent, db.row(self, rowId(50, true))!!.status)
        assertEquals(0, db.info(self).optInt("unread"))
        assertEquals(1, db.keys("m/").size)
        assertTrue(db.keys("out/").isEmpty())
    }
}

package com.vector.messenger.signal

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SignalEventsTest {
    private val db = SignalCryptoTest.Memory()
    private val self = UUID.randomUUID().toString()
    private val peer = UUID.randomUUID().toString()

    private fun receive(at: Long, bytes: ByteArray): Boolean {
        val fields = SignalWire.parse(bytes)
        return db.applyDirect(peer, self, at, false, fields.blobs[1], fields.blobs[11])
    }

    private fun copy(at: Long, bytes: ByteArray) {
        val transcript = SignalWire.sentCopy(peer, at, bytes)
        SignalSync(db, self).apply(SignalWire.parse(transcript).blobs.getValue(2), at)
    }

    @Test fun editChainAndReplyUseStableLocalIds() {
        copy(10, SignalWire.message(10, "first", null, self))
        val id = rowId(10, true)
        val original = db.row(peer, id)!!
        db.advance(peer, 10, SignalStatus.Read)
        val edit = SignalWire.edit(11, original, "second")
        copy(11, edit)
        copy(11, edit)
        val changed = db.row(peer, id)!!
        assertEquals("second", changed.body)
        assertEquals(1, changed.data.getInt("edits"))
        db.advance(peer, 10, SignalStatus.Read)
        assertEquals(SignalStatus.Sent, db.row(peer, id)!!.status)
        db.advance(peer, 11, SignalStatus.Delivered)
        assertEquals(SignalStatus.Delivered, db.row(peer, id)!!.status)
        assertTrue(receive(12, SignalWire.message(12, "reply", changed, self)))
        assertEquals(id, db.row(peer, rowId(12, false))!!.replyId)
        copy(13, SignalWire.edit(13, changed, "third"))
        assertEquals("third", db.row(peer, id)!!.body)
        assertEquals("reply", db.info(peer).getString("preview"))
    }

    @Test fun earlyEditsAndReactionsAreBoundToTheAuthor() {
        val target = SignalRow(peer, 10, true, "original", null)
        receive(12, SignalWire.edit(12, target, "updated"))
        receive(11, SignalWire.reaction(11, target, peer, "👍"))
        receive(10, SignalWire.message(10, "original", null, peer))
        val row = db.row(peer, rowId(10, false))!!
        assertEquals("updated", row.body)
        assertEquals("👍", row.theirs)
        assertTrue(db.keys("early/").isEmpty())
    }

    @Test fun incomingCannotModifyMyTextOrApplyGroupEvents() {
        copy(10, SignalWire.message(10, "mine", null, self))
        val original = db.row(peer, rowId(10, true))!!
        receive(11, SignalWire.edit(11, original, "forged"))
        receive(12, SignalWire.delete(12, original))
        assertEquals("mine", db.row(peer, original.id)!!.body)
        val group = SignalWire.encode {
            writeUInt64(7, 13)
            writeString(1, "unsupported")
            writeByteArray(15, byteArrayOf())
        }
        assertFalse(db.applyDirect(peer, self, 13, false, group, null))
        assertEquals(1, db.keys("m/").size)
    }

    @Test fun reactionRemovalCannotBeUndoneByDelayedPacket() {
        receive(10, SignalWire.message(10, "test", null, peer))
        val target = db.row(peer, rowId(10, false))!!
        val add = SignalWire.reaction(11, target, self, "👍")
        copy(11, add)
        val reacted = db.row(peer, target.id)!!
        assertEquals("👍", reacted.mine)
        copy(12, SignalWire.reaction(12, reacted, self, "👍"))
        copy(11, add)
        assertEquals("", db.row(peer, target.id)!!.mine)
        assertEquals(1, db.info(peer).getInt("unread"))
    }

    @Test fun deleteBeforeArrivalAndReplayCannotResurrectText() {
        val text = SignalWire.message(10, "removed", null, peer)
        val row = SignalRow(peer, 10, false, "removed", null)
        receive(11, SignalWire.delete(11, row))
        assertFalse(receive(10, text))
        receive(12, SignalWire.message(12, "next", null, peer))
        receive(13, SignalWire.delete(13, db.row(peer, rowId(12, false))!!))
        assertEquals(0, db.info(peer).getInt("unread"))
        assertEquals("", db.info(peer).getString("preview"))
    }

    @Test fun timerPersistsAcrossReadAndRemovesEditedPreview() {
        receive(1, SignalWire.timer(1, 30, 2))
        receive(2, SignalWire.timer(2, 0, 1))
        assertEquals(30, db.info(peer).getInt("seconds"))
        val text = SignalWire.message(3, "temporary", null, peer, 30, 2)
        receive(3, text)
        assertNull(db.expire(10000, mutableSetOf()))
        SignalSync(db, self).read(peer, 3, 10000)
        val row = db.row(peer, rowId(3, false))!!
        receive(4, SignalWire.edit(4, row, "changed"))
        SignalSync(db, self).read(peer, 3, 12000)
        assertEquals(40000L, db.expire(39999, mutableSetOf()))
        assertNull(db.expire(40000, mutableSetOf()))
        assertNull(db.row(peer, row.id))
        assertFalse(receive(3, text))
        assertEquals("", db.info(peer).getString("preview"))
    }

    @Test fun outgoingExpiryDoesNotStartUntilAccepted() {
        val row = SignalRow(peer, 10, true, "temporary", null)
        row.data.put("seconds", 30)
        db.record(row)
        assertTrue(db.keys("expire/").isEmpty())
        db.advance(peer, 10, SignalStatus.Sent)
        val deadline = db.row(peer, row.id)!!.data.getLong("deadline")
        db.advance(peer, 10, SignalStatus.Read)
        assertEquals(deadline, db.expire(deadline - 1, mutableSetOf()))
        db.expire(deadline, mutableSetOf())
        assertNull(db.row(peer, row.id))
    }
}

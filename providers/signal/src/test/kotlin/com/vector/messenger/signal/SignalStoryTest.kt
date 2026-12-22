package com.vector.messenger.signal

import org.junit.Assert.*
import org.junit.Test

class SignalStoryTest {
    private val now = 1_800_000_000_000L
    private val peer = "55b09441-5aa3-46ed-aea9-733a67153451"

    @Test fun publishesTextAsStoryAndReferencesItsAuthorInReplies() {
        val payload = SignalWire.parse(SignalWire.privateStory("Afternoon walk", null, ByteArray(32), false))
        assertEquals(setOf(9), payload.blobs.keys)
        val bytes = payload.blobs.getValue(9)
        val story = checkNotNull(parsePrivateStory(peer, now, bytes, now))
        assertEquals("Afternoon walk", story.body)
        assertFalse(story.data.optBoolean("allowsReplies"))
        val reply = SignalWire.parse(SignalWire.message(now + 1, "Nice", null, peer, story = story))
        val context = Fields(Fields(reply.blobs.getValue(1)).blobs.getValue(21))
        assertEquals(peer, context.aci(3, 1))
        assertEquals(now, context.numbers[2])
    }

    @Test fun acceptsOnlyActivePrivateStoriesWithOneAttachment() {
        val text = SignalWire.encode { writeString(1, "Afternoon walk") }
        val story = SignalWire.encode {
            writeByteArray(4, text)
            writeBool(5, true)
        }
        val row = checkNotNull(parsePrivateStory(peer, now, story, now))
        assertEquals("Afternoon walk", row.body)
        assertEquals(now + 86_400_000L, row.data.getLong("deadline"))
        assertTrue(row.data.optBoolean("allowsReplies"))
        assertNull(parsePrivateStory(peer, now - 86_400_000L, story, now))
        assertNull(parsePrivateStory(peer, now + 300_001L, story, now))
        assertNull(parsePrivateStory(peer, now, SignalWire.encode {
            writeByteArray(2, byteArrayOf())
            writeByteArray(4, text)
        }, now))
        assertNull(parsePrivateStory(peer, now, SignalWire.encode {
            writeByteArray(3, byteArrayOf())
            writeByteArray(4, text)
        }, now))
    }
}

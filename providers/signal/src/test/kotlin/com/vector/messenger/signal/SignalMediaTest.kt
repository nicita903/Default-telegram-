package com.vector.messenger.signal

import java.io.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SignalMediaTest {
    @get:Rule val folder = TemporaryFolder()
    private val self = UUID.randomUUID().toString()
    private val peer = UUID.randomUUID().toString()
    private val journal = object : SignalJournal by SignalCryptoTest.Memory() {
        override val mediaRoot: File get() = folder.root
    }

    private fun stage(path: File, data: ByteArray, type: String = "image/jpeg") =
        SignalFile.stage(SignalSource("sample", type, data.size.toLong()) { data.inputStream() }, path) {}
            .uploaded(3, "key_1")

    @Test fun encryptedFileRejectsAlteredCiphertextDigestMacKeyAndSize() {
        val path = folder.newFile()
        val clear = ByteArray(17000) { (it * 17).toByte() }
        val file = stage(path, clear)
        assertArrayEquals(clear, file.verified(path).use { it.readBytes() })
        val original = path.readBytes()
        assertFalse(original.copyOfRange(16, 16 + clear.size).contentEquals(clear))
        for (i in listOf(0, 100, original.lastIndex)) {
            path.writeBytes(original.copyOf().apply { this[i] = (this[i] + 1).toByte() })
            assertThrows(Exception::class.java) { file.verified(path) }
        }
        path.writeBytes(original)
        assertThrows(Exception::class.java) { AttachmentCipherInputStream.open(path, file.key, ByteArray(32), file.size) }
        assertThrows(Exception::class.java) { AttachmentCipherInputStream.open(path, ByteArray(64), file.digest, file.size) }
        assertThrows(Exception::class.java) { AttachmentCipherInputStream.open(path, file.key, file.digest, original.size.toLong()) }
        path.writeBytes(original.copyOf(original.size / 2))
        assertThrows(Exception::class.java) { file.verified(path) }
    }

    @Test fun largeOfflineVideoIsStreamedInBoundedReadsAndCanBeReopened() {
        val path = folder.newFile()
        val length = 32L * 1024 * 1024 + 19
        val source = SignalSource("video.mp4", "video/mp4", length) {
            object : InputStream() {
                var left = length
                override fun read(): Int = error("Use a bounded buffer")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    require(len <= 65536)
                    if (left == 0L) return -1
                    val count = minOf(left, len.toLong()).toInt()
                    b.fill(42, off, off + count)
                    left -= count
                    return count
                }
            }
        }
        val item = SignalFile.stage(source, path) {}
        val restored = org.json.JSONObject().files(listOf(item)).files().single()
        assertTrue(restored.local)
        restored.verified(path).use {
            val b = ByteArray(32768)
            var total = 0L
            while (true) {
                val n = it.read(b)
                if (n < 0) break
                assertEquals(42, b[n - 1].toInt())
                total += n
            }
            assertEquals(length, total)
        }
    }

    @Test fun cancelledStageAndShortSourceCannotBeSent() {
        val path = folder.newFile()
        val source = SignalSource("x", "application/octet-stream", 200000) { ByteArray(200000).inputStream() }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            SignalFile.stage(source, path) { throw kotlinx.coroutines.CancellationException() }
        }
        assertThrows(Exception::class.java) {
            SignalFile.stage(SignalSource("bad", "text/plain", 5) { byteArrayOf(1).inputStream() }, path) {}
        }
    }

    @Test fun albumAndCaptionRoundTripAcrossTranscriptAndExpiry() {
        val files = listOf("image/jpeg", "video/mp4", "image/gif", "application/pdf").mapIndexed { i, mime ->
            stage(folder.newFile(), ByteArray(100 + i), mime)
        }
        val at = System.currentTimeMillis()
        val wire = SignalWire.message(at, "caption", null, self, 30, 1, files)
        val sync = SignalWire.sentCopy(peer, at, wire)
        SignalSync(journal, self).apply(SignalWire.parse(sync).blobs.getValue(2), at)
        val row = journal.row(peer, rowId(at, true))!!
        assertEquals("caption", row.body)
        assertEquals(files.map { it.mime }, row.files.map { it.mime })
        assertEquals(1, journal.keys("media/").size)
        val cached = journal.mediaFile(row, files.first())
        cached.writeBytes(byteArrayOf(2))
        journal.expire(at + 31000, mutableSetOf())
        assertFalse(cached.exists())
        assertTrue(journal.keys("media/").isEmpty())
    }

    @Test fun onceStripsKeysFromSentCopiesAndConsumesOnLinkedOpen() {
        val file = stage(folder.newFile(), ByteArray(10))
        val at = System.currentTimeMillis()
        val content = SignalWire.message(at, "", null, self, files = listOf(file), once = true)
        val body = SignalWire.parse(content).blobs.getValue(1)
        assertTrue(journal.applyDirect(peer, self, at, false, body, null))
        assertTrue(journal.keys("media/").isEmpty())
        val copy = SignalWire.parse(SignalWire.sentCopy(peer, at, content)).blobs.getValue(2)
        assertNull(Fields(Fields(Fields(copy).blobs.getValue(1)).blobs.getValue(3)).blobs[2])
        val opened = SignalWire.parse(SignalWire.opened(peer, at)).blobs.getValue(2)
        SignalSync(journal, self).apply(opened, at + 1)
        val row = journal.row(peer, rowId(at, false))!!
        assertTrue(row.opened)
        assertTrue(row.files.isEmpty())
        assertFalse(journal.applyDirect(peer, self, at, false, body, null))
    }

    @Test fun interruptedCiphertextResumesOnlyAtTheExpectedOffset() {
        val wire = folder.newFile()
        val clear = ByteArray(190000) { it.toByte() }
        val file = stage(wire, clear)
        val cdn = SignalCdn()
        val target = File(folder.root, "download")
        assertThrows(IOException::class.java) {
            wire.inputStream().use { input ->
                cdn.receive(file, target, 200, null, input) { throw IOException() }
            }
        }
        assertFalse(target.exists())
        val part = File(target.path + ".part")
        val offset = part.length()
        assertTrue(offset in 1 until wire.length())
        assertThrows(IllegalStateException::class.java) {
            cdn.receive(file, target, 206, "bytes 0-5/6", byteArrayOf().inputStream()) {}
        }
        wire.inputStream().use { input ->
            input.channel.position(offset)
            cdn.receive(file, target, 206, "bytes $offset-${wire.length()-1}/${wire.length()}", input) {}
        }
        assertFalse(part.exists())
        assertArrayEquals(clear, file.verified(target).use { it.readBytes() })
    }

    @Test fun malformedPointerAndArbitraryCdnAreRejected() {
        val file = stage(folder.newFile(), ByteArray(8))
        assertThrows(Exception::class.java) { file.uploaded(8, "fake") }
        assertThrows(Exception::class.java) { file.uploaded(3, "../x") }
        assertThrows(Exception::class.java) { SignalFile(byteArrayOf()) }
    }
}

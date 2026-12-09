package com.vector.messenger.feature

import com.vector.core.media.DownloadPhase
import com.vector.core.media.MediaFile
import com.vector.core.model.CoreText
import com.vector.core.model.CoreTextEntity
import com.vector.messenger.feature.media.DocumentFormat
import com.vector.messenger.feature.media.copyDocumentBytes
import com.vector.messenger.feature.media.documentTransfer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeLinkAndFileTest {
    @Test fun multipleLinksUseProviderRangesAlongsideFormatting() {
        val text = "😀 example.com then click here and name@example.org"
        val formatted = CoreText(text, listOf(
            CoreTextEntity(0, text.length, "bold"),
            CoreTextEntity(text.indexOf("example.com"), 11, "url"),
            CoreTextEntity(text.indexOf("click here"), 10, "textUrl", data = "https://example.net/start"),
            CoreTextEntity(text.indexOf("name@"), 16, "emailAddress"),
            CoreTextEntity(1, Int.MAX_VALUE, "url"),
        ))
        val links = messageLinks(text, formatted)
        assertEquals(listOf("https://example.com", "https://example.net/start", "mailto:name@example.org"), links.map { it.link.target })
        assertFalse(links[0].link.confirm)
        assertTrue(links[1].link.confirm)
        assertTrue(links[2].link.email)
        assertTrue(messageLinks("edited", formatted).isEmpty())
    }

    @Test fun routesTelegramUsernamesAndNamedMentions() {
        assertEquals("example_bot", conversationLink("tg://resolve?domain=example_bot")?.username)
        assertEquals("example_bot", conversationLink("https://t.me/example_bot")?.username)
        assertNull(conversationLink("https://t.me/example_bot/42")?.username)
        assertNull(conversationLink("https://t.me/+invite")?.username)
        assertNull(conversationLink("https://t.me.example.org/example_bot")?.username)
        val mention = messageLinks("Profile", CoreText("Profile",
            listOf(CoreTextEntity(0, 7, "mentionName", remoteId = "2147483660")))).single()
        assertEquals(2147483660L, mention.link.userId)
    }

    @Test fun rejectsUnsafeAndMalformedTargets() {
        for (target in listOf("intent://x", "javascript:alert(1)", "file:///etc/hosts", "content://x",
            "data:text/html,test", "https://t.me@other.net", "https://t.me\\@other.net",
            "https://example.org:65536", "https://exam ple.org", "https://example.org\u202e",
            "tg://resolve?domain=valid_name&start=unexpected", "mailto:name@example.org?bcc=other@ex.net")) {
            assertNull(target, conversationLink(target))
        }
        assertTrue(conversationLink("http://example.org")!!.confirm)
        assertTrue(conversationLink("https://xn--e1afmkfd.org")!!.confirm)
    }

    @Test fun identifiesOriginalDocumentFormatsAndLongNames() {
        val types = mapOf("pdf" to DocumentFormat.Pdf, "apk" to DocumentFormat.Apk,
            "zip" to DocumentFormat.Archive, "rar" to DocumentFormat.Archive, "docx" to DocumentFormat.Word,
            "xlsx" to DocumentFormat.Sheet, "pptx" to DocumentFormat.Slides, "kt" to DocumentFormat.Code,
            "mp3" to DocumentFormat.Audio, "png" to DocumentFormat.Other)
        types.forEach { (extension, expected) ->
            assertEquals(expected, DocumentFormat.of("Long filename ".repeat(20) + "." + extension, "application/octet-stream"))
        }
        assertEquals(DocumentFormat.Apk, DocumentFormat.of("attachment.bin", "application/vnd.android.package-archive"))
    }

    @Test fun transferProjectionKeepsProgressLocalAndRetainsPauseAndFailure() {
        val downloading = MediaFile(1, size = 1_000_000, downloaded = 423_000, active = true)
        val state = documentTransfer(downloading)
        assertEquals(42, state.percent)
        assertEquals(DownloadPhase.Downloading, state.phase)
        assertEquals(state, documentTransfer(downloading.copy(downloaded = 424_000)))
        assertEquals(DownloadPhase.Paused, documentTransfer(downloading, DownloadPhase.Paused).phase)
        assertEquals(DownloadPhase.Failed, documentTransfer(downloading, DownloadPhase.Failed).phase)
        assertEquals(DownloadPhase.Complete, documentTransfer(downloading.copy(complete = true)).phase)
        assertFalse(documentTransfer(MediaFile(2, canDownload = false)).canDownload)
        assertEquals(75, documentTransfer(MediaFile(2, size = 256, uploaded = 192, uploading = true)).uploaded)
    }

    @Test fun streamingPreservesBytesAndRejectsAnOversizedSource() = runBlocking {
        val source = byteArrayOf(1, 0, -1, 42)
        val output = ByteArrayOutputStream()
        assertEquals(4L, copyDocumentBytes(ByteArrayInputStream(source), output, limit = 4))
        assertArrayEquals(source, output.toByteArray())
        val failure = runCatching { copyDocumentBytes(ByteArrayInputStream(source), output, limit = 3) }
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
    }

    @Test fun largeTransferUsesABoundedReusableBuffer() = runBlocking {
        val bytes = 128L * 1024 * 1024
        var remaining = bytes
        var written = 0L
        var readBuffer: ByteArray? = null
        val input = object : InputStream() {
            override fun read(): Int = error("Expected buffered reads")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                assertTrue(length <= 64 * 1024)
                if (readBuffer == null) readBuffer = buffer else assertSame(readBuffer, buffer)
                if (remaining == 0L) return -1
                val count = minOf(length.toLong(), remaining).toInt()
                remaining -= count
                return count
            }
        }
        val output = object : OutputStream() {
            override fun write(value: Int) = error("Expected buffered writes")
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                assertSame(readBuffer, buffer)
                written += length
            }
        }
        assertEquals(bytes, copyDocumentBytes(input, output))
        assertEquals(bytes, written)
    }
}

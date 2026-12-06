package com.vector.messenger

import android.content.ContextWrapper
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.vector.core.*
import com.vector.core.demo.DemoChatRepository
import com.vector.core.media.*
import com.vector.messenger.feature.ChatsViewModel
import com.vector.messenger.feature.media.PhotoUploadStore
import com.vector.messenger.feature.media.TelegramContentProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

/** Local content grants and fake transport only; never sends to a Telegram account. */
class DocumentSendingTest {
    private class Fixture : AutoCloseable {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val token = "document-test-${UUID.randomUUID()}"
        val source = File(base.noBackupFilesDir, "telegram/files/$token/input.bin").apply {
            parentFile!!.mkdirs(); writeBytes(ByteArray(131_079) { (it % 251).toByte() })
        }
        val root = File(base.cacheDir, token).apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getNoBackupFilesDir() = root }
        val store = PhotoUploadStore(context)
        fun uri(name: String = "report.bin") = TelegramContentProvider.uri(base, source.path, name, "application/octet-stream").toString()
        val status = MutableStateFlow(ChatStatus(live = true, session = 1))
        var calls = 0
        var received = emptyList<UploadPhoto>()
        var caption = ""
        var reply: Long? = null
        var album = true
        var result = PhotoSendResult(accepted = 1, result = SendResult.Sent)
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val repository = object : ChatRepository by DemoChatRepository() {
            override val status = this@Fixture.status
            override suspend fun sendPhotos(chatId: Long, photos: List<UploadPhoto>, caption: String, album: Boolean, replyTo: Long?): PhotoSendResult {
                calls++; received = photos; this@Fixture.caption = caption; reply = replyTo; this@Fixture.album = album
                entered.complete(Unit); finish.await(); return result
            }
        }
        val models = ViewModelStore()
        lateinit var model: ChatsViewModel
        init { instrumentation.runOnMainSync { model = ChatsViewModel(repository, store); models.put("test", model) } }
        fun send(text: String = "caption", callback: () -> Unit = {}) = instrumentation.runOnMainSync {
            model.send(1, text, 10, Attachment("report.bin", uri(), "application/octet-stream"), onSent = callback)
        }
        suspend fun completed() { withTimeout(10_000) { model.submitting.first { it.isEmpty() } } }
        override fun close() {
            instrumentation.runOnMainSync { models.clear() }
            check(root.canonicalPath.startsWith(base.cacheDir.canonicalPath + File.separator)); root.deleteRecursively()
            val parent = source.parentFile!!
            check(parent.canonicalPath.startsWith(File(base.noBackupFilesDir, "telegram/files").canonicalPath + File.separator)); parent.deleteRecursively()
        }
    }

    @Test fun documentCopyPreservesBytesSanitizesNameAndRejectsEmptyOrNonContentSources() = runBlocking {
        Fixture().use { f ->
            val upload = f.store.prepareDocument(f.uri("../nested\\report.bin"))
            val file = File(upload.path)
            assertTrue(upload.document); assertEquals(0, upload.width); assertEquals(0, upload.height)
            assertEquals(".._nested_report.bin", file.name)
            assertArrayEquals(f.source.readBytes(), file.readBytes())
            f.store.discard(listOf(upload)); assertFalse(file.exists()); assertFalse(file.parentFile!!.exists())
            f.source.writeBytes(byteArrayOf())
            try { f.store.prepareDocument(f.uri()); fail("Empty source accepted") } catch (_: IllegalStateException) { }
            try { f.store.prepareDocument(f.source.toURI().toString()); fail("File URI accepted") } catch (_: IllegalArgumentException) { }
            assertTrue(File(f.root, "telegram/files/outgoing_photos").listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun composerSubmitsOneDocumentWithCaptionReplyAndDuplicateTapGuard() = runBlocking {
        Fixture().use { f ->
            var cleared = false
            f.send(callback = { cleared = true }); f.send()
            withTimeout(10_000) { f.entered.await() }
            assertEquals(1, f.calls); assertEquals("caption", f.caption); assertEquals(10L, f.reply); assertFalse(f.album)
            assertTrue(f.received.single().document)
            assertArrayEquals(f.source.readBytes(), File(f.received.single().path).readBytes())
            f.finish.complete(Unit); f.completed()
            assertTrue(cleared); assertTrue(File(f.received.single().path).exists())
        }
    }

    @Test fun definiteRejectionDiscardsPreparedFileAndKeepsDraft() = runBlocking {
        Fixture().use { f ->
            f.result = PhotoSendResult(result = SendResult.Forbidden)
            var cleared = false
            f.send(callback = { cleared = true }); withTimeout(10_000) { f.entered.await() }
            val path = f.received.single().path
            f.finish.complete(Unit); f.completed()
            assertFalse(cleared); assertFalse(File(path).exists())
        }
    }

    @Test fun uncertainSendRetainsPreparedSourceAndDoesNotClearDraft() = runBlocking {
        Fixture().use { f ->
            f.result = PhotoSendResult(result = SendResult.Uncertain)
            var cleared = false
            f.send(callback = { cleared = true }); withTimeout(10_000) { f.entered.await() }
            f.finish.complete(Unit); f.completed()
            assertFalse(cleared); assertTrue(File(f.received.single().path).exists()); assertEquals(1, f.calls)
        }
    }

    @Test fun overlongCaptionDoesNotCopyOrSubmit() = runBlocking {
        Fixture().use { f ->
            var cleared = false
            f.send("x".repeat(1025)) { cleared = true }; f.completed()
            assertEquals(0, f.calls); assertFalse(cleared)
            assertFalse(File(f.root, "telegram/files/outgoing_photos").exists())
        }
    }

    @Test fun accountSwitchSuppressesOldSendCompletion() = runBlocking {
        Fixture().use { f ->
            var cleared = false
            f.send(callback = { cleared = true }); withTimeout(10_000) { f.entered.await() }
            f.status.value = ChatStatus(live = true, session = 2)
            f.finish.complete(Unit); f.completed()
            assertFalse(cleared)
        }
    }

    @Test fun accountSwitchDuringPreparationDiscardsFileWithoutSubmitting() = runBlocking {
        Fixture().use { f ->
            var cleared = false
            f.instrumentation.runOnMainSync {
                f.model.send(1, "caption", 10, Attachment("report.bin", f.uri(), "application/octet-stream"), onSent = { cleared = true })
                // IO may finish, but its Main continuation cannot run until this block returns.
                f.status.value = ChatStatus(live = true, session = 2)
            }
            f.completed()
            assertEquals(0, f.calls); assertFalse(cleared)
            assertTrue(File(f.root, "telegram/files/outgoing_photos").listFiles().orEmpty().isEmpty())
        }
    }
}

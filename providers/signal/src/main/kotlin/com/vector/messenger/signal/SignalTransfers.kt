package com.vector.messenger.signal

import com.vector.core.identity.CoreChatId
import com.vector.core.identity.CoreMessageId
import java.io.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.signal.libsignal.net.AuthMessagesService
import org.signal.libsignal.net.AuthenticatedChatConnection

class SignalMediaEntry internal constructor(val message: CoreMessageId, val item: SignalFile, val downloaded: Boolean, val timed: Boolean)

class SignalContent internal constructor(private val source: File, val item: SignalFile, private val once: Boolean,
    private val until: Long) : Closeable {
    @Volatile private var closed = false
    fun stream(): InputStream {
        check(!closed && System.currentTimeMillis() < until)
        return item.verified(source)
    }
    override fun close() {
        closed = true
        if (once) source.delete()
    }
}

/** All journal access runs on the inbox queue. Only encrypted file IO and network calls leave it. */
class SignalTransfers internal constructor(
    private val db: SignalJournal, private val owner: SignalInbox, private val scope: CoroutineScope,
    private val queue: CoroutineDispatcher, private val socket: () -> AuthenticatedChatConnection?,
    private val refresh: (String) -> Unit, private val drain: () -> Unit
) {
    private val cdn = SignalCdn()
    private val io = Dispatchers.IO.limitedParallelism(2)
    private val jobs = mutableMapOf<String, Job>()
    private val uploading = mutableSetOf<String>()
    private val states = MutableStateFlow<Map<String, Int>>(emptyMap())
    val progress = states.asStateFlow()
    private val revision = MutableStateFlow(0)
    val updates = revision.asStateFlow()
    internal fun invalidate() { revision.value++ }

    init {
        db.mediaRoot?.listFiles()?.filter { it.name.startsWith("stage-") || it.name.startsWith("once-") }?.forEach { it.delete() }
    }

    private fun report(key: String, job: Job, size: Long): (Long) -> Unit {
        var last = -1
        return { count ->
            job.ensureActive()
            val percent = (100 * count / size).coerceIn(0, 100).toInt()
            if (percent != last) {
                last = percent
                states.update { it + (key to percent) }
            }
        }
    }

    private fun transfer(key: String, uploadRow: String? = null, onFailure: (Boolean) -> Unit, run: suspend (Job) -> Unit) {
        if (jobs.containsKey(key) || (uploadRow != null && !uploading.add(uploadRow))) return
        jobs[key] = scope.launch {
            states.update { it + (key to 0) }
            try { run(currentCoroutineContext().job) }
            catch (e: Exception) {
                if (scope.isActive) onFailure(e is CancellationException)
            } finally {
                states.update { it - key }
                jobs.remove(key)
                if (uploadRow != null) uploading.remove(uploadRow)
            }
        }
    }

    fun cancel(key: String) { scope.launch { jobs[key]?.cancel() } }

    internal suspend fun stage(row: SignalRow, sources: List<SignalSource>, once: Boolean) {
        val root = checkNotNull(db.mediaRoot)
        val results = ArrayList<SignalFile>()
        val job = currentCoroutineContext().job
        try {
            for (source in sources) {
                withContext(io) {
                    val temp = File.createTempFile("stage-", ".enc", root)
                    try {
                        val item = SignalFile.stage(source, temp) { job.ensureActive() }
                        require(!once || item.photo || item.video)
                        check(temp.renameTo(db.mediaFile(row, item)))
                        results.add(item)
                    } finally { temp.delete() }
                }
            }
            row.data.files(results).put("once", once)
        } catch (e: Exception) {
            results.forEach { db.mediaFile(row, it).delete() }
            throw e
        }
    }

    internal suspend fun uploadStory(source: SignalSource): SignalFile {
        val root = checkNotNull(db.mediaRoot)
        val connection = checkNotNull(socket())
        return withContext(io) {
            val job = currentCoroutineContext().job
            val temp = File.createTempFile("stage-", ".enc", root)
            try {
                val file = SignalFile.stage(source, temp) { job.ensureActive() }
                require(file.photo || file.video)
                val form = AuthMessagesService(connection).getUploadForm(temp.length()).get(30, TimeUnit.SECONDS).value()
                cdn.upload(form, temp, file) { job.ensureActive() }
            } finally { temp.delete() }
        }
    }

    internal fun upload(row: SignalRow) {
        val key = row.files.first { it.local }.id
        transfer(key, row.key, { cancelled ->
            db.failSend(row.peer, row.timestamp, if (cancelled) "Upload cancelled." else "Attachment upload interrupted. Retry to continue.")
            refresh(row.peer)
            drain()
        }) { job ->
            val files = row.files.toMutableList()
            val total = files.filter { it.local }.sumOf { db.mediaFile(row, it).length() }
            val progress = report(key, job, total.coerceAtLeast(1))
            var completed = 0L
            for ((i, file) in files.withIndex()) {
                if (!file.local) continue
                val connection = checkNotNull(socket())
                val path = db.mediaFile(row, file)
                val uploaded = withContext(io) {
                    file.verified(path).close()
                    val form = AuthMessagesService(connection).getUploadForm(path.length()).get(30, TimeUnit.SECONDS).value()
                    job.ensureActive()
                    cdn.upload(form, path, file) { count -> progress(completed + count) }
                }
                val current = db.row(row.peer, row.id) ?: return@transfer
                if (current.status != SignalStatus.Sending) return@transfer
                completed += path.length()
                files[i] = uploaded
                db.put(current.key, current.data.files(files))
            }
            refresh(row.peer)
            drain()
        }
    }

    private fun find(id: CoreMessageId, key: String): Pair<SignalRow, SignalFile>? {
        if (!scope.isActive || id.chatId.accountId != owner.account || db.blocked(id.chatId.remoteId)) return null
        val row = if (id.remoteId.startsWith("story/")) {
            if (db.restricted(id.chatId.remoteId)) return null
            db.story(id.chatId.remoteId, id.remoteId)
        } else db.row(id.chatId.remoteId, id.remoteId)
        if (row == null) return null
        if (row.opened || row.data.optLong("deadline", Long.MAX_VALUE) <= System.currentTimeMillis()) return null
        return row to (row.files.firstOrNull { it.id == key } ?: return null)
    }

    private fun localFile(id: CoreMessageId, row: SignalRow, item: SignalFile) =
        if (id.remoteId.startsWith("story/")) db.storyMedia(row, item) else db.mediaFile(row, item)

    suspend fun available(id: CoreMessageId, key: String): Boolean = withContext(queue) {
        val (row, item) = find(id, key) ?: return@withContext false
        localFile(id, row, item).isFile
    }

    private val failures = MutableStateFlow<Set<String>>(emptySet())
    val failed = failures.asStateFlow()
    fun download(id: CoreMessageId, key: String) {
        scope.launch {
            val (row, item) = find(id, key) ?: return@launch
            val file = localFile(id, row, item)
            if (item.local || file.exists() || owner.cached) return@launch
            failures.update { it - key }
            transfer(key, onFailure = { cancelled ->
                if (!cancelled) failures.update { it + key }
                invalidate()
            }) { job ->
                try {
                    withContext(io) { cdn.download(item, file, report(key, job, item.size)) }
                } finally {
                    if (scope.isActive && find(id, key) == null) {
                        file.delete()
                        File(file.path + ".part").delete()
                    }
                }
                invalidate()
            }
        }
    }

    suspend fun open(id: CoreMessageId, key: String, consumeOnce: Boolean = false): SignalContent? = withContext(queue) {
        val (row, item) = find(id, key) ?: return@withContext null
        if (row.once != consumeOnce || (row.once && (row.outgoing || owner.cached))) return@withContext null
        var file = localFile(id, row, item)
        if (!file.isFile) return@withContext null
        if (row.once) {
            val held = File(file.parentFile, "once-" + file.name)
            if (!file.renameTo(held)) return@withContext null
            file = held
            db.atomic {
                db.consume(row)
                owner.viewed(row)
                val at = owner.mediaClock()
                db.put("mirror/" + index(at), JSONObject().put("time", at).put("peer", row.peer).put("opened", row.timestamp))
            }
            refresh(row.peer)
            scope.launch { drain() }
        }
        SignalContent(file, item, row.once, row.data.optLong("deadline", Long.MAX_VALUE))
    }

    suspend fun library(chat: CoreChatId?): List<SignalMediaEntry> = withContext(queue) {
        if (!scope.isActive || (chat != null && chat.accountId != owner.account)) return@withContext emptyList()
        val entries = mutableListOf<SignalMediaEntry>()
        var before: String? = null
        while (entries.size < 100 && scope.isActive) {
            val batch = db.keys("media/", before, 64)
            for (key in batch) {
                val ref = db.json(key) ?: continue
                val peer = ref.getString("peer")
                if ((chat != null && chat.remoteId != peer) || db.blocked(peer)) continue
                val row = db.row(peer, ref.getString("id")) ?: continue
                if (row.once || row.data.optLong("deadline", Long.MAX_VALUE) <= System.currentTimeMillis()) continue
                for (item in row.files) {
                    val downloaded = db.mediaFile(row, item).isFile
                    if (chat != null || (downloaded && !row.outgoing)) entries.add(
                        SignalMediaEntry(CoreMessageId(CoreChatId(owner.account, peer), row.id), item, downloaded, row.seconds > 0))
                }
            }
            if (batch.size < 64 || !scope.isActive) break
            before = batch.last()
            yield()
        }
        entries.take(100)
    }
}

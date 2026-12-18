package com.vector.messenger.signal

import com.vector.core.identity.*
import com.vector.core.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.signal.libsignal.net.*
import org.signal.libsignal.protocol.*
import org.signal.libsignal.usernames.Username
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SignalPeer internal constructor(val id: CoreChatId, val name: String, val changed: Boolean, val verified: Boolean,
    val contact: Boolean, val last: Long, val preview: String, val unread: Int, val pinned: Boolean, val photo: String,
    val expires: Boolean, val self: Boolean, val seconds: Int, val action: String?) {
    val stableKey = "signal/" + token(id.accountId.accountKey + "/" + id.remoteId)
    override fun toString() = "SignalPeer([redacted])"
}
class SignalPage internal constructor(val peer: String, val rows: List<SignalRow>, val older: Boolean)

private typealias Ack = ChatConnectionListener.ServerMessageAck

/** Operations are serialized on IO, including native callbacks. No polling, message bodies or keys in diagnostics. */
class SignalInbox internal constructor(private val db: SignalJournal, private val record: JSONObject, val cached: Boolean = false,
    private var transferKey: ByteArray? = null) {
    val account = AccountId(SignalProvider.providerId, record.getString("localId"))
    private val keys = SignalSessions(db, record)
    private val crypto = SignalCrypto(db, keys)
    private val profile = SignalProfile(db, record, keys.identityKeyPair.publicKey)
    val owner = profile.owner
    private val canEdit = MutableStateFlow(false)
    val editableProfile = canEdit.asStateFlow()
    private var profileRequested = false
    fun loadProfile() = task {
        val socket = chat ?: return@task
        if (profileRequested) return@task
        profileRequested = true
        try {
            profile.fetch(socket)
            canEdit.value = profile.editable
        } catch (_: Exception) { profileRequested = false }
    }

    suspend fun editProfile(first: String, last: String, about: String): Boolean = withContext(queue) {
        val socket = chat ?: return@withContext false
        if (closed || revoked || !profile.editable) return@withContext false
        try {
            profile.edit(socket, first.trim(), last.trim(), about.trim())
            true
        } catch (_: Exception) {
            profileRequested = false
            loadProfile()
            false
        } finally { canEdit.value = profile.editable }
    }
    private val network by lazy { Network(Network.Environment.PRODUCTION, AGENT, emptyMap(), Network.BuildVariant.PRODUCTION) }
    private val queue = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + queue)
    private var chat: AuthenticatedChatConnection? = null
    private var revoked = false

    private fun markRevoked() {
        revoked = true
        SignalProvider.verified(null)
        problem.value = "Signal revoked this link. Erase local data before linking again."
    }
    private var reconnect: Job? = null
    private var delayMs = 1000L
    @Volatile private var foreground = false
    @Volatile private var closed = false
    @Volatile private var ghost = true
    private var selected = ""
    private val pageSize = 40
    private var lastTyping = 0L
    private var typingEnd: Job? = null
    private val directory = MutableStateFlow<List<SignalPeer>>(emptyList())
    val peers = directory.asStateFlow()
    private val window = MutableStateFlow(SignalPage("", emptyList(), false))
    val page = window.asStateFlow()
    private val problem = MutableStateFlow<String?>(null)
    val error = problem.asStateFlow()
    private val typingPeer = MutableStateFlow<String?>(null)
    val typing = typingPeer.asStateFlow()
    private val reads = MutableStateFlow(db["privacy/read"]?.firstOrNull() == 1.toByte())
    val readReceipts = reads.asStateFlow()
    private val indicators = MutableStateFlow(db["privacy/typing"]?.firstOrNull() == 1.toByte())
    val typingIndicators = indicators.asStateFlow()
    private val number = MutableStateFlow<String?>(null)
    val safetyNumber = number.asStateFlow()
    private var next = db["clock"]?.decodeToString()?.toLong() ?: 0L

    private var expiry: Job? = null
    private var deadline: Long? = null

    val transfers = SignalTransfers(db, this, scope, queue, { chat }, { peer ->
        updatePeer(peer)
        if (selected == peer) updatePage()
        transfersChanged()
    }, ::drain)
    private fun transfersChanged() { transfers.invalidate() }
    internal fun mediaClock() = clock()
    internal fun viewed(row: SignalRow) {
        if (row.once && !row.outgoing && reads.value && !ghost && keys.pending(row.peer) == null)
            queueReceipt(row.peer, true, listOf(row.timestamp), viewed = true)
    }

    init { sweep(); refresh() }

    private fun sweep() {
        val affected = mutableSetOf<String>()
        val nextAt = db.expire(System.currentTimeMillis(), affected)
        if (affected.isNotEmpty()) transfersChanged()
        affected.forEach(::updatePeer)
        if (selected in affected) updatePage()
        if (nextAt == deadline && expiry?.isActive == true) return
        expiry?.cancel()
        deadline = nextAt
        expiry = nextAt?.let { due ->
            scope.launch {
                delay((due - System.currentTimeMillis()).coerceAtLeast(1))
                task { sweep() }
            }
        }
    }

    private fun clock(): Long {
        next = maxOf(next + 1, System.currentTimeMillis())
        db["clock"] = next.toString().encodeToByteArray()
        return next
    }

    private fun task(block: () -> Unit) {
        scope.launch {
            if (closed) return@launch
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (change: IdentityChanged) { changed(change) }
            catch (e: Rejected) { problem.value = e.reason }
            catch (_: Exception) { problem.value = "Signal could not complete this operation. Try reconnecting." }
        }
    }

    private fun changed(change: IdentityChanged) {
        db.atomic {
            db["changed/" + token(change.peer)] = change.replacement.serialize()
            rememberPeer(change.peer)
        }
        number.value = null
        problem.value = "Safety number changed. Compare it before continuing."
        keys.conflict = null
        refresh()
    }

    val primary = record.getInt("deviceId") == 1
    val discoverContacts = primary && record.optBoolean("discoverContacts")
    @Volatile private var phonebook: ((String) -> Map<String, String>)? = null

    fun setForeground(active: Boolean, contacts: ((String) -> Map<String, String>)? = null) {
        phonebook = if (active && discoverContacts) contacts else null
        foreground = active
        task { if (active) { sweep(); connect() } else disconnect() }
    }

    fun setGhost(enabled: Boolean) { ghost = enabled }
    fun privacy(read: Boolean, typing: Boolean) = task {
        db.atomic {
            db["privacy/read"] = byteArrayOf(if (read) 1 else 0)
            db["privacy/typing"] = byteArrayOf(if (typing) 1 else 0)
        }
        reads.value = read
        indicators.value = typing
    }

    suspend fun close() {
        closed = true
        foreground = false
        withContext(queue) {
            disconnect()
            transferKey?.fill(0)
            transferKey = null
            scope.cancel()
            window.value = SignalPage("", emptyList(), false)
            directory.value = emptyList()
            db.close()
        }
    }

    private fun disconnect() {
        reconnect?.cancel()
        reconnect = null
        val socket = chat
        chat = null
        profileRequested = false
        canEdit.value = false
        runCatching { socket?.disconnect() }
        if (!revoked && !cached) SignalProvider.state(ProviderConnectionState.Disconnected)
    }

    private fun retry(wait: Long = delayMs) {
        if (!foreground || closed) return
        reconnect?.cancel()
        delayMs = (delayMs * 2).coerceAtMost(60_000)
        reconnect = scope.launch {
            delay(wait)
            reconnect = null
            task { if (chat == null) connect() else drain() }
        }
    }

    private val listener = object : ChatConnectionListener {
        override fun onIncomingMessage(connection: ChatConnection, envelope: ByteArray, timestamp: Long, ack: Ack) {
            task {
                if (connection !== chat || revoked) return@task
                try { receive(envelope, ack) }
                catch (e: Exception) {
                    val conflict = keys.conflict
                    keys.conflict = null
                    if (conflict != null) throw conflict
                    if (e is IdentityChanged) throw e
                    problem.value = "Could not verify an incoming Signal message. Reconnect to retry."
                }
            }
        }
        override fun onConnectionInterrupted(connection: ChatConnection, cause: ChatServiceException?) {
            task {
                if (connection === chat) {
                    disconnect()
                    if (cause is DeviceDeregisteredException) markRevoked()
                    else retry()
                }
            }
        }
    }

    private fun connect() {
        if (cached || chat != null || !foreground || closed || revoked) return
        SignalProvider.state(ProviderConnectionState.Connecting)
        try {
            val socket = network.connectAuthChat(if (primary) keys.self else keys.self + "." + keys.local.deviceId,
                record.getString("password"), false, listener).get(25, TimeUnit.SECONDS)
            chat = socket
            socket.start()
            SignalProvider.state(ProviderConnectionState.Connected)
            problem.value = null
            delayMs = 1000
            try { replenish(db, record, AuthKeysService(socket)) }
            catch (_: Exception) { problem.value = "Signal prekey refresh failed. Reconnect to retry." }
        } catch (e: Exception) {
            disconnect()
            if (e is DeviceDeregisteredException || e.cause is DeviceDeregisteredException) markRevoked()
            else retry()
            return
        }
        chat?.let(::downloadHistory)
        downloadNext()
        if (primary) {
            if (discoverContacts && db["snapshot"] == null) requestSync()
        } else if (db["requested"] == null && db["snapshot"] == null) requestSync()
        drain()
        loadProfile()
    }

    fun networkAvailable() = task {
        if (foreground && chat == null && reconnect?.isActive == true) {
            reconnect?.cancel()
            reconnect = null
            connect()
        }
    }

    fun reconnect() = task { disconnect(); connect() }

    private fun rememberPeer(peer: String, title: String? = null) {
        val info = db.info(peer)
        if (title != null) {
            info.put("username", title)
            if (!info.optBoolean("contact")) info.put("name", title)
        }
        db.put(peerKey(peer), info)
    }

    private fun project(info: JSONObject, flags: Set<String>? = null): SignalPeer? {
        val peer = info.getString("peer")
        val hash = token(peer)
        fun has(prefix: String): Boolean {
            val key = prefix + hash
            return (flags == null || key in flags) && db[key] != null
        }
        if (has("blocked/")) return null
        val pending = has("changed/")
        if (!pending && info.has("contactTime") && !info.optBoolean("contact") && !info.has("last") && !info.has("username")) return null
        return SignalPeer(CoreChatId(account, peer), if (peer == keys.self) "Note to Self" else info.getString("name"), pending,
            !pending && has("verified/"), info.optBoolean("contact"),
            info.optLong("last"), info.optString("preview"), info.optInt("unread"),
            info.optBoolean("pinned"), info.optString("photo"), info.optBoolean("expires"), peer == keys.self,
            info.optInt("seconds"), info.optString("action").takeIf { it.isNotEmpty() })
    }

    private fun refresh() {
        val flags = listOf("blocked/", "verified/", "changed/").flatMap { db.keys(it, limit = Int.MAX_VALUE) }.toSet()
        directory.value = db.page("peer/", null, Int.MAX_VALUE).mapNotNull { bytes ->
            val info = JSONObject(bytes.decodeToString())
            if (!info.has("last") && !info.has("contactTime")) {
                val peer = info.getString("peer")
                db.page(messagePrefix(peer), null, 1).firstOrNull()?.let {
                    val latest = SignalRow(JSONObject(it.decodeToString()))
                    info.put("last", latest.timestamp).put("preview", latest.preview.take(120))
                    db.put(peerKey(peer), info)
                }
            }
            project(info, flags)
        }
        if (selected.isNotEmpty() && directory.value.none { it.id.remoteId == selected }) selected = ""
        updatePage()
    }

    private fun updatePeer(peer: String) {
        transfersChanged()
        val entry = project(db.info(peer)) ?: return
        val list = directory.value
        val i = list.indexOfFirst { it.id == entry.id }
        if (i < 0) directory.value = list + entry
        else if (list[i] != entry) directory.value = list.toMutableList().apply { set(i, entry) }
    }

    fun pin(id: CoreChatId, pinned: Boolean) = task {
        require(id.accountId == account && directory.value.any { it.id == id })
        db.put(peerKey(id.remoteId), db.info(id.remoteId).put("pinned", pinned))
        updatePeer(id.remoteId)
    }

    suspend fun avatar(id: CoreChatId): ByteArray? = withContext(queue) {
        if (closed || id.accountId != account || db.blocked(id.remoteId)) null else db["avatar/" + token(id.remoteId)]
    }

    private val sync = SignalSync(db, keys.self)
    private val progress = MutableStateFlow(if (cached) "Offline · saved contacts" else if (primary && !discoverContacts) "Contact discovery off" else if (db["snapshot"] != null) "Contacts synced" else "Waiting for contact sync")
    val syncState = progress.asStateFlow()
    private var downloading = false

    fun requestSync() = task {
        val socket = chat ?: return@task
        if (primary) {
            if (!discoverContacts || !foreground) return@task
            progress.value = "Requesting contacts"
            try {
                val numbers = checkNotNull(phonebook)(record.getString("region"))
                if (!foreground || closed) return@task
                val count = sync.discover(network, socket, numbers, clock())
                refresh()
                progress.value = "Signal contacts found · $count"
            } catch (_: SecurityException) {
                progress.value = "Contact access is off. Allow Contacts in Android settings to refresh."
            } catch (_: Exception) {
                progress.value = "Signal contact discovery failed. Retry when connected."
            }
            return@task
        }
        progress.value = "Requesting contacts"
        try {
            establish(keys.self)
            for (type in listOf(3, 1)) {
                val packets = crypto.packets(keys.self, SignalWire.syncRequest(type), null)
                AuthMessagesService(socket).sendSyncMessage(clock(), packets, false).get(30, TimeUnit.SECONDS).value()
            }
            db["requested"] = byteArrayOf(1)
            progress.value = "Waiting for primary device"
        } catch (_: Exception) {
            progress.value = "Sync request failed. Retry with your primary device online."
        }
        downloadNext()
    }

    private val transfer = MutableStateFlow(when {
        primary -> "This registration receives new messages. Previous history was not transferred."
        transferKey != null -> "Waiting for history from your phone"
        else -> db["history/result"]?.decodeToString() ?: "Earlier history unavailable. Link with history to request it."
    })
    val history = transfer.asStateFlow()
    private var importing = false
    private val transferDeadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)

    private fun finishHistory(status: String) {
        transferKey?.fill(0)
        transferKey = null
        transfer.value = status
        runCatching { db["history/result"] = status.encodeToByteArray() }
    }

    private fun downloadHistory(socket: AuthenticatedChatConnection) {
        val secret = transferKey ?: return
        if (importing || !foreground || closed) return
        importing = true
        scope.launch {
            try {
                while (foreground && !closed && chat === socket && System.nanoTime() < transferDeadline) {
                    val response = withContext(Dispatchers.IO) {
                        socket.send(ChatConnection.Request("GET", "/v1/devices/transfer_archive?timeout=25",
                            emptyMap(), null, 35000)).get(40, TimeUnit.SECONDS)
                    }
                    if (response.status() == 204) { delay(1000); continue }
                    require(response.status() == 200)
                    val archive = JSONObject(response.body().decodeToString())
                    if (archive.has("error") && !archive.isNull("error")) {
                        finishHistory(if (archive.getString("error") == "CONTINUE_WITHOUT_UPLOAD")
                            "Your phone skipped history transfer." else "Your phone could not transfer history. Relinking is required.")
                        return@launch
                    }
                    transfer.value = "Verifying encrypted history"
                    val data = withContext(Dispatchers.IO) {
                        SignalContacts.fetch(archive.getLong("cdn"), archive.getString("key"), SignalHistory.MAX_ARCHIVE)
                    }
                    try {
                        SignalHistory.open(keys.self, secret, data).use { frames ->
                            transfer.value = "Importing direct text history"
                            val count = db.atomic {
                                SignalHistory(keys.self, db).importFrames(frames) { !closed && isActive }
                            }
                            finishHistory("Imported $count supported history messages")
                        }
                    } finally { data.fill(0) }
                    refresh()
                    return@launch
                }
                if (!closed && System.nanoTime() >= transferDeadline) finishHistory("History transfer expired. Relink to retry.")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (!closed && foreground && chat === socket && transferKey != null) finishHistory("History import failed. Relink to retry.")
            } finally {
                importing = false
                if (!closed && transferKey != null && foreground && chat !== socket) chat?.let(::downloadHistory)
            }
        }
    }

    private fun downloadNext() {
        if (downloading || closed || !foreground) return
        val key = db.keys("sync/", limit = Int.MAX_VALUE).lastOrNull() ?: return
        val update = Fields(db[key]!!)
        val at = key.substringAfter('/').toLong()
        downloading = true
        progress.value = "Downloading contacts"
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { SignalContacts.download(update.blobs.getValue(1)) }
                val complete = update.numbers[2] == 1L
                val changed = mutableSetOf<String>()
                try {
                    if (closed || db[key] == null) return@launch
                    db.atomic {
                        sync.contacts(bytes, complete, at, changed)
                        if (complete) db["snapshot"] = at.toString().encodeToByteArray()
                        db[key] = null
                    }
                } finally { bytes.fill(0) }
                progress.value = "Contacts synced"
                if (complete || changed.size > 32) refresh() else changed.forEach(::updatePeer)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                progress.value = "Contact sync failed. Previous data retained."
                return@launch
            } finally {
                downloading = false
                if (!closed && db[key] == null) downloadNext()
            }
        }
    }

    private fun updatePage(append: Boolean = false) {
        val peer = selected
        if (peer.isEmpty()) { window.value = SignalPage("", emptyList(), false); return }
        val previous = window.value.rows.takeIf { window.value.peer == peer }.orEmpty()
        val before = if (append) previous.lastOrNull()?.key else null
        val limit = if (append) pageSize else maxOf(pageSize, previous.size)
        val batch = db.page(messagePrefix(peer), before, limit + 1)
        val rows = batch.take(limit).map { bytes ->
            try { SignalRow(JSONObject(bytes.decodeToString())) } finally { bytes.fill(0) }
        }
        window.value = SignalPage(peer, if (append) previous + rows else rows, batch.size > limit)
    }

    fun openNotes() = task {
        if (cached || revoked) return@task
        rememberPeer(keys.self)
        updatePeer(keys.self)
        select(keys.self)
    }

    fun open(peer: String) = task { select(peer) }

    private fun select(peer: String) {
        require(peer.isEmpty() || directory.value.any { it.id.remoteId == peer })
        selected = peer
        typingPeer.value = null
        lastTyping = 0
        number.value = null
        updatePage()
    }

    fun older() = task { if (window.value.older) updatePage(append = true) }

    fun lookup(input: String) = task {
        if (cached || revoked) return@task
        problem.value = null
        val name = input.trim().removePrefix("@")
        val hash = try { Username(name).hash } catch (_: Exception) {
            problem.value = "Enter the exact Signal username, including its numeric suffix."
            return@task
        }
        val socket = network.connectUnauthChat(listener).get(25, TimeUnit.SECONDS)
        val aci = try {
            socket.start()
            UnauthUsernamesService(socket).lookUpUsernameHash(hash).get(30, TimeUnit.SECONDS).value()
        } finally { socket.disconnect() }
        val peer = aci?.toServiceIdString()
        if (peer == null || peer == keys.self) {
            problem.value = if (peer == null) "No Signal account found for this username." else "Choose another Signal account."
            return@task
        }
        if (db.blocked(peer)) { problem.value = "This Signal account is blocked."; return@task }
        establish(peer)
        rememberPeer(peer, name)
        selected = peer
        number.value = null
        lastTyping = 0
        refresh()
    }

    private fun establish(peer: String) {
        val socket = chat ?: throw IOException()
        val (identity, bundles) = AuthKeysService(socket).getPreKeys(ServiceId.Aci.parseFromString(peer),
            DeviceSpecifier.AllDevices).get(30, TimeUnit.SECONDS).value()
        val remote = if (peer == keys.self) bundles.filter { it.deviceId != keys.local.deviceId } else bundles
        if (remote.isEmpty()) {
            if (peer == keys.self) throw NoOtherDevice()
            throw Rejected()
        }
        crypto.establish(peer, identity, remote)
    }

    fun safety(peer: String) = task {
        if (peer != selected || peer == keys.self || cached || revoked) return@task
        number.value = null
        if (keys.known(peer) == null && keys.pending(peer) == null) establish(peer)
        if (selected == peer) number.value = keys.safety(peer)
    }

    fun verify(peer: String, compared: String) = task {
        require(selected == peer && !cached && !revoked && number.value == compared)
        db.atomic {
            if (keys.pending(peer) != null) {
                for (id in listOf("out/", "failed/").flatMap { db.keys(it, limit = Int.MAX_VALUE) }) {
                    val entry = db.json(id)!!
                    if (entry.getString("peer") == peer) {
                        db.advance(peer, entry.getLong("time"), SignalStatus.Failed)
                        db[id] = null
                        db.clearAction(peer, entry.getLong("time"))
                    }
                }
            }
            keys.confirm(peer, compared)
        }
        number.value = null
        problem.value = null
        refresh()
        disconnect()
        connect()
    }

    suspend fun sendMedia(id: CoreChatId, caption: String, reply: CoreMessageId?, files: List<SignalSource>, once: Boolean): Boolean {
        if (files.size !in 1..MAX_ITEMS || (once && (files.size != 1 || caption.isNotEmpty() || reply != null || id.remoteId == keys.self))) return false
        return send(id, caption, reply, files, once) is CoreResult.Success
    }

    internal suspend fun send(id: CoreChatId, text: String, reply: CoreMessageId?,
                              sources: List<SignalSource> = emptyList(), once: Boolean = false): CoreResult<CommandReceipt> = withContext(queue) {
        if (revoked || cached || closed || id.accountId != account || directory.value.none { it.id == id } || (reply != null && reply.chatId != id))
            return@withContext CoreResult.Failure(ProviderError.InvalidIdentity)
        if (sources.isEmpty() && text.isBlank()) return@withContext CoreResult.Failure(ProviderError.EmptyText)
        if (text.encodeToByteArray().size > 2000) return@withContext CoreResult.Failure(ProviderError.TextTooLong)
        if (reply != null && db.row(id.remoteId, reply.remoteId)?.accepted != true)
            return@withContext CoreResult.Failure(ProviderError.MessageNotFound)
        if (db.info(id.remoteId).has("action") || db.restricted(id.remoteId) || keys.pending(id.remoteId) != null) return@withContext CoreResult.Failure(ProviderError.PermissionDenied)
        val row = SignalRow(id.remoteId, clock(), true, text, reply?.remoteId)
        if (sources.isNotEmpty()) {
            try { transfers.stage(row, sources, once) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return@withContext CoreResult.Failure(ProviderError.FileUnavailable) }
            if (closed || revoked || db.restricted(row.peer) || keys.pending(row.peer) != null || db.info(row.peer).has("action")) {
                row.files.forEach { db.mediaFile(row, it).delete() }
                return@withContext CoreResult.Failure(ProviderError.PermissionDenied)
            }
        }
        db.atomic {
            val info = db.info(row.peer)
            row.data.put("seconds", info.optInt("seconds")).put("version", info.optInt("version"))
            db.record(row)
            db.put("out/" + index(row.timestamp), JSONObject().put("time", row.timestamp).put("peer", row.peer))
        }
        updatePeer(row.peer)
        updatePage()
        task { drain() }
        CoreResult.Success(CommandReceipt.Accepted)
    }

    suspend fun search(id: CoreChatId, query: String): List<SignalRow> = withContext(queue) {
        if (closed || id.accountId != account || selected != id.remoteId || query.isBlank()) return@withContext emptyList()
        val results = ArrayList<SignalRow>()
        var before: String? = null
        while (!closed && selected == id.remoteId) {
            val batch = db.page(messagePrefix(selected), before, 64)
            for (bytes in batch) {
                val row = try { SignalRow(JSONObject(bytes.decodeToString())) } finally { bytes.fill(0) }
                before = row.key
                if (row.body.contains(query, ignoreCase = true) && row.data.optLong("deadline", Long.MAX_VALUE) > System.currentTimeMillis())
                    results.add(row)
                if (results.size >= 100) return@withContext results
            }
            if (batch.size < 64) break
            yield()
        }
        results
    }

    internal suspend fun react(id: CoreMessageId, emoji: String): Boolean = withContext(queue) {
        if (emoji !in setOf("❤️", "👍", "😂", "😮", "😢", "👎")) return@withContext false
        change(id.chatId, id) { at, row -> SignalWire.reaction(at, row!!, keys.self, emoji) }
    }

    fun delete(id: CoreMessageId, everyone: Boolean) = task {
        if (everyone) change(id.chatId, id) { at, row ->
            require(row!!.canDelete(at))
            SignalWire.delete(at, row)
        } else if (id.chatId.accountId == account && selected == id.chatId.remoteId && !cached) {
            val row = db.row(selected, id.remoteId) ?: return@task
            if (!row.accepted || db.info(selected).has("action")) return@task
            db.atomic { db.erase(row) }
            updatePeer(selected)
            updatePage()
        }
    }

    fun timer(id: CoreChatId, seconds: Int) = task {
        require(seconds in 0..MAX_TIMER)
        change(id, null) { at, _ -> SignalWire.timer(at, seconds, Math.addExact(db.info(selected).optInt("version"), 1)) }
    }

    internal suspend fun edit(id: CoreMessageId, text: String): Boolean = withContext(queue) {
        if (text.isBlank() || text.encodeToByteArray().size > 2000) return@withContext false
        change(id.chatId, id) { at, row ->
            if (!row!!.canEdit(at, selected == keys.self)) null else SignalWire.edit(at, row, text)
        }
    }

    private fun change(chatId: CoreChatId, target: CoreMessageId?, encode: (Long, SignalRow?) -> ByteArray?): Boolean {
        if (cached || revoked || closed || chatId.accountId != account || selected != chatId.remoteId ||
            db.blocked(selected) || keys.pending(selected) != null) return false
        val info = db.info(selected)
        if (info.has("action")) return false
        val row = target?.let { db.row(selected, it.remoteId)?.takeIf { r -> r.accepted } ?: return false }
        val at = clock()
        val payload = encode(at, row) ?: return false
        db.atomic {
            db.put("out/" + index(at), JSONObject().put("time", at).put("peer", selected)
                .put("target", row?.id).put("event", payload.base64()))
            db.put(peerKey(selected), info.put("action", "Update pending").put("actionAt", at))
        }
        updatePeer(selected)
        task { drain() }
        return true
    }

    fun retryUpdate(id: CoreChatId, cancel: Boolean) = task {
        if (id.accountId != account || selected != id.remoteId || cached || revoked) return@task
        val info = db.info(selected)
        val suffix = index(info.optLong("actionAt"))
        val item = db.json("failed/" + suffix) ?: return@task
        if (!item.has("event") || item.optString("peer") != selected) return@task
        db.atomic {
            db["failed/" + suffix] = null
            if (cancel) info.remove("action") else {
                item.remove("attempts")
                db.put("out/" + suffix, item)
                info.put("action", "Update pending")
            }
            db.put(peerKey(selected), info)
        }
        updatePeer(selected)
        if (!cancel) drain()
    }

    private class NoOtherDevice : Exception()

    fun retryMessage(id: CoreMessageId) = task {
        if (cached || revoked || id.chatId.accountId != account || id.chatId.remoteId != selected) return@task
        val row = db.row(selected, id.remoteId) ?: return@task
        if (!row.outgoing || db.restricted(selected) || keys.pending(selected) != null) return@task
        if (!db.retrySend(selected, row.timestamp)) return@task
        problem.value = null
        updatePage()
        if (chat == null) connect() else drain()
    }

    private fun transmit(peer: String, at: Long, body: ByteArray, out: String? = null, ephemeral: Boolean = false, urgent: Boolean = out != null) {
        val socket = chat ?: throw IOException()
        val frozen = out != null && db.json(out)?.has("packets") == true
        if (peer == keys.self && !record.optBoolean("hasLinkedPeers", true)) throw NoOtherDevice()
        if (!frozen && crypto.devices(peer).isEmpty()) establish(peer)
        // Signal's Note to Self is a sent transcript to our other devices.
        val self = peer == keys.self
        val content = if (self) {
            require(out != null && !ephemeral)
            SignalWire.sentCopy(peer, at, body)
        } else body
        val service = AuthMessagesService(socket)
        repeat(2) { attempt ->
            val packets = try {
                crypto.packets(peer, content, out)
            } catch (missing: NoSessionException) {
                if (frozen) throw missing
                establish(peer)
                crypto.packets(peer, content, out)
            }
            val result = if (self) service.sendSyncMessage(at, packets, true).get(30, TimeUnit.SECONDS)
                else service.sendMessage(ServiceId.Aci.parseFromString(peer), at, packets, ephemeral, urgent).get(30, TimeUnit.SECONDS)
            when (result) {
                is RequestResult.Success -> return
                is RequestResult.NonSuccess -> {
                    if (result.error !is MismatchedDeviceException || attempt != 0) throw Rejected(result.error)
                    // Signal explicitly rejected the entire batch. Refresh all device registrations.
                    establish(peer)
                    if (out != null) db.put(out, db.json(out)!!.apply { remove("packets") })
                }
                is RequestResult.RetryableNetworkError -> {
                    if (out != null) retry(maxOf(delayMs, result.retryAfter?.toMillis() ?: 0L))
                    throw IOException()
                }
                is RequestResult.ApplicationError -> throw Rejected(result.cause)
            }
        }
    }

    // Never re-send a recipient's message just because the separate self transcript failed.
    private fun mirror() {
        val socket = chat ?: return
        for (key in db.keys("mirror/", limit = Int.MAX_VALUE).asReversed()) {
            if (!foreground || closed) return
            if (deadline?.let { it <= System.currentTimeMillis() } == true) sweep()
            try {
                val item = db.json(key) ?: continue
                val at = item.getLong("time")
                val peer = item.getString("peer")
                val read = item.optBoolean("read")
                if (!record.optBoolean("hasLinkedPeers", true) || db.blocked(peer) || (read && (ghost || !reads.value))) {
                    db[key] = null
                    continue
                }
                if (crypto.devices(keys.self).isEmpty()) establish(keys.self)
                val body = if (item.has("opened")) SignalWire.opened(peer, item.getLong("opened"))
                else if (item.has("onceCopy")) item.getString("onceCopy").unbase()
                else if (read) SignalWire.readCopy(peer, item.getJSONArray("times").let { times ->
                    List(times.length()) { times.getLong(it) }
                }) else if (item.has("event")) {
                    SignalWire.sentCopy(peer, at, item.getString("event").unbase(), item.optLong("started", at))
                } else {
                    val row = checkNotNull(db.row(peer, rowId(at, true)))
                    val reply = row.replyId?.let { db.row(peer, it) }
                    SignalWire.sentCopy(peer, at, SignalWire.message(at, row.body, reply, keys.self, row.seconds,
                        row.data.optInt("version")), row.data.optLong("started", at))
                }
                for (attempt in 0..1) {
                    val packets = crypto.packets(keys.self, body, key)
                    val result = AuthMessagesService(socket).sendSyncMessage(at, packets, !read).get(30, TimeUnit.SECONDS)
                    if (result is RequestResult.NonSuccess && result.error is MismatchedDeviceException && attempt == 0) {
                        establish(keys.self)
                        db.put(key, item.apply { remove("packets") })
                    } else {
                        result.value()
                        db[key] = null
                        break
                    }
                }
            } catch (_: NoOtherDevice) {
                // A sole primary has no other device to mirror to.
                db[key] = null
            } catch (_: Exception) {
                val saved = db.json(key) ?: continue
                val count = saved.optInt("attempts") + 1
                db.put(key, saved.put("attempts", count))
                if (count < 5) {
                    problem.value = "Linked-device update pending. Retrying…"
                    if (reconnect?.isActive != true) retry()
                } else problem.value = "Linked-device update pending. Reconnect to retry."
                return
            }
        }
    }

    private fun drain() {
        if (chat == null || revoked || closed || !foreground || reconnect?.isActive == true) return
        val ids = db.keys("out/", limit = Int.MAX_VALUE).asReversed()
        var pageChanged = false
        for (id in ids) {
            if (!foreground || closed) break
            if (deadline?.let { it <= System.currentTimeMillis() } == true) sweep()
            val pending = db.json(id) ?: continue
            val at = pending.getLong("time")
            val peer = pending.getString("peer")
            if (keys.pending(peer) != null) continue
            if (pending.has("receipt")) {
                val read = pending.getBoolean("receipt")
                if (db.blocked(peer) || keys.pending(peer) != null || (read && (ghost || !reads.value))) {
                    db[id] = null
                    continue
                }
                val times = pending.getJSONArray("times")
                try {
                    transmit(peer, at, SignalWire.receipt(read, List(times.length()) { times.getLong(it) }, pending.optBoolean("viewed")), id, urgent = false)
                    db[id] = null
                } catch (e: IdentityChanged) {
                    db[id] = null
                    changed(e)
                } catch (e: Exception) {
                    val saved = db.json(id) ?: continue
                    val count = saved.optInt("attempts") + 1
                    if (count >= 5 || e is Rejected) db[id] = null else {
                        db.put(id, saved.put("attempts", count))
                        if (reconnect?.isActive != true) retry()
                        break
                    }
                }
                continue
            }
            if (peer == selected) pageChanged = true
            val upload = if (pending.has("event")) null else db.row(peer, rowId(at, true))
            if (upload != null && upload.files.any { it.local } && !db.restricted(peer)) {
                transfers.upload(upload)
                continue
            }
            val event = pending.optString("event").takeIf { it.isNotEmpty() }?.unbase()
            if (db.blocked(peer) || (event == null && db.restricted(peer))) {
                db.atomic { db.advance(peer, at, SignalStatus.Failed); db[id] = null; db.clearAction(peer, at) }
                continue
            }
            try {
                val body = event ?: run {
                    val row = checkNotNull(db.row(peer, rowId(at, true)))
                    val reply = row.replyId?.let { db.row(peer, it) }
                    SignalWire.message(at, row.body, reply, keys.self, row.seconds, row.data.optInt("version"), row.files, row.once)
                }
                transmit(peer, at, body, id)
                db.atomic {
                    if (event != null) {
                        val fields = SignalWire.parse(event)
                        db.applyDirect(peer, keys.self, at, true, fields.blobs[1], fields.blobs[11])
                        db[id] = null
                        db.clearAction(peer, at)
                    } else {
                        db.advance(peer, at, SignalStatus.Sent)
                    }
                    if (peer != keys.self && record.optBoolean("hasLinkedPeers", true)) {
                        val copy = JSONObject().put("time", at).put("peer", peer)
                        if (upload?.once == true) copy.put("onceCopy", SignalWire.sentCopy(peer, at, body).base64())
                        else copy.put("event", body.base64()).put("target", pending.opt("target")).put("started", System.currentTimeMillis())
                        db.put("mirror/" + index(at), copy)
                    }
                }
                updatePeer(peer)
                sweep()
                delayMs = 1000
                problem.value = null
            } catch (e: IdentityChanged) { changed(e) }
            catch (e: Exception) {
                val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                if (cause is DeviceDeregisteredException) { markRevoked(); return }
                if (cause is IOException || cause is java.util.concurrent.TimeoutException) {
                    // Reload after encryption. The pre-send snapshot lacks the ratchet output.
                    val saved = db.json(id) ?: continue
                    val count = saved.optInt("attempts") + 1
                    if (count < 5) {
                        if (cause is java.util.concurrent.TimeoutException || cause is ConnectionInvalidatedException) {
                            disconnect()
                        }
                        db.put(id, saved.put("attempts", count))
                        if (reconnect?.isActive != true) retry()
                        problem.value = "Signal connection interrupted. Retrying…"
                        break
                    }
                }
                val reason = when (cause) {
                    is Rejected -> cause.reason
                    is NoOtherDevice -> "Note to Self needs another linked device."
                    is IOException, is java.util.concurrent.TimeoutException -> "Delivery unconfirmed. Retry the original packet."
                    is NoSessionException -> "Missing Signal session. Retry to refresh device keys."
                    else -> "Could not prepare or submit this encrypted message."
                }
                if (event == null) db.failSend(peer, at, reason) else {
                    db.atomic {
                        db.put("failed/" + index(at), db.json(id)!!)
                        db[id] = null
                        db.put(peerKey(peer), db.info(peer).put("action", reason))
                    }
                    updatePeer(peer)
                }
            }
        }
        if (pageChanged) updatePage()
        mirror()
    }

    fun composing(peer: String, active: Boolean) = task {
        if (peer == keys.self || db.restricted(peer) || !foreground || ghost || !indicators.value || chat == null || selected != peer || keys.pending(peer) != null) return@task
        val at = System.currentTimeMillis()
        if (active && at - lastTyping < 10_000) return@task
        lastTyping = if (active) at else 0
        transmit(peer, at, SignalWire.typing(at, active), ephemeral = true)
    }

    private fun queueReceipt(peer: String, read: Boolean, times: List<Long>, viewed: Boolean = false) {
        val at = clock()
        db.put("out/" + index(at), JSONObject().put("time", at).put("peer", peer)
            .put("receipt", read).put("viewed", viewed).put("times", org.json.JSONArray(times)))
    }

    fun visible(peer: String, ids: List<String>) = task {
        if (!foreground || peer != selected || db.blocked(peer)) return@task
        val rows = ids.mapNotNull { db.row(peer, it) }.filter { !it.outgoing && !it.data.optBoolean("seen") }
        if (rows.isEmpty()) return@task
        val report = !cached && !revoked && !ghost && reads.value && keys.pending(peer) == null
        db.atomic {
            rows.forEach { sync.read(peer, it.timestamp) }
            if (report) {
                val times = rows.map { it.revision }
                queueReceipt(peer, true, times)
                val at = clock()
                db.put("mirror/" + index(at), JSONObject().put("time", at).put("peer", peer).put("read", true)
                    .put("times", org.json.JSONArray(times)))
            }
        }
        sweep()
        updatePeer(peer)
        if (report) drain()
    }

    private fun receive(bytes: ByteArray, ack: Ack) {
        val envelope = Fields(bytes)
        val type = envelope.numbers[1]?.toInt()
        val time = envelope.numbers[5] ?: return
        // PNI receipts (including setup traffic) cannot identify an ACI conversation.
        if (type !in listOf(1, 3, 5, 6) || envelope.numbers[16] == 1L ||
            envelope.isPni(20, 13) || envelope.isPni(19, 11)) {
            ack.send()
            return
        }
        if (envelope.aci(20, 13)?.let { it != keys.self } == true) return
        var delivery: String? = null
        var fromSelf = false
        var reload = false
        val updates = mutableSetOf<String>()
        var updated: String? = null
        var refreshPage = false
        try {
            db.atomic {
                if (type == 5) {
                    val source = envelope.aci(19, 11) ?: return@atomic
                    db.advance(source, time, SignalStatus.Delivered)
                    refreshPage = source == selected
                    return@atomic
                }
                val (peer, content) = crypto.decrypt(envelope) ?: return@atomic
                if (peer == keys.self) {
                    val payload = content.blobs[2] ?: return@atomic
                    sync.apply(payload, time, updates) { reload = true }
                    fromSelf = true
                    return@atomic
                }
                if (db.blocked(peer)) return@atomic
                content.blobs[5]?.let {
                    val receipt = Fields(it)
                    val state = when (receipt.numbers[1] ?: 0L) {
                        0L -> SignalStatus.Delivered
                        1L, 2L -> SignalStatus.Read
                        else -> return@atomic
                    }
                    receipt.repeated.forEach { at ->
                        db.advance(peer, at, state)
                        if (receipt.numbers[1] == 2L) db.resolve(peer, at, true)?.takeIf { it.once }?.let {
                            db.put(it.key, it.data.put("viewed", true))
                        }
                    }
                    refreshPage = selected == peer
                }
                content.blobs[6]?.let {
                    val event = Fields(it)
                    if (3 !in event.blobs && event.numbers[1] == time && selected == peer && indicators.value) {
                        typingPeer.value = if (event.numbers[2] == 0L) peer else null
                        typingEnd?.cancel()
                        typingEnd = scope.launch { delay(15_000); typingPeer.value = null }
                    }
                }
                if (!db.applyDirect(peer, keys.self, time, false, content.blobs[1], content.blobs[11])) return@atomic
                updated = peer
                refreshPage = selected == peer
                if (type == 6 && keys.pending(peer) == null) {
                    queueReceipt(peer, false, listOf(time))
                    delivery = peer
                }
            }
        } catch (_: DuplicateMessageException) { ack.send(); return }
        catch (_: org.signal.libsignal.metadata.ProtocolDuplicateMessageException) { ack.send(); return }
        ack.send()
        sweep()
        if (fromSelf) {
            if (reload) refresh() else {
                updates.forEach(::updatePeer)
                if (selected in updates) updatePage()
            }
            downloadNext()
        }
        updated?.let(::updatePeer)
        if (refreshPage) updatePage()
        if (delivery != null) drain()
    }
}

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

class SignalPeer internal constructor(val id: CoreChatId, val name: String, val changed: Boolean, val verified: Boolean)
class SignalPage internal constructor(val peer: String, val rows: List<SignalRow>, val older: Boolean)

private typealias Ack = ChatConnectionListener.ServerMessageAck

/** Operations are serialized on IO, including native callbacks. No polling, message bodies or keys in diagnostics. */
class SignalInbox internal constructor(private val db: SignalJournal, private val record: JSONObject) {
    val account = AccountId(SignalProvider.providerId, record.getString("localId"))
    private val keys = SignalSessions(db, record)
    private val crypto = SignalCrypto(db, keys)
    private val network = Network(Network.Environment.PRODUCTION, AGENT, emptyMap(), Network.BuildVariant.PRODUCTION)
    private val queue = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + queue)
    private var chat: AuthenticatedChatConnection? = null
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

    init { refresh() }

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
            catch (_: Rejected) { problem.value = "Signal rejected this request. Check the recipient and account." }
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

    fun setForeground(active: Boolean) {
        foreground = active
        task { if (active) connect() else disconnect() }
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
            scope.cancel()
            window.value = SignalPage("", emptyList(), false)
            directory.value = emptyList()
            db.close()
        }
    }

    private fun disconnect() {
        reconnect?.cancel()
        chat?.disconnect()
        chat = null
        SignalProvider.state(ProviderConnectionState.Disconnected)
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
                if (connection !== chat) return@task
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
                    if (cause is DeviceDeregisteredException) problem.value = "This Signal device was unlinked."
                    else retry()
                }
            }
        }
    }

    private fun connect() {
        if (chat != null || !foreground || closed) return
        SignalProvider.state(ProviderConnectionState.Connecting)
        try {
            val socket = network.connectAuthChat(keys.self + "." + keys.local.deviceId,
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
            if (e.cause is DeviceDeregisteredException) problem.value = "Signal revoked this link."
            else retry()
            return
        }
        drain()
    }

    fun reconnect() = task { disconnect(); connect() }

    private fun rememberPeer(peer: String, title: String? = null) {
        val key = "peer/" + token(peer)
        if (title != null || db[key] == null) db.put(key, JSONObject().put("peer", peer).put("name", title ?: "Signal · " + peer.take(8)))
    }

    private fun refresh() {
        directory.value = db.page("peer/", null, 1000).map { bytes ->
            val info = JSONObject(bytes.decodeToString())
            val peer = info.getString("peer")
            val pending = keys.pending(peer) != null
            SignalPeer(CoreChatId(account, peer), info.getString("name"), pending,
                !pending && db["verified/" + token(peer)] != null)
        }
        updatePage()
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

    fun open(peer: String) = task {
        require(peer.isEmpty() || directory.value.any { it.id.remoteId == peer })
        selected = peer
        typingPeer.value = null
        lastTyping = 0
        number.value = null
        updatePage()
    }

    fun older() = task { if (window.value.older) updatePage(append = true) }

    fun lookup(input: String) = task {
        problem.value = null
        val name = input.trim().removePrefix("@")
        val hash = try { Username(name).hash } catch (_: Exception) {
            problem.value = "Enter the exact Signal username, including its numeric suffix."
            return@task
        }
        val socket = network.connectUnauthChat(listener).get(25, TimeUnit.SECONDS)
        val aci = try {
            socket.start()
            UnauthUsernamesService(socket).lookUpUsernameHash(hash).get().value()
        } finally { socket.disconnect() }
        val peer = aci?.toServiceIdString()
        if (peer == null || peer == keys.self) {
            problem.value = if (peer == null) "No Signal account found for this username." else "Choose another Signal account."
            return@task
        }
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
            DeviceSpecifier.AllDevices).get().value()
        crypto.establish(peer, identity, bundles)
    }

    fun safety(peer: String) = task {
        if (keys.known(peer) == null) establish(peer)
        if (selected == peer) number.value = keys.safety(peer)
    }

    fun verify(peer: String, compared: String) = task {
        require(selected == peer)
        db.atomic {
            if (keys.pending(peer) != null) {
                for (id in db.keys("out/", limit = Int.MAX_VALUE)) {
                    val entry = db.json(id)!!
                    if (entry.getString("peer") == peer) {
                        db.advance(peer, entry.getLong("time"), SignalStatus.Failed)
                        db[id] = null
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

    internal suspend fun send(id: CoreChatId, text: String, reply: CoreMessageId?): CoreResult<CommandReceipt> = withContext(queue) {
        if (closed || id.accountId != account || directory.value.none { it.id == id } || (reply != null && reply.chatId != id))
            return@withContext CoreResult.Failure(ProviderError.InvalidIdentity)
        if (text.isBlank()) return@withContext CoreResult.Failure(ProviderError.EmptyText)
        if (text.encodeToByteArray().size > 2000) return@withContext CoreResult.Failure(ProviderError.TextTooLong)
        if (keys.pending(id.remoteId) != null) return@withContext CoreResult.Failure(ProviderError.PermissionDenied)
        val row = SignalRow(id.remoteId, clock(), true, text, reply?.remoteId)
        db.atomic {
            db.record(row)
            db.put("out/" + index(row.timestamp), JSONObject().put("time", row.timestamp).put("peer", row.peer))
        }
        updatePage()
        task { drain() }
        CoreResult.Success(CommandReceipt.Accepted)
    }

    private fun transmit(peer: String, at: Long, body: ByteArray, out: String? = null, ephemeral: Boolean = false) {
        val socket = chat ?: throw IOException()
        if (crypto.devices(peer).isEmpty()) establish(peer)
        repeat(2) { attempt ->
            val packets = crypto.packets(peer, body, out)
            val result = AuthMessagesService(socket).sendMessage(ServiceId.Aci.parseFromString(peer),
                at, packets, ephemeral, out != null).get()
            when (result) {
                is RequestResult.Success -> return
                is RequestResult.NonSuccess -> {
                    if (result.error !is MismatchedDeviceException || attempt != 0) throw Rejected()
                    // Signal explicitly rejected the entire batch. Refresh all device registrations.
                    establish(peer)
                    if (out != null) db.put(out, db.json(out)!!.apply { remove("packets") })
                }
                is RequestResult.RetryableNetworkError -> {
                    if (out != null) retry(maxOf(delayMs, result.retryAfter?.toMillis() ?: 0L))
                    throw IOException()
                }
                else -> throw IOException()
            }
        }
    }

    private fun drain() {
        if (chat == null || closed || !foreground || reconnect?.isActive == true) return
        val ids = db.keys("out/", limit = Int.MAX_VALUE).asReversed()
        for (id in ids) {
            if (!foreground || closed) break
            val pending = db.json(id) ?: continue
            val at = pending.getLong("time")
            val peer = pending.getString("peer")
            if (keys.pending(peer) != null) continue
            val row = db.row(peer, rowId(at, true)) ?: continue
            try {
                val reply = row.replyId?.let { db.row(peer, it) }
                transmit(peer, at, SignalWire.message(at, row.body, reply, keys.self), id)
                db.atomic { db.advance(peer, at, SignalStatus.Sent) }
                delayMs = 1000
            } catch (e: IdentityChanged) { changed(e) }
            catch (_: Rejected) {
                db.atomic { db.advance(peer, at, SignalStatus.Failed); db[id] = null }
                problem.value = "Signal rejected a message. Check the recipient or service limits."
            } catch (_: Exception) {
                if (reconnect?.isActive != true) retry()
                problem.value = "Waiting to retry the same encrypted message."
                break
            }
        }
        if (ids.isNotEmpty()) updatePage()
    }

    fun composing(peer: String, active: Boolean) = task {
        if (!foreground || ghost || !indicators.value || chat == null || selected != peer || keys.pending(peer) != null) return@task
        val at = System.currentTimeMillis()
        if (active && at - lastTyping < 10_000) return@task
        lastTyping = if (active) at else 0
        transmit(peer, at, SignalWire.typing(at, active), ephemeral = true)
    }

    fun visible(peer: String, ids: List<String>) = task {
        if (ghost || !foreground || !reads.value || chat == null || peer != selected || keys.pending(peer) != null) return@task
        val rows = ids.mapNotNull { db.row(peer, it) }.filter { !it.outgoing && !it.data.optBoolean("read") }
        if (rows.isEmpty()) return@task
        transmit(peer, clock(), SignalWire.receipt(true, rows.map { it.timestamp }))
        db.atomic { rows.forEach { it.data.put("read", true); db.record(it) } }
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
        var newPeer = false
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
                if (peer == keys.self) return@atomic
                content.blobs[5]?.let {
                    val receipt = Fields(it)
                    val state = when (receipt.numbers[1] ?: 0L) {
                        0L -> SignalStatus.Delivered
                        1L -> SignalStatus.Read
                        else -> return@atomic
                    }
                    receipt.repeated.forEach { at -> db.advance(peer, at, state) }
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
                val msg = Fields(content.blobs[1] ?: return@atomic)
                if (msg.numbers[7] != time || 15 in msg.blobs || 2 in msg.blobs || 21 in msg.blobs ||
                    (msg.numbers[5] ?: 0) != 0L || msg.numbers[14] == 1L || (msg.numbers[4] ?: 0) != 0L) return@atomic
                val body = msg.text(1)?.takeIf { it.isNotBlank() } ?: return@atomic
                if (db.row(peer, rowId(time, false)) != null) return@atomic
                val reply = msg.blobs[8]?.let {
                    val quote = Fields(it)
                    val author = quote.aci(8, 5)
                    quote.numbers[1]?.takeIf { author == peer || author == keys.self }?.let { at -> rowId(at, author == keys.self) }
                }
                db.record(SignalRow(peer, time, false, body, reply))
                newPeer = directory.value.none { it.id.remoteId == peer }
                rememberPeer(peer)
                refreshPage = selected == peer
                if (type == 6) delivery = peer
            }
        } catch (_: DuplicateMessageException) { ack.send(); return }
        catch (_: org.signal.libsignal.metadata.ProtocolDuplicateMessageException) { ack.send(); return }
        ack.send()
        if (newPeer) refresh() else if (refreshPage) updatePage()
        delivery?.let { peer ->
            if (keys.pending(peer) == null) transmit(peer, clock(), SignalWire.receipt(false, listOf(time)))
        }
    }
}

package com.vector.messenger.signal

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.IOException

interface SignalVault {
    fun journal(localId: String): SignalJournal? = null
    fun exists(): Boolean
    fun prepare()
    fun read(): ByteArray
    fun write(data: ByteArray)
    fun erase()
}

sealed interface LinkState {
    object Idle : LinkState
    object Opening : LinkState
    class Scan(val uri: String) : LinkState
    object Registering : LinkState
    object Checking : LinkState
    object Linked : LinkState
    object Cached : LinkState
    object Removing : LinkState
    object Expired : LinkState
    class Error(val message: String, val stored: Boolean) : LinkState
}

/** Process-scoped only after opt-in. The job ends after each foreground operation. */
class SignalLink internal constructor(
    private val vault: SignalVault,
    private val socket: ProvisionSocket,
    private val service: DeviceService,
    private val scope: CoroutineScope
) {
    constructor(vault: SignalVault) : this(vault, NativeProvisionSocket(), SignalService(),
        CoroutineScope(SupervisorJob() + Dispatchers.IO))

    private val current = MutableStateFlow<LinkState>(LinkState.Idle)
    val state = current.asStateFlow()
    private val active = MutableStateFlow<SignalInbox?>(null)
    val inbox = active.asStateFlow()
    val provider: com.vector.core.provider.MessagingProvider get() = SignalProvider
    private var operation: Job? = null

    @Synchronized private fun start(initial: LinkState, block: suspend () -> Unit) {
        if (operation?.isCompleted == false) return
        current.value = initial
        operation = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                errorState("Signal is unavailable on this device.")
            } catch (e: Exception) {
                val reason = when (e) {
                    is LinkFailure -> e.safeMessage
                    is IOException -> LinkFailure.Network.safeMessage
                    else -> "Unable to verify Signal data or access secure storage."
                }
                errorState(reason)
            }
        }
    }

    private suspend fun errorState(reason: String) {
        active.value?.close()
        active.value = null
        SignalProvider.verified(null)
        val warning = if (current.value == LinkState.Registering)
            " Linking may have reached Signal. Check Linked Devices on your phone before retrying." else ""
        current.value = LinkState.Error(reason + warning, runCatching { vault.exists() }.getOrDefault(true))
    }

    fun restore() = start(LinkState.Checking) {
        if (!vault.exists()) { current.value = LinkState.Idle; return@start }
        if (active.value?.cached == true) {
            active.value?.close()
            active.value = null
        }
        val record = load()
        try {
            verify(record)
        } catch (e: IOException) {
            if (e is javax.net.ssl.SSLException || active.value != null) throw e
            val journal = vault.journal(record.getString("localId")) ?: throw e
            try {
                if (journal["verifiedLink"] == null) throw e
                SignalProvider.verified(null)
                active.value = SignalInbox(journal, record, cached = true)
                current.value = LinkState.Cached
            } catch (failure: Exception) {
                journal.close()
                throw failure
            }
        }
    }

    fun connect() = start(LinkState.Opening) {
        check(!vault.exists())
        val plaintext = withTimeoutOrNull(90_000) {
            socket.receive { uri -> current.compareAndSet(LinkState.Opening, LinkState.Scan(uri)) }
        }
        if (plaintext == null) {
            current.value = LinkState.Expired
            return@start
        }
        // Cancellation is safe only until the single-use registration may reach Signal.
        val scan = current.value
        if (scan !is LinkState.Scan || !current.compareAndSet(scan, LinkState.Registering)) {
            plaintext.fill(0)
            return@start
        }
        val registration = DeviceRegistration(plaintext)
        vault.prepare()
        try {
            service.register(registration)
            val bytes = registration.record.toString().encodeToByteArray()
            try {
                vault.write(bytes)
            } catch (failure: Exception) {
                runCatching { service.unlink(registration.record) }
                throw failure
            } finally { bytes.fill(0) }
        } finally {
            if (!vault.exists()) vault.erase()
        }
        verify(load())
    }

    @Synchronized fun cancel() {
        val before = current.value
        if ((before == LinkState.Opening || before is LinkState.Scan) &&
            current.compareAndSet(before, LinkState.Idle)) {
            operation?.cancel()
        }
    }

    fun unlink(localOnly: Boolean = false) = start(LinkState.Removing) {
        active.value?.close()
        active.value = null
        if (!localOnly) service.unlink(load())
        SignalProvider.verified(null)
        vault.erase()
        current.value = LinkState.Idle
    }

    private fun load(): JSONObject {
        val data = vault.read()
        return try { JSONObject(data.decodeToString()) } finally { data.fill(0) }
    }

    private suspend fun verify(record: JSONObject) {
        current.value = LinkState.Checking
        service.verify(record)
        val id = record.getString("localId")
        val engine = active.value ?: vault.journal(id)?.let {
            try {
                if (it["verifiedLink"] == null) it["verifiedLink"] = byteArrayOf(1)
                SignalInbox(it, record)
            } catch (failure: Exception) { it.close(); throw failure }
        }
        SignalProvider.verified(id, engine)
        active.value = engine
        current.value = LinkState.Linked
    }
}

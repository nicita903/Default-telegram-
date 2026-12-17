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

enum class PhoneStep { Number, Busy, Captcha, Code, Confirm, Pin, Registering, Blocked }

sealed interface LinkState {
    class Phone(val step: PhoneStep, val error: String? = null, val smsMs: Long? = null,
                val callMs: Long? = null, val verifyMs: Long? = null, val suffix: String = "") : LinkState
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
    private var phone: VerificationSession? = null
    @Volatile var primary = false
        private set

    @Synchronized fun enterPhone() {
        if (current.value == LinkState.Idle || current.value == LinkState.Expired)
            current.value = LinkState.Phone(PhoneStep.Number)
    }

    @Synchronized fun cancelPhone() {
        val step = (current.value as? LinkState.Phone)?.step ?: return
        if (step == PhoneStep.Registering) return
        current.value = LinkState.Idle
        phone = null
        operation?.cancel()
    }

    @Synchronized private fun phoneTask(step: PhoneStep, action: (VerificationSession) -> Unit) {
        if ((current.value as? LinkState.Phone)?.step != step) return
        val session = phone ?: return
        start(LinkState.Phone(PhoneStep.Busy)) {
            var reason: String? = null
            try {
                check(!vault.exists())
                action(session)
            } catch (e: Exception) {
                reason = when (e) {
                    is PrimaryFailure -> e.description()
                    is LinkFailure -> e.safeMessage
                    is IOException -> LinkFailure.Network.safeMessage
                    else -> "Signal could not process this verification request."
                }
                if (e is PrimaryFailure && e.status == 404) {
                    currentCoroutineContext().ensureActive()
                    current.value = LinkState.Phone(PhoneStep.Number, reason)
                    return@start
                }
            }
            currentCoroutineContext().ensureActive()
            synchronized(this@SignalLink) {
                if (session === phone) current.value = session.screen(reason)
            }
        }
    }

    @Synchronized fun startPhone(input: String, region: String, contacts: Boolean) {
        if ((current.value as? LinkState.Phone)?.step != PhoneStep.Number) return
        val number = SignalNumbers.parse(input, region)
        if (number == null) {
            current.value = LinkState.Phone(PhoneStep.Number, "Check the country and phone number.")
            return
        }
        phone = VerificationSession(number, region, contacts)
        phoneTask(PhoneStep.Number) { it.create() }
    }

    fun captcha(token: String) = phoneTask(PhoneStep.Captcha) { it.captcha(token) }
    fun sendCode(voice: Boolean) = phoneTask(PhoneStep.Code) { it.request(voice) }
    fun checkCode(code: String) = phoneTask(PhoneStep.Code) {
        it.submit(code)
        if (!it.verified) throw LinkFailure("Signal did not verify that code. Check it and try again.")
    }

    @Synchronized fun registerPrimary(pin: String? = null) {
        val session = phone ?: return
        val expected = if (pin == null) PhoneStep.Confirm else PhoneStep.Pin
        if ((current.value as? LinkState.Phone)?.step != expected || !session.verified) return
        start(LinkState.Phone(PhoneStep.Registering)) {
            check(!vault.exists())
            vault.prepare()
            try {
                val record = try {
                    session.register(pin)
                } catch (e: PrimaryFailure) {
                    val credentials = e.detail?.optJSONObject("svr2Credentials")
                    if (e.status == 423 && credentials != null && pin == null) {
                        session.lock = credentials
                        current.value = session.screen()
                    } else {
                        phone = null
                        current.value = LinkState.Phone(PhoneStep.Blocked, e.description())
                    }
                    return@start
                } catch (e: LinkFailure) {
                    current.value = session.screen(e.safeMessage)
                    return@start
                } catch (_: Exception) {
                    phone = null
                    current.value = LinkState.Phone(PhoneStep.Blocked,
                        "Could not confirm registration. Check your primary device before starting again. A PIN attempt may have been used.")
                    return@start
                }
                primary = true
                phone = null
                val bytes = record.toString().encodeToByteArray()
                try { vault.write(bytes) } catch (_: Exception) {
                    throw LinkFailure("Signal registered this device, but saving its keys failed. Register again to recover access.")
                } finally { bytes.fill(0) }
                verify(load())
            } finally { if (!vault.exists()) vault.erase() }
        }
    }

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
        val record = load()
        try {
            verify(record)
        } catch (e: IOException) {
            if (e is javax.net.ssl.SSLException) throw e
            if (active.value?.cached == true) {
                current.value = LinkState.Cached
                return@start
            }
            if (active.value != null) throw e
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

    fun connect() = beginLink(false)
    fun connectWithHistory() = beginLink(true)

    private fun beginLink(history: Boolean) = start(LinkState.Opening) {
        check(!vault.exists())
        val plaintext = withTimeoutOrNull(90_000) {
            socket.receive { uri ->
                val code = if (history) "$uri,backup5" else uri
                current.compareAndSet(LinkState.Opening, LinkState.Scan(code))
            }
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
        val registration = DeviceRegistration(plaintext, history)
        try {
            vault.prepare()
            service.register(registration)
            val bytes = registration.record.toString().encodeToByteArray()
            try {
                vault.write(bytes)
            } catch (failure: Exception) {
                runCatching { service.unlink(registration.record) }
                throw failure
            } finally { bytes.fill(0) }
            verify(load(), registration.historyKey)
        } finally {
            registration.historyKey?.fill(0)
            if (!vault.exists()) vault.erase()
        }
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
        if (!localOnly) {
            val record = load()
            check(record.getInt("deviceId") != 1)
            service.unlink(record)
        }
        SignalProvider.verified(null)
        vault.erase()
        primary = false
        current.value = LinkState.Idle
    }

    private fun load(): JSONObject {
        val data = vault.read()
        return try { JSONObject(data.decodeToString()) } finally { data.fill(0) }
    }

    private suspend fun verify(record: JSONObject, historyKey: ByteArray? = null) {
        current.value = LinkState.Checking
        primary = record.getInt("deviceId") == 1
        service.verify(record)
        if (active.value?.cached == true) {
            active.value?.close()
            active.value = null
        }
        val id = record.getString("localId")
        val engine = active.value ?: vault.journal(id)?.let {
            try {
                if (it["verifiedLink"] == null) it["verifiedLink"] = byteArrayOf(1)
                if (historyKey != null) it["history/result"] = "History transfer interrupted. Relink to retry.".encodeToByteArray()
                SignalInbox(it, record, transferKey = historyKey?.copyOf())
            } catch (failure: Exception) { it.close(); throw failure }
        }
        SignalProvider.verified(id, engine)
        active.value = engine
        current.value = LinkState.Linked
    }
}

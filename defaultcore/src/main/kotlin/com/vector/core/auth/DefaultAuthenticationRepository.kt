package com.vector.core.auth

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DefaultAuthenticationRepository(
    private val client: TelegramAuthClient,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) : AuthenticationRepository {
    private val mutableState = MutableStateFlow(AuthState())
    override val state = mutableState.asStateFlow()
    private val observing = AtomicBoolean(false)
    private val starting = AtomicBoolean(false)
    private val requests = Mutex()
    private val stateGuard = Mutex()
    private val revision = MutableStateFlow(0L)
    private var resendDeadline = 0L
    private var resendTimer: Job? = null

    override fun start() {
        if (observing.compareAndSet(false, true)) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                client.steps.collect { step ->
                    stateGuard.withLock {
                        resendTimer?.cancel()
                        val seconds = (step as? AuthStep.Code)?.resendAfterSeconds?.coerceAtLeast(0) ?: 0
                        resendDeadline = nowMillis() + seconds * 1000L
                        val next = revision.value + 1
                        mutableState.value = AuthState(step, busy = mutableState.value.busy, resendSeconds = seconds, stepRevision = next)
                        revision.value = next
                        if (seconds > 0) resendTimer = scope.launch { countdown(next) }
                    }
                }
            }
        }
        if (!starting.compareAndSet(false, true)) return
        scope.launch {
            stateGuard.withLock { mutableState.update { if (it.step == AuthStep.Closed) AuthState() else it } }
            val beforeStart = revision.value
            try { client.start() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { stateGuard.withLock { if (revision.value == beforeStart) mutableState.value = AuthState(AuthStep.SetupRequired("Telegram initialization failed. Check the local configuration and native build.")) } }
            finally { starting.set(false) }
        }
    }

    override suspend fun submit(action: AuthAction) {
        if (!requests.tryLock()) return // Drop duplicate submissions rather than queueing secrets.
        try {
            val prepared = if (action is AuthAction.Phone) AuthAction.Phone(normalizePhoneNumber(action.value)) else action
            val requestRevision = stateGuard.withLock {
                val current = mutableState.value
                if (current.busy || !current.step.accepts(prepared)) return@withLock null
                if (prepared == AuthAction.Resend && current.step is AuthStep.Code && remainingSeconds() > 0) return@withLock null
                if (!valid(prepared)) {
                    mutableState.value = current.copy(error = (if (prepared is AuthAction.Phone) AuthFailure.InvalidPhone else AuthFailure.InvalidInput).description)
                    return@withLock null
                }
                mutableState.value = current.copy(busy = true, error = null)
                revision.value
            } ?: return
            val failure = try {
                val result = client.execute(prepared)
                // Ok acknowledges the RPC, not code delivery or a new authorization step.
                // Keep duplicate submissions blocked while awaiting the authoritative update.
                if (result == null && revision.value == requestRevision) {
                    if (withTimeoutOrNull(15_000) { revision.first { it != requestRevision } } == null) AuthFailure.AwaitingState else null
                } else result
            }
            catch (cancelled: CancellationException) {
                withContext(NonCancellable) { stateGuard.withLock { mutableState.update { it.copy(busy = false) } } }
                throw cancelled
            }
            catch (_: Exception) { AuthFailure.Unavailable }
            // A late error from an earlier auth step must never overwrite a newer state (especially Ready).
            stateGuard.withLock { mutableState.update { if (revision.value == requestRevision) it.copy(busy = false, error = failure?.description) else it.copy(busy = false) } }
        } finally { requests.unlock() }
    }

    private fun remainingSeconds(): Int = ((resendDeadline - nowMillis()).coerceAtLeast(0) + 999).div(1000).toInt()
    private suspend fun countdown(expectedRevision: Long) {
        while (true) {
            delay(1000)
            val done = stateGuard.withLock {
                if (revision.value != expectedRevision) return@withLock true
                val seconds = remainingSeconds()
                mutableState.update { it.copy(resendSeconds = seconds) }
                seconds == 0
            }
            if (done) return
        }
    }

    private fun valid(action: AuthAction): Boolean = when (action) {
        is AuthAction.Phone -> action.value.matches(Regex("\\+[0-9]{5,15}"))
        is AuthAction.Code -> action.value.isNotBlank() && action.value.length <= 128
        is AuthAction.Password -> action.value.isNotEmpty() && action.value.length <= 1024
        is AuthAction.Email -> action.value.contains('@') && action.value.length <= 254
        is AuthAction.EmailCode -> action.value.isNotBlank() && action.value.length <= 128
        else -> true
    }
}

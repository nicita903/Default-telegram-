package com.vector.core

import com.vector.core.auth.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthenticationRepositoryTest {
    private class FakeClient : TelegramAuthClient {
        val updates = Channel<AuthStep>(Channel.UNLIMITED)
        override val steps = updates.receiveAsFlow()
        val actions = mutableListOf<AuthAction>()
        var restored: AuthStep = AuthStep.Phone
        var failure: AuthFailure? = null
        var gate: CompletableDeferred<Unit>? = null
        var starts = 0
        var startGate: CompletableDeferred<Unit>? = null
        var startFailure = false
        override suspend fun start() { starts++; updates.send(restored); startGate?.await(); if (startFailure) error("synthetic startup failure") }
        override suspend fun execute(action: AuthAction): AuthFailure? { actions += action; gate?.await(); return failure }
    }
    @Test fun phoneCodePasswordReadyAndLogoutTransitionsAreUpdateDriven() = runTest {
        val client = FakeClient()
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        assertEquals(AuthStep.Phone, repository.state.value.step)
        repository.submit(AuthAction.Phone("+12025550123"))
        assertEquals(AuthStep.Phone, repository.state.value.step) // An Ok response is not authentication.
        client.updates.send(AuthStep.Code("Check Telegram", false)); runCurrent()
        repository.submit(AuthAction.Code("00000"))
        client.updates.send(AuthStep.Password("sample hint")); runCurrent()
        repository.submit(AuthAction.Password("fake test password"))
        client.updates.send(AuthStep.Ready); runCurrent()
        assertEquals(AuthStep.Ready, repository.state.value.step)
        repository.submit(AuthAction.Logout)
        client.updates.send(AuthStep.LoggingOut); client.updates.send(AuthStep.Closed); runCurrent()
        assertEquals(AuthStep.Closed, repository.state.value.step)
        repository.start(); runCurrent()
        assertEquals(AuthStep.Phone, repository.state.value.step)
        assertEquals(2, client.starts)
    }
    @Test fun existingSessionCanRestoreDirectlyToReadyWithoutInput() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Ready }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        assertEquals(AuthStep.Ready, repository.state.value.step)
        assertTrue(client.actions.isEmpty())
    }
    @Test fun qrAndEmailStatesRemainReactive() = runTest {
        val client = FakeClient()
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        repository.submit(AuthAction.Qr)
        client.updates.send(AuthStep.Qr("tg://login?token=fake-one")); runCurrent()
        client.updates.send(AuthStep.Qr("tg://login?token=fake-two")); runCurrent()
        assertTrue(repository.state.value.step is AuthStep.Qr)
        client.updates.send(AuthStep.Email); runCurrent()
        repository.submit(AuthAction.Email("test@example.invalid"))
        client.updates.send(AuthStep.EmailCode("t***@example.invalid")); runCurrent()
        repository.submit(AuthAction.EmailCode("00000"))
        assertEquals(3, client.actions.size)
    }
    @Test fun invalidInputAndWrongStepNeverReachTheTransport() = runTest {
        val client = FakeClient()
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        repository.submit(AuthAction.Phone("123"))
        repository.submit(AuthAction.Password("fake"))
        repository.submit(AuthAction.Logout)
        assertTrue(client.actions.isEmpty())
        assertEquals(AuthFailure.InvalidPhone.description, repository.state.value.error)
    }
    @Test fun errorsKeepTheCurrentStepAndNeverImplySuccess() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Code("Check Telegram", true); failure = AuthFailure.InvalidCode }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        repository.submit(AuthAction.Code("00000"))
        assertTrue(repository.state.value.step is AuthStep.Code)
        assertFalse(repository.state.value.busy)
        assertEquals(AuthFailure.InvalidCode.description, repository.state.value.error)
    }
    @Test fun lateErrorCannotOverwriteAReadyUpdate() = runTest {
        val client = FakeClient().apply { gate = CompletableDeferred(); failure = AuthFailure.Network }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        val request = launch { repository.submit(AuthAction.Phone("+12025550123")) }
        runCurrent(); assertTrue(repository.state.value.busy)
        client.updates.send(AuthStep.Ready); runCurrent()
        client.gate!!.complete(Unit); request.join()
        assertEquals(AuthStep.Ready, repository.state.value.step)
        assertNull(repository.state.value.error)
    }
    @Test fun secretsAndQrTokensAreRedactedFromDiagnosticStrings() {
        assertFalse(AuthAction.Password("fake-secret").toString().contains("fake-secret"))
        assertFalse(AuthAction.Code("fake-code").toString().contains("fake-code"))
        assertFalse(AuthStep.Qr("tg://login?token=fake-token").toString().contains("fake-token"))
    }

    @Test fun formattedInternationalNumbersAreNormalizedBeforeSending() = runTest {
        val client = FakeClient().apply { failure = AuthFailure.Network }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        repository.submit(AuthAction.Phone(" +1 (202)\u00a0555-0123 "))
        assertEquals("+12025550123", (client.actions.single() as AuthAction.Phone).value)
        assertEquals("+442012345678", normalizePhoneNumber("0044 (20) 1234-5678"))
        repository.submit(AuthAction.Phone("+1202hello5550123"))
        assertEquals(1, client.actions.size)
        assertFalse(repository.state.value.busy)
    }

    @Test fun noPhoneRequestBeforeInitializationOrDuringAnotherRequest() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Starting; gate = CompletableDeferred() }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        repository.submit(AuthAction.Phone("+12025550123")); assertTrue(client.actions.isEmpty())
        client.updates.send(AuthStep.Phone); runCurrent()
        val first = launch { repository.submit(AuthAction.Phone("+12025550123")) }; runCurrent()
        repository.submit(AuthAction.Phone("+12025550123")); assertEquals(1, client.actions.size)
        client.updates.send(AuthStep.Code("Telegram message", false)); runCurrent()
        client.gate!!.complete(Unit); first.join()
        assertTrue(repository.state.value.step is AuthStep.Code); assertFalse(repository.state.value.busy)
    }

    @Test fun acceptedRequestWaitsForUpdateAndTimesOutWithoutAutomaticResubmission() = runTest {
        val client = FakeClient()
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        val first = launch { repository.submit(AuthAction.Phone("+12025550123")) }; runCurrent()
        assertTrue(repository.state.value.busy); assertEquals(AuthStep.Phone, repository.state.value.step)
        repository.submit(AuthAction.Phone("+12025550123")); assertEquals(1, client.actions.size)
        advanceTimeBy(15_000); runCurrent(); first.join()
        assertFalse(repository.state.value.busy)
        assertEquals(AuthFailure.AwaitingState.description, repository.state.value.error)
        assertEquals(1, client.actions.size)
        client.updates.send(AuthStep.Code("Telegram message", false)); runCurrent()
        assertNull(repository.state.value.error)
    }

    @Test fun codeUpdateBeforeRpcCompletionIsRetainedAndLateFailureIgnored() = runTest {
        val client = FakeClient().apply { gate = CompletableDeferred(); failure = AuthFailure.InvalidPhone }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        val first = launch { repository.submit(AuthAction.Phone("+12025550123")) }; runCurrent()
        client.updates.send(AuthStep.Code("SMS", true)); runCurrent()
        assertTrue(repository.state.value.busy) // The next form must not offer a request that would be dropped.
        client.gate!!.complete(Unit); first.join()
        assertEquals(AuthStep.Code("SMS", true), repository.state.value.step)
        assertNull(repository.state.value.error)
        assertFalse(repository.state.value.busy)
    }

    @Test fun rejectedRequestsKeepTheirStepAndClearLoadingForSafeRetry() = runTest {
        val client = FakeClient()
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        for (failure in listOf(AuthFailure.InvalidPhone, AuthFailure.BannedPhone, AuthFailure.InvalidConfiguration,
            AuthFailure.Network, AuthFailure.RateLimited, AuthFailure.UnsupportedMethod, AuthFailure.AdditionalVerification)) {
            client.failure = failure
            repository.submit(AuthAction.Phone("+12025550123"))
            assertEquals(AuthStep.Phone, repository.state.value.step); assertFalse(repository.state.value.busy)
            assertEquals(failure.description, repository.state.value.error)
        }
    }

    @Test fun resendUsesMonotonicDeadlineAndDoesNotRunBeforeTimeout() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Code("SMS", true, 3, "phone call"); failure = AuthFailure.Network }
        val repository = DefaultAuthenticationRepository(client, backgroundScope) { testScheduler.currentTime }
        repository.start(); runCurrent()
        assertEquals(3, repository.state.value.resendSeconds)
        repository.submit(AuthAction.Resend); assertTrue(client.actions.isEmpty())
        advanceTimeBy(2000); runCurrent(); assertEquals(1, repository.state.value.resendSeconds)
        repository.submit(AuthAction.Resend); assertTrue(client.actions.isEmpty())
        advanceTimeBy(1000); runCurrent(); assertEquals(0, repository.state.value.resendSeconds)
        repository.submit(AuthAction.Resend); assertEquals(listOf(AuthAction.Resend), client.actions)
        client.updates.send(AuthStep.Code("SMS", false)); runCurrent()
        repository.submit(AuthAction.Resend); assertEquals(1, client.actions.size)
    }

    @Test fun repeatedCodeSnapshotStillCompletesResendAndRestartsItsDeadline() = runTest {
        val step = AuthStep.Code("SMS", true)
        val client = FakeClient().apply { restored = step }
        val repository = DefaultAuthenticationRepository(client, backgroundScope) { testScheduler.currentTime }
        repository.start(); runCurrent()
        val previous = repository.state.value.stepRevision
        val resend = launch { repository.submit(AuthAction.Resend) }; runCurrent()
        assertTrue(repository.state.value.busy)
        client.updates.send(step); runCurrent(); resend.join()
        assertFalse(repository.state.value.busy); assertTrue(repository.state.value.stepRevision > previous)
    }

    @Test fun cancellingRequestUnlocksAndStopsLoadingWithoutChangingStep() = runTest {
        val client = FakeClient().apply { gate = CompletableDeferred() }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        val first = launch { repository.submit(AuthAction.Phone("+12025550123")) }; runCurrent()
        first.cancelAndJoin()
        assertFalse(repository.state.value.busy)
        client.gate = null; client.failure = AuthFailure.Network
        repository.submit(AuthAction.Phone("+12025550123")); assertEquals(2, client.actions.size)
    }

    @Test fun lateInitializationFailureCannotReplaceRestoredSession() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Starting; startGate = CompletableDeferred(); startFailure = true }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); repository.start(); runCurrent(); assertEquals(1, client.starts)
        client.updates.send(AuthStep.Ready); runCurrent()
        client.startGate!!.complete(Unit); runCurrent()
        assertEquals(AuthStep.Ready, repository.state.value.step); assertNull(repository.state.value.error)
    }

    @Test fun changingNumberUsesSupportedIncompleteLoginStepsWithoutResettingSession() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Code("Telegram", false); failure = AuthFailure.InvalidPhone }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        repository.submit(AuthAction.Phone("+12025550123")); assertEquals(1, client.actions.size)
        client.updates.send(AuthStep.Ready); runCurrent()
        repository.submit(AuthAction.Phone("+12025550123")); assertEquals(1, client.actions.size)
    }

    @Test fun cancellationAfterAnUpdateCannotLeaveTheNextStepBusy() = runTest {
        val client = FakeClient().apply { gate = CompletableDeferred() }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        val request = launch { repository.submit(AuthAction.Phone("+12025550123")) }; runCurrent()
        client.updates.send(AuthStep.Code("Telegram", false)); runCurrent()
        assertTrue(repository.state.value.busy)
        request.cancelAndJoin()
        assertFalse(repository.state.value.busy); assertTrue(repository.state.value.step is AuthStep.Code)
    }

    @Test fun qrRecoveryFromWaitCodeRequiresNativeConfirmationAndRefreshesThroughUpdates() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Code("Telegram message", false) }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent()
        val qr = launch { repository.submit(AuthAction.Qr) }; runCurrent()
        assertTrue(repository.state.value.step is AuthStep.Code); assertTrue(repository.state.value.busy)
        repository.submit(AuthAction.Qr); assertEquals(listOf(AuthAction.Qr), client.actions)
        client.updates.send(AuthStep.Qr("tg://login?token=synthetic-first")); runCurrent(); qr.join()
        assertFalse(repository.state.value.busy)
        client.updates.send(AuthStep.Qr("tg://login?token=synthetic-refreshed")); runCurrent()
        assertEquals("tg://login?token=synthetic-refreshed", (repository.state.value.step as AuthStep.Qr).link)
        repository.submit(AuthAction.Qr); repository.submit(AuthAction.Phone("+12025550123"))
        assertEquals(1, client.actions.size) // Neither operation is allowed during QR confirmation in this TDLib pin.
        client.updates.send(AuthStep.Ready); runCurrent(); assertEquals(AuthStep.Ready, repository.state.value.step)
    }

    @Test fun qrRateLimitKeepsVerificationScreenAndDoesNotRetryOrFabricateLink() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Code("SMS", false); failure = AuthFailure.RateLimited }
        val repository = DefaultAuthenticationRepository(client, backgroundScope)
        repository.start(); runCurrent(); repository.submit(AuthAction.Qr)
        assertTrue(repository.state.value.step is AuthStep.Code); assertFalse(repository.state.value.busy)
        assertEquals(AuthFailure.RateLimited.description, repository.state.value.error)
        advanceTimeBy(60_000); runCurrent(); assertEquals(listOf(AuthAction.Qr), client.actions)
    }

    @Test fun serverResendTimeoutIsNeverShortenedToOneDay() = runTest {
        val client = FakeClient().apply { restored = AuthStep.Code("SMS", true, 100_000) }
        val repository = DefaultAuthenticationRepository(client, backgroundScope) { testScheduler.currentTime }
        repository.start(); runCurrent(); assertEquals(100_000, repository.state.value.resendSeconds)
        advanceTimeBy(1000); runCurrent(); assertEquals(99_999, repository.state.value.resendSeconds)
        repository.submit(AuthAction.Resend); assertTrue(client.actions.isEmpty())
    }
}

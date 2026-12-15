package com.vector.core

import com.vector.core.auth.*
import com.vector.core.demo.DemoGhostRepository
import com.vector.core.ghost.*
import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreUserId
import com.vector.core.identity.ProviderId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SelectiveGhostTest {
    @Test fun confirmedContactExceptionCannotEnableTheAccountWideOptionWhileGlobalHideIsActive() = runTest {
        val auth = Auth(); val client = Client(allow)
        client.planner = { _, request ->
            listOf(PrivacyRule.AllowUsers(request.allowedUsers),
                PrivacyRule.Other("""{"@type":"userPrivacySettingRuleRestrictAll"}""", predicate = PrivacyPredicate.DenyAll))
        }
        val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent()
        repo.onlinePolicy(GhostPolicyScope.Global, true); runCurrent()
        repo.onlineContact(10, false); runCurrent()
        repo.applyPrivacy(); runCurrent()
        assertTrue(repo.state.value.confirmed)
        assertEquals(VisibilityDecision.Allowed, visibilityDecision(client.rules(), 10))
        assertEquals(VisibilityDecision.Restricted, visibilityDecision(client.rules(), 11))
        val writes = client.setCalls
        repeat(4) { assertFalse(client.onlinePolicy(AccountId(client.providerId, "1"))) }
        assertEquals(writes, client.setCalls)
    }
    @Test fun conversationSwitchAndReadModeStayWithOneAccountAndPeer() = runTest {
        val auth = Auth(); val store = Store(); val client = Client(allow)
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        repo.globalEnabled(false); runCurrent()
        val account = AccountId(client.providerId, "1")
        val peer = CoreUserId(account, "10")
        val other = CoreUserId(account, "11")
        repo.editConversation(peer, ConversationGhostEdit.Enabled(true)); runCurrent()
        assertEquals(false, repo.state.value.globalEnabled)
        assertFalse(client.actionPolicy(10, GhostActivity.Typing))
        assertTrue(client.actionPolicy(11, GhostActivity.Typing))
        repo.editConversation(peer, ConversationGhostEdit.Hide(PrivacyCapability.Recording, false)); runCurrent()
        assertTrue(client.actionPolicy(10, GhostActivity.RecordingVoice))
        repo.editConversation(peer, ConversationGhostEdit.ReadMode(GhostReadMode.Manually)); runCurrent()
        assertEquals(GhostReadMode.AfterSending, repo.state.value.readMode)
        val restored = GhostPolicies(store)
        restored.prepare(account)
        assertFalse(restored.allowsReadReporting(account, peer, ReadReportOrigin.Automatic, client.privacyCapabilities))
        assertFalse(restored.allowsReadReporting(account, peer, ReadReportOrigin.AfterSending, client.privacyCapabilities))
        assertTrue(restored.allowsReadReporting(account, other, ReadReportOrigin.Automatic, client.privacyCapabilities))
        repo.globalEnabled(true); runCurrent()
        repo.editConversation(peer, ConversationGhostEdit.Enabled(false)); runCurrent()
        assertTrue(client.actionPolicy(10, GhostActivity.Typing))
        assertFalse(client.actionPolicy(11, GhostActivity.Typing))
        assertEquals(true, repo.state.value.globalEnabled)
        auth.ready(false); runCurrent(); client.account = 2L; auth.ready(true); runCurrent()
        repo.editConversation(peer, ConversationGhostEdit.Enabled(false)); runCurrent()
        assertTrue(repo.state.value.contactPolicies.isEmpty())
        assertFalse(client.actionPolicy(10, GhostActivity.Typing))
    }

    @Test fun conversationPresenceExceptionsNeverChangeTheOtherPeer() = runTest {
        val policies = GhostPolicies(Store())
        val account = AccountId(ProviderId("fixture"), "1")
        val supported = setOf(PrivacyCapability.LastSeenAndOnline)
        policies.prepare(account)
        policies.setMaster(false)
        policies.setContact(CoreUserId(account, "10"), GhostPolicy(contactEnabled = true, online = true))
        policies.setContact(CoreUserId(account, "11"), GhostPolicy(online = true))
        val request = policies.onlineRequest(account, emptySet(), supported)
        assertFalse(request.restrictAll)
        assertEquals(setOf(10L), request.restrictedUsers)
        assertTrue(request.allowedUsers.isEmpty())
    }

    @Test fun globalMasterAppliesWithoutContactsAndSurvivesAccountSwitchAndRestart() = runTest {
        val auth = Auth(); val store = Store(); val client = Client(allow)
        val first = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); first.globalEnabled(true); runCurrent()
        assertTrue(first.state.value.saved.contacts.isEmpty())
        assertFalse(client.actionPolicy(10, GhostActivity.Uploading))
        assertFalse(client.actionPolicy(0, GhostActivity.UploadingRecording))
        auth.ready(false); runCurrent(); client.account = 2; auth.ready(true); runCurrent()
        assertFalse(client.actionPolicy(11, GhostActivity.Typing))
        first.select(11); runCurrent()
        first.localPolicy(GhostPolicyScope.Global, PrivacyCapability.UploadActivity, false); runCurrent()
        assertTrue(client.actionPolicy(11, GhostActivity.UploadingRecording))
        assertFalse(client.actionPolicy(11, GhostActivity.RecordingVoice))
        first.globalEnabled(false); runCurrent()
        assertTrue(client.actionPolicy(11, GhostActivity.Uploading))
        val restarted = GhostPolicies(store)
        val account = AccountId(client.providerId, "2")
        restarted.prepare(account)
        assertTrue(restarted.allows(account, null, GhostActivity.Uploading, client.privacyCapabilities))
    }

    @Test fun reconnectRestoresLocalPolicyAndRetriesRulesWithoutPublishingActivity() = runTest {
        val auth = Auth(); val store = Store(); val client = Client(allow)
        GhostPolicies(store).setMaster(true)
        store.fail = true
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        assertFalse(repo.state.value.initialized)
        assertFalse(client.actionPolicy(10, GhostActivity.Typing))
        store.fail = false; client.failRules = true
        client.reconnects.emit(Unit); runCurrent()
        assertEquals(true, repo.state.value.globalEnabled)
        assertFalse(client.actionPolicy(10, GhostActivity.Typing))
        assertFalse(repo.state.value.confirmed)
        client.failRules = false
        client.reconnects.emit(Unit); runCurrent()
        assertTrue(repo.state.value.confirmed)
        assertEquals(0, client.setCalls)
        repo.globalEnabled(false); runCurrent()
        assertTrue(PrivacyCapability.Typing in repo.state.value.configuredSuppression)
        assertTrue(client.actionPolicy(10, GhostActivity.Typing))
    }

    @Test fun readModesNeverAllowViewportReportingAndKeepExplicitReadAvailable() = runTest {
        val store = Store(); val policies = GhostPolicies(store)
        val account = AccountId(ProviderId("fixture"), "1")
        val supported = setOf(PrivacyCapability.ReadReporting)
        policies.prepare(account); policies.setMaster(true)
        fun allows(origin: ReadReportOrigin) = policies.allowsReadReporting(account, null, origin, supported)
        assertTrue(allows(ReadReportOrigin.AfterSending)); assertFalse(allows(ReadReportOrigin.AfterTyping))
        for (mode in GhostReadMode.entries) {
            policies.setReadMode(mode)
            assertFalse(allows(ReadReportOrigin.Automatic)); assertTrue(allows(ReadReportOrigin.Explicit))
            assertEquals(mode != GhostReadMode.Manually, allows(ReadReportOrigin.AfterSending))
            assertEquals(mode == GhostReadMode.AfterTyping, allows(ReadReportOrigin.AfterTyping))
        }
        policies.setMaster(false)
        assertTrue(allows(ReadReportOrigin.Automatic)); assertFalse(allows(ReadReportOrigin.AfterSending))
    }
    @Test fun batchSelectionAndInheritRespectScopedDefaultsWithoutChangingServerRules() = runTest {
        val auth = Auth()
        val client = Client(allow)
        val store = Store()
        val repository = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        repository.selectContacts(setOf(10, 11, 999)); runCurrent()
        repository.enabled(true); runCurrent()
        assertEquals(setOf(10L, 11L), repository.state.value.saved.contacts.keys)
        val typing = PrivacyCapability.Typing
        val scope = GhostPolicyScope.Provider(client.providerId)
        repository.localPolicy(scope, typing, true); runCurrent()
        repository.contactPolicy(10, typing, false); runCurrent()
        assertTrue(client.actionPolicy(10, GhostActivity.Typing))
        assertFalse(client.actionPolicy(11, GhostActivity.Typing))
        repository.contactPolicy(10, typing, null); runCurrent()
        assertFalse(client.actionPolicy(10, GhostActivity.Typing))
        repository.localPolicy(scope, typing, null); runCurrent()
        assertTrue(client.actionPolicy(10, GhostActivity.Typing))
        assertFalse(client.actionPolicy(11, GhostActivity.Typing))
        assertTrue(typing in store.saved.getValue(1).contacts.getValue(10).inheritedActivity)
        assertEquals(0, client.setCalls)
    }

    @Test fun inheritClearsAnExistingScopedContactOverrideAndTheLegacyFallback() = runTest {
        val auth = Auth()
        val client = Client(allow)
        val store = Store()
        val policies = GhostPolicies(store)
        val repository = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope, policies)
        auth.ready(true); runCurrent()
        repository.select(10); runCurrent()
        repository.enabled(true); runCurrent()
        val account = AccountId(client.providerId, "1")
        val contact = CoreUserId(account, "10")
        policies.setContact(contact, GhostPolicy(typing = false, recording = true)); runCurrent()
        repository.contactPolicy(10, PrivacyCapability.Typing, null); runCurrent()
        assertTrue(client.actionPolicy(10, GhostActivity.Typing))
        assertFalse(client.actionPolicy(10, GhostActivity.RecordingVoice))
        assertEquals(GhostPolicy(recording = true), repository.state.value.contactPolicies[10L])
    }

    private val allow = listOf(PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleAllowAll\"}", predicate = PrivacyPredicate.AllowAll))

    @Test fun outgoingDecisionsUseMemoryAndIdenticalEditsSkipStorageWrites() = runTest {
        val auth = Auth(); val client = Client(allow); val store = Store()
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        repo.localPolicy(GhostPolicyScope.Global, PrivacyCapability.Typing, true); runCurrent()
        val reads = store.scopeReads
        val writes = store.scopeWrites
        val account = AccountId(client.providerId, "1")
        repeat(1_000) {
            assertFalse(client.actionPolicy(10, GhostActivity.Typing))
            assertTrue(client.readPolicy(account, 10))
        }
        repo.localPolicy(GhostPolicyScope.Global, PrivacyCapability.Typing, true); runCurrent()
        assertEquals(reads, store.scopeReads)
        assertEquals(writes, store.scopeWrites)
    }

    @Test fun changingOnlineExceptionsAndRefreshingDoNotRepeatSuccessfulOfflineHint() = runTest {
        val auth = Auth(); val client = Client(allow); val store = Store()
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        repo.select(10); runCurrent()
        repo.onlinePolicy(GhostPolicyScope.Global, true); runCurrent()
        repo.onlineContact(10, true); runCurrent()
        repo.refresh(); runCurrent()
        assertEquals(1, client.quietCalls)
        auth.ready(false); runCurrent(); auth.ready(true); runCurrent()
        assertEquals(2, client.quietCalls)
    }

    @Test fun removingAnExceptionAlsoClearsItsScopedActivityPolicy() = runTest {
        val auth = Auth(); val client = Client(allow); val store = Store(); val policies = GhostPolicies(store)
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope, policies)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent()
        policies.setContact(CoreUserId(AccountId(client.providerId, "1"), "10"), GhostPolicy(typing = true)); runCurrent()
        assertFalse(client.actionPolicy(10, GhostActivity.Typing))
        repo.remove(10); runCurrent()
        assertTrue(client.actionPolicy(10, GhostActivity.Typing))
        assertFalse(repo.state.value.contactPolicies.containsKey(10L))
    }

    @Test fun providersWithoutOnlinePrivacySkipRuleReadsAtStartupAndRefresh() = runTest {
        val auth = Auth(); val client = Client(allow).apply { onlineSupported = false }
        val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.refresh(); runCurrent()
        assertTrue(repo.state.value.initialized)
        assertEquals(0, client.ruleReads)
    }
    private class Auth : AuthenticationRepository {
        override val state = MutableStateFlow(AuthState(AuthStep.Phone))
        override fun start() = Unit
        override suspend fun submit(action: AuthAction) = Unit
        fun ready(value: Boolean) { state.value = AuthState(if (value) AuthStep.Ready else AuthStep.LoggingOut) }
    }
    private class Store : GhostStore {
        val saved = mutableMapOf<Long, GhostSaved>()
        val scoped = mutableMapOf<GhostPolicyScope, GhostPolicyRecord>()
        var fail = false
        var failReports = false
        var reportCommitGate: CompletableDeferred<Unit>? = null
        var scopeCommitGate: CompletableDeferred<Unit>? = null
        val reports = mutableMapOf<AccountId,Set<String>>()
        override suspend fun loadSuppressedReports(account:AccountId)=reports[account].orEmpty()
        override suspend fun saveSuppressedReports(account:AccountId,targets:Set<String>) { check(!failReports); reports[account]=targets.toSet(); reportCommitGate?.await() }
        var saving:((GhostSaved)->Unit)?=null
        override suspend fun loadSelection(accountId: AccountId): GhostSaved { check(!fail); return saved[accountId.accountKey.toLong()] ?: GhostSaved() }
        override suspend fun saveSelection(accountId: AccountId, value: GhostSaved) { check(!fail); saved[accountId.accountKey.toLong()] = value;saving?.invoke(value) }
        var scopeReads = 0
        var scopeWrites = 0
        override suspend fun load(scope: GhostPolicyScope): GhostPolicyRecord { scopeReads++; return scoped[scope] ?: GhostPolicyRecord() }
        override suspend fun save(scope: GhostPolicyScope, record: GhostPolicyRecord) { scopeWrites++; scoped[scope] = record; scopeCommitGate?.await() }
    }
    private class Client(initial: List<PrivacyRule>) : GhostClient {
        override val reconnects = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override val providerId = ProviderId("fixture")
        var onlineSupported=true
        var reportsSupported=false
        override val privacyCapabilities get() = setOf(PrivacyCapability.Typing, PrivacyCapability.Recording,
            PrivacyCapability.UploadActivity, PrivacyCapability.ReadReporting)+(if(onlineSupported)setOf(PrivacyCapability.LastSeenAndOnline) else emptySet())+
            (if(reportsSupported)setOf(PrivacyCapability.StoryViewReporting,PrivacyCapability.MediaConsumptionReporting,PrivacyCapability.MediaViewingActivity) else emptySet())
        var reportPolicy:suspend (AccountId,Long,PrivacyCapability,String,Boolean)->PrivacyReportDecision={_,_,_,_,_->PrivacyReportDecision.Block}
        override fun installReportPolicy(policy:suspend (AccountId,Long,PrivacyCapability,String,Boolean)->PrivacyReportDecision){reportPolicy=policy}
        var planner:((List<PrivacyRule>,OnlinePrivacyRequest)->List<PrivacyRule>)?=null
        override fun statusRules(baseline:List<PrivacyRule>,request:OnlinePrivacyRequest)=planner?.invoke(baseline,request) ?: super.statusRules(baseline,request)
        override fun statusRulesMatch(expected:List<PrivacyRule>,actual:List<PrivacyRule>,request:OnlinePrivacyRequest):Boolean =
            if(planner!=null)expected==actual else super.statusRulesMatch(expected,actual,request)
        override val events = MutableSharedFlow<GhostEvent>(extraBufferCapacity = 16)
        var account = 1L
        val ruleSets = mutableMapOf(1L to initial, 2L to initial)
        var gate: CompletableDeferred<Unit>? = null
        var failBefore = false; var failAfter = false
        var failRules = false
        var rulesGate: CompletableDeferred<Unit>? = null
        var normalize: (List<PrivacyRule>) -> List<PrivacyRule> = { it }
        var setCalls = 0; var actions = 0
        var quietCalls=0
        var onlinePolicy:(AccountId)->Boolean={true}
        override fun installOnlinePolicy(policy:(AccountId)->Boolean){onlinePolicy=policy}
        override suspend fun quietOnline(account:AccountId){check(account.accountKey==this.account.toString());quietCalls++}
        var contactsGate: CompletableDeferred<Unit>? = null
        private var installed: (AccountId, Long, GhostActivity) -> Boolean = { _, _, _ -> false }
        var readPolicy: (AccountId, Long) -> Boolean = { _, _ -> false }
            private set
        fun actionPolicy(chat: Long, activity: GhostActivity) = installed(AccountId(providerId, account.toString()), chat, activity)
        override suspend fun accountId() = account
        override suspend fun contacts(): List<GhostContact> {
            contactsGate?.await()
            return listOf(GhostContact(10, "Fixture A"), GhostContact(11, "Fixture B"))
        }
        var ruleReads = 0
        override suspend fun rules(): List<PrivacyRule> {
            ruleReads++
            val snapshot = ruleSets.getValue(account)
            rulesGate?.await(); check(!failRules)
            return snapshot
        }
        override suspend fun setRules(rules: List<PrivacyRule>) {
            setCalls++; gate?.await(); check(!failBefore)
            val applied = normalize(rules)
            ruleSets[account] = applied; events.emit(GhostEvent.Rules(applied)); check(!failAfter)
        }
        override suspend fun chatAction(account: AccountId, chatId: Long, action: GhostActivity): Boolean {
            if (!installed(account, chatId, action)) return false
            actions++; return true
        }
        override fun installActionPolicy(policy: (AccountId, Long, GhostActivity) -> Boolean) { installed = policy }
        override fun installReadPolicy(policy: (AccountId, Long) -> Boolean) { readPolicy = policy }
    }
    @Test fun cancelledReportCommitCannotAllowALaterReplayAfterDisablingTheFilter()=runTest {
        val auth=Auth();val client=Client(allow).apply {reportsSupported=true};val store=Store()
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope)
        auth.ready(true);runCurrent();repo.select(10);runCurrent();repo.enabled(true);runCurrent()
        repo.policy(10,ContactPrivacy(storyViews=true));runCurrent()
        val a=AccountId(client.providerId,"1");val target="story:10:1"
        val gate=CompletableDeferred<Unit>();store.reportCommitGate=gate
        val pending=async {client.reportPolicy(a,10,PrivacyCapability.StoryViewReporting,target,false)}
        runCurrent();assertTrue(target in store.reports[a].orEmpty())
        pending.cancel();runCurrent();gate.complete(Unit);pending.join()
        repo.enabled(false);runCurrent()
        assertEquals(PrivacyReportDecision.Suppress,client.reportPolicy(a,10,PrivacyCapability.StoryViewReporting,target,false))
    }
    @Test fun reloginReloadsACommittedScopedPolicyAfterAnInterruptedSave()=runTest {
        val auth=Auth();val client=Client(allow);val store=Store();val policies=GhostPolicies(store)
        SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope,policies)
        auth.ready(true);runCurrent()
        val a=AccountId(client.providerId,"1");val scope=GhostPolicyScope.Account(a)
        val gate=CompletableDeferred<Unit>();store.scopeCommitGate=gate
        val pending=async {policies.set(scope,GhostPolicy(typing=true))}
        runCurrent();assertTrue(store.scoped.getValue(scope).policy.typing==true)
        pending.cancelAndJoin();store.scopeCommitGate=null
        auth.ready(false);runCurrent();auth.ready(true);runCurrent()
        assertFalse(client.actionPolicy(10,GhostActivity.Typing))
    }
    @Test fun anInflightReportCommitCannotContaminateTheNextAccount()=runTest {
        val auth=Auth();val client=Client(allow).apply {reportsSupported=true};val store=Store()
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope)
        auth.ready(true);runCurrent();repo.select(10);runCurrent();repo.enabled(true);runCurrent()
        repo.policy(10,ContactPrivacy(mediaConsumption=true));runCurrent()
        val a=AccountId(client.providerId,"1");val target="content:10:1"
        val gate=CompletableDeferred<Unit>();store.reportCommitGate=gate
        val pending=async {client.reportPolicy(a,10,PrivacyCapability.MediaConsumptionReporting,target,false)}
        runCurrent();auth.ready(false);runCurrent();client.account=2;auth.ready(true);runCurrent()
        gate.complete(Unit);runCurrent()
        assertEquals(PrivacyReportDecision.Block,pending.await())
        assertTrue(repo.state.value.initialized)
        assertEquals(PrivacyReportDecision.Allow,client.reportPolicy(a.copy(accountKey="2"),10,PrivacyCapability.MediaConsumptionReporting,target,false))
        assertTrue(store.reports[a.copy(accountKey="2")].isNullOrEmpty())
    }
    @Test fun everyCapabilityUsesTheSameGlobalProviderAccountAndContactPriority()=runTest {
        fun policy(feature:PrivacyCapability,value:Boolean)=when(feature) {
            PrivacyCapability.Typing->GhostPolicy(typing=value)
            PrivacyCapability.Recording->GhostPolicy(recording=value)
            PrivacyCapability.UploadActivity->GhostPolicy(uploading=value)
            PrivacyCapability.ReadReporting->GhostPolicy(readReporting=value)
            PrivacyCapability.LastSeenAndOnline->GhostPolicy(online=value)
            PrivacyCapability.StoryViewReporting->GhostPolicy(storyViews=value)
            PrivacyCapability.MediaConsumptionReporting->GhostPolicy(mediaConsumption=value)
            PrivacyCapability.MediaViewingActivity->GhostPolicy(mediaViewing=value)
        }
        for(feature in PrivacyCapability.entries) {
            val policies=GhostPolicies(Store());val a=AccountId(ProviderId("fixture"),"1");val contact=CoreUserId(a,"10")
            val supported=setOf(feature);policies.prepare(a)
            policies.set(GhostPolicyScope.Global,policy(feature,true))
            assertTrue(policies.suppresses(a,contact,feature,supported))
            policies.set(GhostPolicyScope.Provider(a.providerId),policy(feature,false))
            assertFalse(policies.suppresses(a,contact,feature,supported))
            policies.set(GhostPolicyScope.Account(a),policy(feature,true))
            assertTrue(policies.suppresses(a,contact,feature,supported))
            policies.setContact(contact,policy(feature,false))
            assertFalse(policies.suppresses(a,contact,feature,supported,true))
            policies.setContact(contact,null)
            assertFalse(policies.suppresses(a,contact,feature,supported,false))
            assertTrue(policies.suppresses(a,contact,feature,supported))
            assertFalse(policies.suppresses(a,contact,feature,emptySet()))
        }
    }
    @Test fun suppressedReportsRemainSuppressedAfterDisableAndSessionRestartButNeverCrossAccounts()=runTest {
        val auth=Auth();val client=Client(allow).apply {reportsSupported=true};val store=Store()
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope)
        val a=AccountId(client.providerId,"1"); val feature=PrivacyCapability.StoryViewReporting
        assertEquals(PrivacyReportDecision.Block,client.reportPolicy(a,10,feature,"story:10:1",false))
        auth.ready(true);runCurrent();repo.select(10);runCurrent();repo.enabled(true);runCurrent()
        repo.policy(10,ContactPrivacy(storyViews=true));runCurrent()
        assertEquals(PrivacyReportDecision.Suppress,client.reportPolicy(a,10,feature,"story:10:1",false))
        assertEquals(setOf("story:10:1"),store.reports[a])
        repo.enabled(false);runCurrent()
        assertEquals(PrivacyReportDecision.Suppress,client.reportPolicy(a,10,feature,"story:10:1",false))
        assertEquals(PrivacyReportDecision.Allow,client.reportPolicy(a,10,feature,"story:10:2",false))
        auth.ready(false);runCurrent();auth.ready(true);runCurrent()
        assertEquals(PrivacyReportDecision.Suppress,client.reportPolicy(a,10,feature,"story:10:1",false))
        auth.ready(false);runCurrent();client.account=2;auth.ready(true);runCurrent()
        assertEquals(PrivacyReportDecision.Allow,client.reportPolicy(a.copy(accountKey="2"),10,feature,"story:10:1",false))
        assertEquals(PrivacyReportDecision.Block,client.reportPolicy(a,10,feature,"story:10:1",false))
    }
    @Test fun reportSuppressionIsDurableBeforeSuccessAndProtectedContentFailsClosed()=runTest {
        val auth=Auth();val client=Client(allow).apply {reportsSupported=true};val store=Store();val policies=GhostPolicies(store)
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope,policies)
        val a=AccountId(client.providerId,"1")
        auth.ready(true);runCurrent()
        policies.set(GhostPolicyScope.Global,GhostPolicy(storyViews=true,mediaConsumption=true,mediaViewing=true));runCurrent()
        for(feature in listOf(PrivacyCapability.StoryViewReporting,PrivacyCapability.MediaConsumptionReporting,PrivacyCapability.MediaViewingActivity)) {
            val target="target:${feature.name}"
            assertEquals(PrivacyReportDecision.Block,client.reportPolicy(a,10,feature,target,true))
            assertFalse(target in store.reports[a].orEmpty())
            store.failReports=true
            assertEquals(PrivacyReportDecision.Block,client.reportPolicy(a,10,feature,target,false))
            store.failReports=false
            assertEquals(PrivacyReportDecision.Suppress,client.reportPolicy(a,10,feature,target,false))
            assertTrue(target in store.reports[a].orEmpty())
        }
        assertTrue(client.actionPolicy(10,GhostActivity.Typing))
        assertTrue(client.readPolicy(a,10))
        assertTrue(repo.state.value.initialized)
        assertEquals(PrivacyReportDecision.Block,client.reportPolicy(a,-1,PrivacyCapability.MediaViewingActivity,"unresolved",false))
    }
    @Test fun mediaPoliciesUseExistingScopeAndContactPrecedenceWithoutUnsupportedControls()=runTest {
        val store=Store();val policies=GhostPolicies(store);val a=AccountId(ProviderId("fixture"),"1");policies.prepare(a)
        val supported=setOf(PrivacyCapability.StoryViewReporting,PrivacyCapability.MediaConsumptionReporting,PrivacyCapability.MediaViewingActivity)
        policies.set(GhostPolicyScope.Global,GhostPolicy(storyViews=true,mediaConsumption=true,mediaViewing=true))
        policies.set(GhostPolicyScope.Provider(a.providerId),GhostPolicy(mediaViewing=false))
        policies.set(GhostPolicyScope.Account(a),GhostPolicy(mediaConsumption=false))
        policies.setContact(CoreUserId(a,"10"),GhostPolicy(storyViews=false,mediaConsumption=true))
        assertFalse(policies.suppresses(a,CoreUserId(a,"10"),PrivacyCapability.StoryViewReporting,supported))
        assertTrue(policies.suppresses(a,null,PrivacyCapability.StoryViewReporting,supported))
        assertTrue(policies.suppresses(a,CoreUserId(a,"10"),PrivacyCapability.MediaConsumptionReporting,supported))
        assertFalse(policies.suppresses(a,null,PrivacyCapability.MediaConsumptionReporting,supported))
        assertFalse(policies.suppresses(a,null,PrivacyCapability.MediaViewingActivity,supported))
        assertFalse(policies.suppresses(a,null,PrivacyCapability.StoryViewReporting,emptySet()))
    }
    @Test fun unsupportedReportsPassThroughButMalformedTargetsNeverQueue()=runTest {
        val auth=Auth();val client=Client(allow);val repo=SelectiveGhostRepository(auth,client,Store(),DemoGhostRepository(),backgroundScope)
        auth.ready(true);runCurrent();assertTrue(repo.state.value.initialized)
        val a=AccountId(client.providerId,"1")
        assertEquals(PrivacyReportDecision.Allow,client.reportPolicy(a,10,PrivacyCapability.StoryViewReporting,"story:10:1",false))
        assertEquals(PrivacyReportDecision.Block,client.reportPolicy(a,10,PrivacyCapability.StoryViewReporting,"",false))
    }
    @Test fun failedFirstAttemptDoesNotOwnAStaleBaselineAfterExternalEdits()=runTest {
        val auth=Auth();val client=Client(allow);val store=Store()
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope)
        auth.ready(true);runCurrent();repo.select(10);runCurrent();repo.policy(10,ContactPrivacy(status=true));runCurrent()
        client.failBefore=true;repo.applyPrivacy();runCurrent()
        client.failBefore=false;repo.refresh();runCurrent()
        assertEquals(PrivacyJournal(),repo.state.value.saved.journal)
        val external=listOf(PrivacyRule.AllowUsers(setOf(88)),PrivacyRule.DenyUsers(setOf(99)))+allow
        client.ruleSets[1]=external;repo.applyPrivacy();runCurrent()
        assertTrue(repo.state.value.confirmed)
        assertEquals(VisibilityDecision.Allowed,visibilityDecision(client.rules(),88))
        assertEquals(VisibilityDecision.Restricted,visibilityDecision(client.rules(),99))
        repo.restorePrivacy();runCurrent();assertEquals(external,client.rules())
    }
    @Test fun externalChangeWhileJournalingPreventsWriteWithoutAnUpdateEvent()=runTest {
        val auth=Auth();val client=Client(allow);val store=Store()
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope)
        auth.ready(true);runCurrent();repo.select(10);runCurrent();repo.policy(10,ContactPrivacy(status=true));runCurrent()
        val external=listOf(PrivacyRule.AllowUsers(setOf(88)))+allow
        store.saving={if(it.journal.pending!=null)client.ruleSets[1]=external}
        repo.applyPrivacy();runCurrent()
        assertEquals(0,client.setCalls);assertEquals(external,client.rules());assertTrue(repo.state.value.conflict)
        assertNotNull(repo.state.value.saved.journal.pending)
    }
    @Test fun onlineScopePrecedenceAndUnsupportedProvidersStayIndependent() = runTest {
        val policies=GhostPolicies(Store());val a=AccountId(ProviderId("fixture"),"1");val b=a.copy(accountKey="2")
        policies.prepare(a);policies.prepare(b)
        val supported=setOf(PrivacyCapability.LastSeenAndOnline)
        policies.setOnline(GhostPolicyScope.Global,true)
        assertTrue(policies.onlineRequest(a,emptySet(),supported).restrictAll)
        policies.setOnline(GhostPolicyScope.Provider(a.providerId),false)
        assertFalse(policies.onlineRequest(a,emptySet(),supported).restrictAll)
        policies.setOnline(GhostPolicyScope.Account(a),true)
        policies.setContactOnline(CoreUserId(a,"10"),false)
        policies.setContactOnline(CoreUserId(a,"11"),true)
        val request=policies.onlineRequest(a,setOf(10),supported)
        assertEquals(OnlinePrivacyRequest(true,setOf(11),setOf(10)),request)
        assertEquals(OnlinePrivacyRequest(),policies.onlineRequest(b,emptySet(),supported))
        assertEquals(OnlinePrivacyRequest(),policies.onlineRequest(a,setOf(10),emptySet()))
        assertThrows(IllegalArgumentException::class.java){policies.suppresses(a,CoreUserId(b,"10"),PrivacyCapability.LastSeenAndOnline,supported)}
    }
    @Test fun globalRequestedStateNeedsReadbackAndRestoresExactBaseline()=runTest {
        val baseline=listOf(PrivacyRule.AllowUsers(setOf(99)))+allow
        val auth=Auth();val client=Client(baseline);val store=Store()
        val policies=GhostPolicies(store)
        client.planner={base,request -> if(request.restrictAll) listOf(PrivacyRule.DenyUsers(setOf(10,11)))+base else statusExceptions(base,request.restrictedUsers)}
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope,policies)
        auth.ready(true);runCurrent()
        repo.onlinePolicy(GhostPolicyScope.Global,true);runCurrent()
        assertTrue(repo.state.value.requestedOnline.restrictAll)
        assertFalse(repo.state.value.confirmed);assertEquals(0,client.setCalls)
        assertFalse(client.onlinePolicy(AccountId(client.providerId,"1")))
        assertEquals(1,client.quietCalls)
        client.gate=CompletableDeferred();repo.applyPrivacy();runCurrent()
        assertFalse(repo.state.value.confirmed);assertNotNull(repo.state.value.saved.journal.pending)
        assertEquals(CapabilityStatus.Applying,repo.state.value.onlineStatus)
        client.gate!!.complete(Unit);runCurrent()
        assertTrue(repo.state.value.confirmed);assertEquals(CapabilityStatus.Enabled,repo.state.value.onlineStatus)
        client.failAfter=true;repo.restorePrivacy();runCurrent()
        assertNotNull(repo.state.value.saved.journal.pending);assertFalse(repo.state.value.confirmed)
        val writes=client.setCalls
        client.failAfter=false;repo.refresh();runCurrent()
        assertEquals(writes,client.setCalls)
        assertEquals(baseline,client.rules());assertEquals(PrivacyJournal(),repo.state.value.saved.journal)
        assertFalse(repo.state.value.confirmed) // Restored rules must not claim the still-requested global policy.
    }
    @Test fun restoreRefusesExternalChangesAndPendingRestoreRecoversWithoutAnotherWrite()=runTest {
        val auth=Auth();val client=Client(allow);val store=Store()
        val repo=SelectiveGhostRepository(auth,client,store,DemoGhostRepository(),backgroundScope)
        auth.ready(true);runCurrent();repo.select(10);runCurrent();repo.policy(10,ContactPrivacy(status=true));runCurrent();repo.applyPrivacy();runCurrent()
        val external=listOf(PrivacyRule.DenyUsers(setOf(10,88)))+allow
        client.ruleSets[1]=external;client.events.emit(GhostEvent.Rules(external));runCurrent()
        val writes=client.setCalls;repo.restorePrivacy();runCurrent()
        assertEquals(writes,client.setCalls);assertEquals(external,client.rules());assertTrue(repo.state.value.conflict)
        // A persisted interrupted restore is reconciled from server state, without replaying it.
        auth.ready(false);runCurrent()
        val saved=store.saved.getValue(1L)
        store.saved[1]=saved.copy(journal=saved.journal.copy(applied=external,pending=PrivacyAttempt(external,allow,emptySet(),OnlinePrivacyRequest(),restoring=true)))
        client.ruleSets[1]=allow;auth.ready(true);runCurrent()
        assertEquals(PrivacyJournal(),repo.state.value.saved.journal);assertEquals(writes,client.setCalls)
    }
    @Test fun onlineUnsupportedAccountNeverSendsPrivacyWritesAndRejectsCrossAccountScope()=runTest {
        val auth=Auth();val client=Client(allow).apply{onlineSupported=false}
        val repo=SelectiveGhostRepository(auth,client,Store(),DemoGhostRepository(),backgroundScope)
        auth.ready(true);runCurrent();repo.applyPrivacy();repo.restorePrivacy();runCurrent()
        assertEquals(0,client.setCalls);assertEquals(CapabilityStatus.Unsupported,repo.state.value.onlineStatus)
        auth.ready(false);runCurrent();client.onlineSupported=true;client.account=2;auth.ready(true);runCurrent()
        repo.onlinePolicy(GhostPolicyScope.Account(AccountId(client.providerId,"1")),true);runCurrent()
        assertFalse(repo.state.value.requestedOnline.managed);assertEquals(0,client.setCalls)
    }
    @Test fun readReportingUsesScopedPrecedenceAndHonorsExplicitReads() = runTest {
        val policies = GhostPolicies(Store())
        val account = AccountId(ProviderId("fixture"), "1")
        val other = account.copy(accountKey = "2")
        val otherProvider = account.copy(providerId = ProviderId("future"))
        val contact = CoreUserId(account, "10")
        val supported = setOf(PrivacyCapability.ReadReporting)
        fun allows(owner: AccountId, peer: CoreUserId? = null) =
            policies.allowsReadReporting(owner, peer, ReadReportOrigin.Automatic, supported)

        assertFalse(allows(account, contact))
        assertTrue(policies.allowsReadReporting(account, contact, ReadReportOrigin.Explicit, supported))
        policies.prepare(account)
        policies.prepare(other)
        policies.prepare(otherProvider)
        assertTrue(allows(account, contact))
        policies.set(GhostPolicyScope.Global, GhostPolicy(readReporting = true))
        assertFalse(allows(account))
        policies.set(GhostPolicyScope.Provider(account.providerId), GhostPolicy(readReporting = false))
        assertTrue(allows(other))
        assertFalse(allows(otherProvider))
        policies.set(GhostPolicyScope.Account(account), GhostPolicy(readReporting = true))
        assertFalse(allows(account))
        policies.setContact(contact, GhostPolicy(readReporting = false))
        assertTrue(allows(account, contact))
        assertFalse(allows(account, CoreUserId(account, "11")))
        assertTrue(allows(other, CoreUserId(other, contact.remoteId)))
        assertTrue(policies.allowsReadReporting(account, null, ReadReportOrigin.Explicit, supported))
        assertTrue(policies.allowsReadReporting(otherProvider, null, ReadReportOrigin.Automatic, emptySet()))
    }

    @Test fun automaticReadsUseTheActiveAccountAndItsPersistedContactSetting() = runTest {
        val auth = Auth()
        val client = Client(allow)
        val first = AccountId(client.providerId, "1")
        val second = first.copy(accountKey = "2")
        val store = Store().apply {
            saved[1L] = GhostSaved(enabled = true, contacts = mapOf(10L to ContactPrivacy(readReporting = true)))
        }
        val repository = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        assertFalse(client.readPolicy(first, 10))
        auth.ready(true); runCurrent()
        assertFalse(client.readPolicy(first, 10))
        assertTrue(client.readPolicy(first, 11))
        assertTrue(client.readPolicy(first, 0))
        assertFalse(client.readPolicy(first, -1))
        assertFalse(client.readPolicy(second, 10))
        repository.enabled(false); runCurrent()
        assertTrue(client.readPolicy(first, 10))
        repository.enabled(true); runCurrent()
        auth.ready(false); runCurrent()
        assertFalse(client.readPolicy(first, 10))
        client.account = 2
        auth.ready(true); runCurrent()
        assertTrue(client.readPolicy(second, 10))
        assertFalse(client.readPolicy(first, 11))
        auth.ready(false); runCurrent()
        client.account = 1
        auth.ready(true); runCurrent()
        assertFalse(client.readPolicy(first, 10))
    }
    @Test fun selectionPersistsPerAccountAndUnknownContactsCannotBeInvented() = runTest {
        val auth = Auth(); val client = Client(allow); val store = Store()
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        runCurrent(); assertFalse(repo.state.value.authenticated)
        auth.ready(true); runCurrent(); assertEquals(listOf(10L, 11L), repo.state.value.contacts.map { it.id })
        repo.select(999); runCurrent(); assertTrue(repo.state.value.saved.contacts.isEmpty())
        repo.select(10); runCurrent(); repo.enabled(true); runCurrent()
        assertTrue(store.saved.getValue(1).enabled); assertEquals(setOf(10L), store.saved.getValue(1).contacts.keys)
        auth.ready(false); runCurrent(); assertTrue(repo.state.value.contacts.isEmpty()); assertTrue(repo.state.value.saved.contacts.isEmpty())
        client.account = 2; auth.ready(true); runCurrent(); assertTrue(repo.state.value.saved.contacts.isEmpty())
        auth.ready(false); runCurrent(); client.account = 1; auth.ready(true); runCurrent()
        assertEquals(setOf(10L), repo.state.value.saved.contacts.keys); assertTrue(repo.state.value.saved.enabled)
        repo.remove(10); runCurrent(); assertTrue(store.saved.getValue(1).contacts.isEmpty())
    }
    @Test fun typingAndAllApplicableRecordingIndicatorsAreSuppressedOnlyForSelectedDirectUsers() = runTest {
        val auth = Auth(); val client = Client(allow)
        val store = Store().apply { saved[1L] = GhostSaved(true, mapOf(10L to ContactPrivacy())) }
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        for (action in listOf(GhostActivity.Typing, GhostActivity.RecordingVoice, GhostActivity.RecordingVideo,
            GhostActivity.RecordingVideoNote, GhostActivity.UploadingRecording)) {
            assertFalse(client.actionPolicy(10, action)); assertTrue(client.actionPolicy(11, action)); assertTrue(client.actionPolicy(0, action))
            repo.sendAction(10, action); runCurrent()
        }
        assertEquals(0, client.actions); assertTrue(client.actionPolicy(10, GhostActivity.Cancel))
        assertFalse(client.actionPolicy(-1, GhostActivity.Typing))
        assertTrue(client.actionPolicy(10, GhostActivity.Uploading)) // Not a media-transfer interception.
        repo.policy(10, ContactPrivacy(typing = false)); runCurrent(); assertTrue(client.actionPolicy(10, GhostActivity.Typing))
        assertFalse(client.actionPolicy(10, GhostActivity.RecordingVoice))
        repo.enabled(false); runCurrent(); assertTrue(client.actionPolicy(10, GhostActivity.RecordingVoice))
        auth.ready(false); runCurrent(); assertFalse(client.actionPolicy(10, GhostActivity.Typing))
    }

    @Test fun resolvesEveryCapabilityIndependentlyAndIsolatesAccountsAndProviders() = runTest {
        val store = Store()
        val policies = GhostPolicies(store)
        val first = AccountId(ProviderId("fixture"), "1")
        val second = first.copy(accountKey = "2")
        val other = first.copy(providerId = ProviderId("future"))
        val contact = CoreUserId(first, "10")
        val supported = setOf(PrivacyCapability.Typing, PrivacyCapability.Recording, PrivacyCapability.UploadActivity)
        assertFalse(policies.allows(first, contact, GhostActivity.Typing, supported))
        assertTrue(policies.allows(first, contact, GhostActivity.Cancel, supported))
        policies.set(GhostPolicyScope.Global, GhostPolicy(typing = true, readReporting = true))
        policies.set(GhostPolicyScope.Provider(first.providerId), GhostPolicy(typing = false, uploading = true))
        policies.set(GhostPolicyScope.Account(first), GhostPolicy(typing = true, recording = true))
        policies.setContact(contact, GhostPolicy(typing = false))
        listOf(first, second, other).forEach { policies.prepare(it) }
        assertTrue(policies.allows(first, contact, GhostActivity.Typing, supported))
        assertFalse(policies.allows(first, contact, GhostActivity.RecordingVoice, supported))
        assertFalse(policies.allows(first, contact, GhostActivity.Uploading, supported))
        assertFalse(policies.allows(first, CoreUserId(first, "11"), GhostActivity.Typing, supported))
        assertTrue(policies.allows(second, CoreUserId(second, "10"), GhostActivity.Typing, supported))
        assertTrue(policies.allows(second, null, GhostActivity.RecordingVoice, supported))
        assertFalse(policies.allows(other, CoreUserId(other, "10"), GhostActivity.Typing, supported))
        assertTrue(policies.allows(other, null, GhostActivity.Uploading, supported))
        assertFalse(policies.suppresses(first, contact, PrivacyCapability.ReadReporting, supported))
        assertTrue(policies.suppresses(first, contact, PrivacyCapability.ReadReporting, setOf(PrivacyCapability.ReadReporting)))
        assertThrows(IllegalArgumentException::class.java) {
            policies.allows(second, contact, GhostActivity.Typing, supported)
        }
        policies.setContact(contact, null)
        assertFalse(policies.allows(first, contact, GhostActivity.Typing, supported))
    }

    @Test fun explicitUploadPolicyReplacesLegacyRecordingCoupling() = runTest {
        val auth = Auth(); val client = Client(allow); val store = Store()
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.enabled(true); runCurrent()
        repo.policy(10, ContactPrivacy(recording = true, uploading = false)); runCurrent()
        assertFalse(client.actionPolicy(10, GhostActivity.RecordingVoice))
        assertTrue(client.actionPolicy(10, GhostActivity.UploadingRecording))
        repo.policy(10, ContactPrivacy(recording = false, uploading = true)); runCurrent()
        assertTrue(client.actionPolicy(10, GhostActivity.RecordingVoice))
        assertFalse(client.actionPolicy(10, GhostActivity.Uploading))
    }
    @Test fun orderedRulesPreserveUnrelatedAndUnknownRulesAndRestoreOnlyWhenUnchanged() = runTest {
        val original = listOf(PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleAllowUsers\",\"user_ids\":[99]}", 1),
            PrivacyRule.Other("{\"@type\":\"futureRule\",\"unknown\":true}"), allow.single())
        val auth = Auth(); val client = Client(original); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.policy(10, ContactPrivacy(status = true)); runCurrent(); repo.enabled(true); runCurrent()
        assertEquals(0, client.setCalls) // Local edits never silently change account-wide privacy.
        repo.applyPrivacy(); runCurrent()
        assertEquals(listOf(PrivacyRule.DenyUsers(setOf(10L))) + original, client.rules())
        assertTrue(repo.state.value.confirmed)
        repo.applyPrivacy(); runCurrent(); assertEquals(1, client.setCalls)
        repo.enabled(false); runCurrent(); assertTrue(repo.state.value.confirmed) // Local filters do not rewrite server intent.
        repo.applyPrivacy(); runCurrent(); assertEquals(1, client.setCalls)
        repo.policy(10, ContactPrivacy(status = false)); runCurrent(); assertFalse(repo.state.value.confirmed)
        repo.applyPrivacy(); runCurrent(); assertEquals(original, client.rules()); assertEquals(2, client.setCalls)
    }
    @Test fun externalPrivacyEditsCauseConflictWithoutOverwritingAnyRules() = runTest {
        val auth = Auth(); val client = Client(allow); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.policy(10, ContactPrivacy(status = true)); runCurrent(); repo.enabled(true); runCurrent(); repo.applyPrivacy(); runCurrent()
        val external = listOf(PrivacyRule.DenyUsers(setOf(11L, 99L))) + allow
        client.ruleSets[1] = external; client.events.emit(GhostEvent.Rules(external)); runCurrent()
        assertTrue(repo.state.value.conflict)
        repo.remove(10); runCurrent(); repo.applyPrivacy(); runCurrent()
        assertEquals(1, client.setCalls); assertEquals(external, client.rules())
        repo.useCurrentRules(); runCurrent(); repo.applyPrivacy(); runCurrent()
        assertEquals(external, client.rules()); assertEquals(1, client.setCalls)
    }
    @Test fun errorAfterServerWriteIsReconciledWithoutDuplicatePrivacyWrites() = runTest {
        val auth = Auth(); val client = Client(allow); val store = Store(); val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.policy(10, ContactPrivacy(status = true)); runCurrent(); repo.enabled(true); runCurrent()
        client.failAfter = true; repo.applyPrivacy(); runCurrent()
        assertFalse(repo.state.value.confirmed); assertNotNull(repo.state.value.error); assertNotNull(store.saved.getValue(1).journal.pending)
        client.failAfter = false; repo.refresh(); runCurrent(); assertTrue(repo.state.value.confirmed)
        repo.applyPrivacy(); runCurrent(); assertEquals(1, client.setCalls)
    }
    @Test fun definiteServerFailureDoesNotClaimSuccessAndCanBeRetried() = runTest {
        val auth = Auth(); val client = Client(allow); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.policy(10, ContactPrivacy(status = true)); runCurrent(); repo.enabled(true); runCurrent()
        client.failBefore = true; repo.applyPrivacy(); runCurrent(); assertEquals(allow, client.rules()); assertFalse(repo.state.value.confirmed)
        client.failBefore = false; repo.refresh(); runCurrent(); repo.applyPrivacy(); runCurrent(); assertTrue(repo.state.value.confirmed)
    }
    @Test fun duplicateOperationsAreDroppedAndLogoutCancelsPendingPrivacyWork() = runTest {
        val auth = Auth(); val client = Client(allow); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.policy(10, ContactPrivacy(status = true)); runCurrent(); repo.enabled(true); runCurrent()
        client.gate = CompletableDeferred(); repo.applyPrivacy(); runCurrent(); repo.applyPrivacy(); runCurrent()
        assertEquals(1, client.setCalls); auth.ready(false); runCurrent(); client.gate!!.complete(Unit); runCurrent()
        assertFalse(repo.state.value.authenticated); assertTrue(repo.state.value.contacts.isEmpty()); assertEquals(allow, client.rules())
        client.account = 2; client.gate = null; auth.ready(true); runCurrent(); assertTrue(repo.state.value.saved.contacts.isEmpty())
    }
    @Test fun missingSecurePreferencesFailClosedForPrivateIndicatorsWithoutPrivacyWrites() = runTest {
        val auth = Auth(); val client = Client(allow); val store = Store().apply { fail = true }
        val repo = SelectiveGhostRepository(auth, client, store, DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); assertFalse(repo.state.value.initialized); assertNotNull(repo.state.value.error)
        assertFalse(client.actionPolicy(10, GhostActivity.Typing)); assertEquals(0, client.setCalls)
        store.fail = false; repo.refresh(); runCurrent(); assertTrue(repo.state.value.initialized)
    }
    @Test fun existingDenialsAreNotDuplicatedAndTheServerExceptionLimitIsRespected() {
        val denied = listOf(PrivacyRule.DenyUsers(setOf(10L, 99L))) + allow
        assertEquals(denied, statusExceptions(denied, setOf(10L)))
        assertEquals(allow, statusExceptions(allow, emptySet()))
        assertThrows(IllegalArgumentException::class.java) { statusExceptions(listOf(PrivacyRule.DenyUsers((1L..1000L).toSet())) + allow, setOf(1001)) }
        assertFalse(excludesUsers(allow + denied, setOf(10))) // First match controls visibility.
    }
    @Test fun incrementalContactChangesWinOverAnInflightContactSnapshot() = runTest {
        val auth = Auth(); val client = Client(allow).apply { contactsGate = CompletableDeferred() }
        val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        client.events.emit(GhostEvent.Contact(GhostContact(10, "Removed fixture"), false))
        client.events.emit(GhostEvent.Contact(GhostContact(12, "Added fixture"), true)); runCurrent()
        client.contactsGate!!.complete(Unit); runCurrent()
        assertEquals(setOf(11L, 12L), repo.state.value.contacts.map { it.id }.toSet())
        assertTrue(repo.state.value.initialized); assertFalse(repo.state.value.busy)
    }
    @Test fun multipleServerExclusionsApplyWithLocalFiltersOffAndAcceptSafeNormalization() = runTest {
        val original = listOf(PrivacyRule.AllowUsers(setOf(99L)), PrivacyRule.DenyUsers(setOf(20L))) + allow
        val auth = Auth(); val client = Client(original); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        for (id in listOf(10L, 11L)) { repo.select(id); runCurrent(); repo.policy(id, ContactPrivacy(status = true)); runCurrent() }
        client.normalize = { listOf(PrivacyRule.AllowUsers(setOf(99L)), PrivacyRule.DenyUsers(setOf(10L, 11L, 20L))) + allow }
        repo.applyPrivacy(); runCurrent()
        assertFalse(repo.state.value.saved.enabled)
        assertTrue(repo.state.value.confirmed)
        assertEquals(CapabilityStatus.Enabled, repo.state.value.serverFilter(10))
        assertEquals(CapabilityStatus.Enabled, repo.state.value.serverFilter(11))
        assertEquals(CapabilityStatus.Disabled, repo.state.value.localFilter(10))
        assertEquals(VisibilityDecision.Allowed, visibilityDecision(client.rules(), 99))
        assertEquals(VisibilityDecision.Restricted, visibilityDecision(client.rules(), 20))
        client.normalize = { it }; repo.remove(10); runCurrent(); repo.remove(11); runCurrent(); repo.applyPrivacy(); runCurrent()
        assertEquals(original, client.rules())
    }
    @Test fun effectiveRulesSkipUnrelatedAllowsAndUseKnownContactMembership() {
        val rules = listOf(PrivacyRule.AllowUsers(setOf(99L)), PrivacyRule.DenyUsers(setOf(10L, 11L))) + allow
        assertTrue(excludesUsers(rules, setOf(10L, 11L)))
        assertFalse(excludesUsers(rules, setOf(99L)))
        val contactsOnly = listOf(PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleRestrictContacts\"}", predicate = PrivacyPredicate.DenyContacts)) + allow
        assertEquals(VisibilityDecision.Restricted, visibilityDecision(contactsOnly, 10, contact = true))
        assertEquals(VisibilityDecision.Allowed, visibilityDecision(contactsOnly, 10, contact = false))
        assertEquals(VisibilityDecision.Unknown, visibilityDecision(contactsOnly, 10))
        val premium = listOf(PrivacyRule.DenyUsers(setOf(10L)), PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleAllowPremiumUsers\"}", predicate = PrivacyPredicate.AllowPremium)) + allow
        assertEquals(VisibilityDecision.Restricted, visibilityDecision(premium, 10, premium = true))
    }
    @Test fun mergeMovesOnlySelectedExceptionsAndDoesNotExceedTheLimitThroughDuplicates() {
        val baseline = listOf(PrivacyRule.AllowUsers((1L..1000L).toSet())) + allow
        val merged = statusExceptions(baseline, setOf(10L, 11L))
        assertEquals(PrivacyRule.DenyUsers(setOf(10L, 11L)), merged.first())
        assertEquals((1L..1000L).toSet() - setOf(10L, 11L), (merged[1] as PrivacyRule.AllowUsers).ids)
        assertEquals(PrivacyRule.AllowUsers((1L..1000L).toSet()), baseline.first())
    }
    @Test fun readbackMustPreserveUnrelatedExplicitExceptionsBeforeReportingEnabled() = runTest {
        val original = listOf(PrivacyRule.AllowUsers(setOf(99L))) + allow
        val auth = Auth(); val client = Client(original); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.policy(10, ContactPrivacy(status = true)); runCurrent()
        client.normalize = { listOf(PrivacyRule.DenyUsers(setOf(10L))) + allow }
        repo.applyPrivacy(); runCurrent()
        assertFalse(repo.state.value.confirmed); assertTrue(repo.state.value.conflict)
        assertEquals(CapabilityStatus.Failed, repo.state.value.serverFilter(10))
    }
    @Test fun failedServerRefreshRemainsFailedAfterLocalPreferenceChanges() = runTest {
        val auth = Auth(); val client = Client(allow); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent(); repo.policy(10, ContactPrivacy(status = true)); runCurrent(); repo.applyPrivacy(); runCurrent()
        client.failRules = true; repo.refresh(); runCurrent()
        assertEquals(CapabilityStatus.Failed, repo.state.value.serverFilter(10))
        repo.policy(10, ContactPrivacy(typing = false, status = true)); runCurrent()
        assertFalse(repo.state.value.confirmed); assertEquals(CapabilityStatus.Failed, repo.state.value.serverFilter(10))
        client.failRules = false; repo.refresh(); runCurrent()
        assertEquals(CapabilityStatus.Enabled, repo.state.value.serverFilter(10))
    }
    @Test fun aNewerPrivacyUpdateWinsOverAnInflightStaleRefresh() = runTest {
        val auth = Auth(); val client = Client(allow); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent()
        client.rulesGate = CompletableDeferred(); repo.refresh(); runCurrent()
        val changed = listOf(PrivacyRule.DenyUsers(setOf(10L))) + allow
        client.ruleSets[1] = changed; client.events.emit(GhostEvent.Rules(changed)); runCurrent()
        client.rulesGate!!.complete(Unit); runCurrent()
        assertEquals(CapabilityStatus.Enabled, repo.state.value.serverFilter(10)) // Existing, freshly observed exclusion.
    }
    @Test fun contactMembershipChangesReevaluateEffectiveServerStateWithoutChangingRules() = runTest {
        val rules = listOf(PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleRestrictContacts\"}", predicate = PrivacyPredicate.DenyContacts)) + allow
        val auth = Auth(); val client = Client(rules); val repo = SelectiveGhostRepository(auth, client, Store(), DemoGhostRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.select(10); runCurrent()
        assertEquals(CapabilityStatus.Enabled, repo.state.value.serverFilter(10))
        client.events.emit(GhostEvent.Contact(GhostContact(10, "Former contact"), false)); runCurrent()
        assertEquals(CapabilityStatus.Disabled, repo.state.value.serverFilter(10))
        assertEquals(0, client.setCalls); assertEquals(rules, client.rules())
    }
}

package com.vector.core.ghost

import com.vector.core.*
import com.vector.core.auth.*
import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreUserId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Privacy operations are serialized separately from authentication and message requests. */
class SelectiveGhostRepository(authentication: AuthenticationRepository, private val client: GhostClient,
    private val store: GhostStore, private val demo: GhostRepository, private val scope: CoroutineScope,
    private val policies: GhostPolicies = GhostPolicies(store)) : GhostRepository {
    private val mutable = MutableStateFlow(GhostState())
    override val state = mutable.asStateFlow()
    override val preferences = demo.preferences
    private var sessionScope: CoroutineScope? = null
    @Volatile private var account: AccountId? = null
    private var currentRules: List<PrivacyRule>? = null
    private var rulesRevision = 0L
    @Volatile private var generation = 0L
    private var contactRevision = 0L
    private val contactVersions = mutableMapOf<Long, Long>()
    private val contactCache = mutableMapOf<Long, GhostContact>()
    private var contactPublication: Job? = null
    private val requests = Mutex()
    private val reportLock=Mutex()
    private var suppressedReports:Set<String> = emptySet()
    private var quietAttempted = false
    private var quietFailed = false
    private var quietJob:Job?=null
    private fun requested():OnlinePrivacyRequest = account?.let {policies.onlineRequest(it,mutable.value.saved.desiredStatus(),client.privacyCapabilities)} ?: OnlinePrivacyRequest()
    private fun journalRequest(journal:PrivacyJournal)=journal.online ?: OnlinePrivacyRequest(restrictedUsers=journal.target)
    private fun effectiveSelection(saved: GhostSaved, peer: Long): GhostSaved {
        if (saved.enabled) return saved
        val records = policies.settings.value
        val override = account?.let { records[GhostPolicyScope.Account(it)]?.contacts?.get(peer.toString()) }
        return if ((override?.contactEnabled ?: records[GhostPolicyScope.Global]?.master) == true)
            saved.copy(enabled = true) else saved
    }

    private fun mayReportRead(identity: AccountId, peer: Long, origin: ReadReportOrigin): Boolean {
        val current = mutable.value
        return identity == account && current.authenticated && current.initialized && peer >= 0L &&
            policies.allowsReadReporting(identity, peer.takeIf { it > 0L }?.let { CoreUserId(identity, it.toString()) }, origin,
                client.privacyCapabilities, effectiveSelection(current.saved, peer).let { it.contacts[peer]?.readReporting?.takeIf { _ -> it.enabled } })
    }

    init {
        client.installReportPolicy {identity,peer,feature,target,protected ->
            reportLock.withLock {
                val current=mutable.value
                val started=generation
                if(identity!=account || !current.authenticated || !current.initialized || peer<0L ||
                    feature !in setOf(PrivacyCapability.StoryViewReporting,PrivacyCapability.MediaConsumptionReporting,PrivacyCapability.MediaViewingActivity) ||
                    target.isEmpty() || target.length>256) return@withLock PrivacyReportDecision.Block
                if(feature !in client.privacyCapabilities || client.capabilitySupport[feature]==PrivacySupport.Unsupported)return@withLock PrivacyReportDecision.Allow
                // Shared ledger covers overlaps between consumption/viewing capabilities too.
                val wasSuppressed=target in suppressedReports
                val contact=peer.takeIf {it>0L}?.let {CoreUserId(identity,it.toString())}
                val selection = effectiveSelection(current.saved, peer)
                val legacy=selection.contacts[peer]?.takeIf {selection.enabled}?.let {when(feature){
                    PrivacyCapability.StoryViewReporting->it.storyViews
                    PrivacyCapability.MediaConsumptionReporting->it.mediaConsumption
                    PrivacyCapability.MediaViewingActivity->it.mediaViewing
                    else->null
                }}
                val suppress=wasSuppressed || policies.suppresses(identity,contact,feature,client.privacyCapabilities,legacy)
                if(!suppress)return@withLock PrivacyReportDecision.Allow
                if(protected)return@withLock PrivacyReportDecision.Block
                if(wasSuppressed)return@withLock PrivacyReportDecision.Suppress
                if(suppressedReports.size>=10000)return@withLock PrivacyReportDecision.Block
                val next=suppressedReports+target
                try {
                    withContext(NonCancellable) {
                        store.saveSuppressedReports(identity,next)
                        if(identity==account && started==generation)suppressedReports=next
                    }
                    currentCoroutineContext().ensureActive()
                    if(identity!=account || started!=generation)return@withLock PrivacyReportDecision.Block
                    PrivacyReportDecision.Suppress
                } catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){PrivacyReportDecision.Block}
            }
        }
        client.installOnlinePolicy {identity ->
            val state=mutable.value
            if (identity != account || !state.initialized) false else {
                val desired = requested()
                val applied = state.saved.journal.applied
                val previous = journalRequest(state.saved.journal)
                when {
                    !desired.managed -> state.saved.journal.pending == null && (applied == null || !previous.restrictAll)
                    // This is an account-wide signal. A per-contact exception only changes provider rules.
                    desired.restrictAll -> false
                    else -> state.confirmed && state.requestedOnline == desired
                }
            }
        }
        client.installActionPolicy { identity, peer, action ->
            val current = mutable.value
            if (action == GhostActivity.Cancel) true
            else if (identity != account ||
                !current.authenticated || !current.initialized || peer < 0L) false
            else policies.allows(identity, peer.takeIf { it > 0L }?.let { CoreUserId(identity, it.toString()) },
                action, client.privacyCapabilities, effectiveSelection(current.saved, peer).contactOverride(peer, action))
        }
        client.installReadPolicy { identity, peer -> mayReportRead(identity, peer, ReadReportOrigin.Automatic) }
        client.installReadInteractionPolicy(::mayReportRead)
        scope.launch {
            authentication.state.map { it.step == AuthStep.Ready }.distinctUntilChanged().collectLatest { ready ->
                generation++; account = null; currentRules = null; contactVersions.clear(); contactCache.clear(); contactPublication = null; contactRevision = 0
                rulesRevision = 0
                suppressedReports=emptySet()
                quietJob?.cancel(); quietJob = null; quietAttempted = false; quietFailed = false
                mutable.value = GhostState(authenticated = ready, busy = ready, operation = if (ready) GhostOperation.Loading else GhostOperation.Idle,
                    privacyCapabilities = client.privacyCapabilities,capabilitySupport=client.capabilitySupport)
                if (!ready) return@collectLatest
                coroutineScope {
                    sessionScope = this
                    try {
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            client.events.collect { event -> when (event) {
                                is GhostEvent.Rules -> {
                                    rulesRevision++
                                    val changed = currentRules != event.rules
                                    currentRules = event.rules
                                    if (changed && !mutable.value.busy) reconcileDisplay()
                                }
                                is GhostEvent.Contact -> {
                                    contactRevision++; contactVersions[event.contact.id] = contactRevision
                                    val changed = if (event.present) contactCache.put(event.contact.id, event.contact) != event.contact
                                        else contactCache.remove(event.contact.id) != null
                                    if (changed && contactPublication?.isActive != true) contactPublication = launch {
                                        yield()
                                        val contacts = contactCache.values.sortedBy { it.name.lowercase() }
                                        mutable.update { it.copy(contacts = contacts) }
                                        if (!mutable.value.busy) reconcileDisplay() // Contact/Premium predicates can change effective privacy.
                                    }
                                }
                            } }
                        }
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            client.reconnects.conflate().collect {
                                state.first { !it.busy }
                                operation(requireInitialized = false, kind = GhostOperation.Loading) {
                                    if (!state.value.initialized) initialize()
                                    else {
                                        client.refreshActivityPolicy()
                                        if (quietFailed) { quietAttempted = false; quietFailed = false }
                                        if (PrivacyCapability.LastSeenAndOnline in client.privacyCapabilities) {
                                            mutable.update { it.copy(confirmed = false) }
                                            readRules()
                                            reconcilePending(requireNotNull(account))
                                            syncGlobalOnline()
                                        }
                                        if (!state.value.contactsLoaded) {
                                            val contacts = clientContacts()
                                            mutable.update { it.copy(contacts = contacts, contactsLoaded = true) }
                                        }
                                    }
                                }
                            }
                        }
                        initialize()
                        launch { policies.settings.collect { client.refreshActivityPolicy(); if (!mutable.value.busy) reconcileDisplay() } }
                        awaitCancellation()
                    } finally { sessionScope = null }
                }
            }
        }
    }
    private suspend fun initialize() {
        try {
            val id = AccountId(client.providerId, client.accountId().also { check(it > 0) }.toString())
            currentCoroutineContext().ensureActive(); account = id
            val saved = store.loadSelection(id)
            reportLock.withLock {
                val reports=store.loadSuppressedReports(id)
                require(reports.size<=10000 && reports.all {it.length in 1..256})
                currentCoroutineContext().ensureActive();suppressedReports=reports
            }
            policies.prepare(id)
            currentCoroutineContext().ensureActive()
            mutable.update { it.copy(saved = saved, initialized = true, accountId = id,
                globalEnabled = policies.settings.value[GhostPolicyScope.Global]?.master) }
            client.refreshActivityPolicy()
            try { val contacts = clientContacts(); mutable.update { it.copy(contacts = contacts, contactsLoaded = true) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(error = "Unable to load Telegram contacts. Refresh to retry.") } }
            try {
                if (PrivacyCapability.LastSeenAndOnline in client.privacyCapabilities) {
                    readRules(); reconcilePending(id); syncGlobalOnline()
                }
                reconcileDisplay()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(error = "Unable to read Telegram privacy rules. Local controls remain separate.", serverError = "Failed to refresh Telegram privacy.", confirmed = false) } }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { mutable.update { it.copy(error = "Private preferences could not be loaded. Outgoing private-chat indicators are paused. Refresh to retry.") } }
        finally { mutable.update { it.copy(busy = false, operation = GhostOperation.Idle) } }
    }
    private suspend fun readRules(): List<PrivacyRule> {
        val before = rulesRevision
        val identity=account ?: error("Account unavailable")
        val fetched = client.rules(identity); currentCoroutineContext().ensureActive()
        check(identity==account)
        if (before == rulesRevision || currentRules == null) currentRules = fetched
        mutable.update { it.copy(serverError = null) }
        return currentRules ?: fetched
    }
    private fun excludesRequested(rules: List<PrivacyRule>, users: Set<Long>) = users.all { id ->
        visibilityDecision(rules, id, if (mutable.value.contactsLoaded) id in contactCache else null, contactCache[id]?.premium) == VisibilityDecision.Restricted
    }
    private suspend fun clientContacts(): List<GhostContact> {
        val before = contactRevision
        val remote = client.contacts(); currentCoroutineContext().ensureActive()
        val merged = (remote.filter { (contactVersions[it.id] ?: 0) <= before } +
            contactCache.values.filter { (contactVersions[it.id] ?: 0) > before }).distinctBy { it.id }.sortedBy { it.name.lowercase() }
        contactCache.clear(); merged.forEach { contactCache[it.id] = it }
        return merged
    }
    private fun reconcileDisplay() {
        val state = mutable.value
        val rules = currentRules
        val journal = state.saved.journal
        val identity = account
        val accountScope = identity?.let { GhostPolicyScope.Account(it) }
        val records = policies.settings.value
        val global = records[GhostPolicyScope.Global]
        val scopePolicies = if (identity == null) emptyMap() else listOf(
            GhostPolicyScope.Global, GhostPolicyScope.Provider(identity.providerId), GhostPolicyScope.Account(identity)
        ).associateWith { records[it]?.policy ?: GhostPolicy() }
        val contactPolicies = accountScope?.let { records[it]?.contacts }.orEmpty().mapNotNull { (id, policy) ->
            id.toLongOrNull()?.let { it to policy }
        }.toMap()
        val accountSuppression = if (identity == null) emptySet() else client.privacyCapabilities.filterTo(mutableSetOf()) { feature ->
            feature != PrivacyCapability.LastSeenAndOnline && policies.suppresses(identity, null, feature, client.privacyCapabilities)
        }
        val requested=requested()
        val activity = if (!state.initialized || identity == null) emptyMap() else state.saved.contacts.keys.associateWith { id ->
            val selection = effectiveSelection(state.saved, id)
            val contact = CoreUserId(identity, id.toString())
            val suppressed = listOf(GhostActivity.Typing, GhostActivity.RecordingVoice, GhostActivity.Uploading).mapNotNull { activity ->
                val feature = requireNotNull(activity.capability)
                feature.takeIf {
                    policies.suppresses(identity, contact, feature, client.privacyCapabilities, selection.contactOverride(id, activity))
                }
            }.toSet()
            val reads=if(policies.allowsReadReporting(identity, contact, ReadReportOrigin.Automatic, client.privacyCapabilities,
                selection.contacts[id]?.readReporting?.takeIf {selection.enabled}))suppressed else suppressed+PrivacyCapability.ReadReporting
            reads+listOf(PrivacyCapability.StoryViewReporting,PrivacyCapability.MediaConsumptionReporting,PrivacyCapability.MediaViewingActivity).filter {feature ->
                val legacy=selection.contacts[id]?.takeIf {selection.enabled}?.let {when(feature){PrivacyCapability.StoryViewReporting->it.storyViews;PrivacyCapability.MediaConsumptionReporting->it.mediaConsumption;else->it.mediaViewing}}
                policies.suppresses(identity,contact,feature,client.privacyCapabilities,legacy)
            }
        }
        val conflict = (journal.applied != null && rules != null && rules != journal.applied) ||
            (journal.pending != null && rules != null && rules != journal.pending.before && rules != journal.pending.after)
        val supported=PrivacyCapability.LastSeenAndOnline in client.privacyCapabilities
        val confirmed=supported && state.serverError==null && !conflict && journal.pending==null && journalRequest(journal)==requested &&
            rules!=null && client.statusRulesMatch(journal.applied ?: rules,rules,requested)
        mutable.value = state.copy(serverLoaded = rules != null, conflict = conflict, suppressedActivity = activity,
            requestedOnline=requested,confirmedRules=rules,accountId=identity,
            configuredSuppression = if (identity == null) emptySet() else client.privacyCapabilities.filterTo(mutableSetOf()) { policies.configured(identity, it) },
            scopePolicies = scopePolicies, contactPolicies = contactPolicies, accountSuppression = accountSuppression,
            globalEnabled = global?.master, readMode = global?.readMode ?: GhostReadMode.AfterSending,
            onlineOverrides=policies.settings.value.mapValues {it.value.policy.online},onlineStatus=when {
                !supported->CapabilityStatus.Unsupported
                state.operation==GhostOperation.Applying->CapabilityStatus.Applying
                state.serverError!=null || conflict->CapabilityStatus.Failed
                !confirmed->CapabilityStatus.Disabled
                requested.managed->CapabilityStatus.Enabled
                else->CapabilityStatus.Disabled
            },confirmed=confirmed,
            visibility = state.saved.contacts.keys.associateWith { id ->
                if (rules == null) CapabilityStatus.Unsupported else when (visibilityDecision(rules, id,
                    if (state.contactsLoaded) id in contactCache else null, contactCache[id]?.premium)) {
                    VisibilityDecision.Restricted -> CapabilityStatus.Enabled
                    VisibilityDecision.Allowed -> CapabilityStatus.Disabled
                    VisibilityDecision.Unknown -> CapabilityStatus.Unsupported
                }
            })
        client.refreshPresence()
        if (identity != null && supported && state.initialized && requested.managed && !quietAttempted) {
            val started = generation
            quietAttempted = true
            quietJob=sessionScope?.launch {
                try {client.quietOnline(identity)} catch(cancelled:CancellationException){throw cancelled}
                catch (_: Exception) {
                    if (account == identity && generation == started && requested().managed) {
                        quietFailed = true
                        mutable.update { it.copy(error = "Unable to confirm this client's offline hint. Server privacy remains separately verified.") }
                    }
                }
            }
        } else if (!requested.managed && quietAttempted) {
            quietJob?.cancel(); quietJob = null; quietAttempted = false; quietFailed = false
        }
    }
    private suspend fun persist(saved: GhostSaved) {
        val id = account ?: return
        if (saved == mutable.value.saved) return
        store.saveSelection(id, saved); currentCoroutineContext().ensureActive()
        mutable.update { it.copy(saved = saved) }
        client.refreshActivityPolicy()
    }
    private fun operation(requireInitialized: Boolean = true, kind: GhostOperation = GhostOperation.Saving, block: suspend () -> Unit) {
        if (!mutable.value.authenticated || mutable.value.busy || (requireInitialized && !mutable.value.initialized) || !requests.tryLock()) return
        val currentScope = sessionScope
        if (currentScope == null) { requests.unlock(); return }
        mutable.update { it.copy(busy = true, operation = kind, error = null,
            confirmed = kind != GhostOperation.Applying && it.confirmed,
            onlineStatus = if (kind == GhostOperation.Applying && PrivacyCapability.LastSeenAndOnline in client.privacyCapabilities)
                CapabilityStatus.Applying else it.onlineStatus) }
        val operationGeneration=generation
        currentScope.launch(start=CoroutineStart.UNDISPATCHED) {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if(generation==operationGeneration)mutable.update { it.copy(error = "Privacy request failed. No success is assumed; refresh before retrying.",
                serverError = if (kind != GhostOperation.Saving) "Failed to confirm Telegram privacy. Refresh to retry." else it.serverError, confirmed = false) } }
            finally { if(generation==operationGeneration){mutable.update { it.copy(busy = false, operation = GhostOperation.Idle) }; reconcileDisplay()}; requests.unlock() }
        }
    }
    override fun enabled(value: Boolean) = operation { persist(mutable.value.saved.copy(enabled = value)) }
    override fun globalEnabled(value: Boolean) = operation {
        policies.setMaster(value)
        mutable.update { it.copy(globalEnabled = value, confirmed = false) }
        client.refreshActivityPolicy()
        syncGlobalOnline()
    }
    override fun editConversation(contact: CoreUserId, edit: ConversationGhostEdit) = operation {
        val identity = account ?: return@operation
        val id = contact.remoteId.toLongOrNull() ?: return@operation
        if (contact.accountId != identity || id <= 0L || id.toString() != contact.remoteId ||
            contact.remoteId == identity.accountKey) return@operation
        val saved = mutable.value.saved
        val current = policies.settings.value[GhostPolicyScope.Account(identity)]?.contacts?.get(contact.remoteId)
            ?: GhostPolicy()
        val next = when (edit) {
            is ConversationGhostEdit.Enabled -> current.copy(contactEnabled = edit.value)
            is ConversationGhostEdit.Hide -> {
                if (edit.feature !in client.privacyCapabilities ||
                    client.capabilitySupport[edit.feature] == PrivacySupport.Unsupported) return@operation
                current.withValue(edit.feature, edit.value)
            }
            is ConversationGhostEdit.ReadMode -> current.copy(contactReadMode = edit.mode)
        }
        if (id !in saved.contacts) {
            if (saved.contacts.size >= 1000) {
                mutable.update { it.copy(error = "Contact exception limit reached.") }
                return@operation
            }
            // One serialized operation so the first edit cannot race contact registration.
            val neutral = ContactPrivacy(inheritedActivity = setOf(PrivacyCapability.Typing,
                PrivacyCapability.Recording, PrivacyCapability.UploadActivity))
            persist(saved.copy(contacts = saved.contacts + (id to neutral)))
        }
        val before = requested()
        policies.setContact(contact, next)
        client.refreshActivityPolicy()
        if (before != requested()) syncGlobalOnline(contactChange = true)
    }

    override fun readMode(mode: GhostReadMode) = operation { policies.setReadMode(mode) }

    private suspend fun syncGlobalOnline(contactChange: Boolean = false) {
        val records = policies.settings.value
        val identity = account ?: return
        if (PrivacyCapability.LastSeenAndOnline !in client.privacyCapabilities) return
        val hasContactMode = records[GhostPolicyScope.Account(identity)]?.contacts?.values
            ?.any { it.contactEnabled != null } == true
        if (!contactChange && !hasContactMode && records[GhostPolicyScope.Global]?.master == null) return
        val journal = mutable.value.saved.journal
        val desired = requested()
        if (journal.pending == null && journalRequest(journal) != desired) {
            mutable.update { it.copy(confirmed = false, onlineStatus = CapabilityStatus.Applying) }
            updateStatus(false)
        }
    }
    override fun onlinePolicy(scope:GhostPolicyScope,value:Boolean?)=operation {
        val identity=account ?: return@operation
        if(PrivacyCapability.LastSeenAndOnline !in client.privacyCapabilities)return@operation
        require(when(scope){GhostPolicyScope.Global->true;is GhostPolicyScope.Provider->scope.id==identity.providerId;is GhostPolicyScope.Account->scope.id==identity})
        policies.setOnline(scope,value)
        if (scope == GhostPolicyScope.Global) syncGlobalOnline()
    }
    override fun onlineContact(userId:Long,value:Boolean?)=operation {
        val identity=account ?: return@operation
        val saved = mutable.value.saved
        val contact = saved.contacts[userId] ?: return@operation
        if(PrivacyCapability.LastSeenAndOnline !in client.privacyCapabilities)return@operation
        if (value == null && contact.status) persist(saved.copy(contacts = saved.contacts + (userId to contact.copy(status = false))))
        policies.setContactOnline(CoreUserId(identity,userId.toString()),value)
        syncGlobalOnline()
    }
    override fun localPolicy(scope: GhostPolicyScope, feature: PrivacyCapability, value: Boolean?) = operation {
        val identity = account ?: return@operation
        if (feature == PrivacyCapability.LastSeenAndOnline || feature !in client.privacyCapabilities ||
            client.capabilitySupport[feature] == PrivacySupport.Unsupported) return@operation
        require(scope == GhostPolicyScope.Global || scope == GhostPolicyScope.Provider(identity.providerId) || scope == GhostPolicyScope.Account(identity))
        policies.setFeature(scope, feature, value)
    }
    override fun contactPolicy(userId: Long, feature: PrivacyCapability, value: Boolean?) = operation {
        val identity = account ?: return@operation
        val saved = mutable.value.saved
        val contact = saved.contacts[userId] ?: return@operation
        if (feature == PrivacyCapability.LastSeenAndOnline || feature !in client.privacyCapabilities ||
            client.capabilitySupport[feature] == PrivacySupport.Unsupported) return@operation
        val scoped = policies.settings.value[GhostPolicyScope.Account(identity)]?.contacts?.get(userId.toString())?.value(feature) != null
        if (!scoped || value == null) persist(saved.copy(contacts = saved.contacts + (userId to contact.withOverride(feature, value))))
        if (scoped) policies.setContactFeature(CoreUserId(identity, userId.toString()), feature, value)
    }
    override fun select(userId: Long) = selectContacts(setOf(userId))
    override fun selectContacts(userIds: Set<Long>) = operation {
        val saved = mutable.value.saved
        val additions = mutable.value.contacts.asSequence().map { it.id }
            .filter { it in userIds && it !in saved.contacts }.take(1000 - saved.contacts.size)
            .associateWith {
                if (policies.settings.value[GhostPolicyScope.Global]?.master != null)
                    ContactPrivacy(inheritedActivity = setOf(PrivacyCapability.Typing, PrivacyCapability.Recording, PrivacyCapability.UploadActivity))
                else ContactPrivacy(uploading = false)
            }
        if (additions.isNotEmpty()) persist(saved.copy(contacts = saved.contacts + additions))
    }
    override fun remove(userId: Long) = operation {
        account?.let { policies.setContact(CoreUserId(it, userId.toString()), null) }
        persist(mutable.value.saved.copy(contacts = mutable.value.saved.contacts - userId))
        syncGlobalOnline()
    }
    override fun policy(userId: Long, value: ContactPrivacy) = operation {
        if (userId !in mutable.value.saved.contacts) return@operation
        if(mutable.value.saved.contacts[userId]?.status!=value.status)account?.let {policies.setContactOnline(CoreUserId(it,userId.toString()),null)}
        persist(mutable.value.saved.copy(contacts = mutable.value.saved.contacts + (userId to value)))
    }
    override fun refresh() = operation(requireInitialized = false, kind = GhostOperation.Loading) {
        if (quietFailed) { quietAttempted = false; quietFailed = false }
        if (!mutable.value.initialized) initialize()
        else {
            // Contact refresh failure must not prevent a separate server-privacy refresh.
            try { val contacts = clientContacts(); mutable.update { it.copy(contacts = contacts, contactsLoaded = true) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(error = "Failed to refresh contacts; privacy rules are checked separately.") } }
            if (PrivacyCapability.LastSeenAndOnline in client.privacyCapabilities) {
                readRules()
                reconcilePending(requireNotNull(account))
                syncGlobalOnline()
            }
        }
    }
    private suspend fun reconcilePending(id: AccountId) {
        val saved = mutable.value.saved
        val pending = saved.journal.pending ?: return
        val actual = currentRules ?: return
        val restoring=pending.restoring || (pending.online==null && pending.target.isEmpty())
        val journal = when {
            actual == pending.after || (!restoring && client.statusRulesMatch(pending.after,actual,pending.online ?: OnlinePrivacyRequest(restrictedUsers=pending.target))) ->
                if(restoring)PrivacyJournal() else saved.journal.copy(applied = actual, target = pending.target, pending = null,online=pending.online)
            actual == pending.before -> if(saved.journal.applied==null)PrivacyJournal() else saved.journal.copy(pending = null)
            else -> { mutable.update { it.copy(conflict = true, confirmed = false) }; return }
        }
        store.saveSelection(id, saved.copy(journal = journal)); currentCoroutineContext().ensureActive()
        mutable.update { it.copy(saved = saved.copy(journal = journal)) }
    }
    override fun applyPrivacy() = applyStatus(false)
    override fun restorePrivacy() = applyStatus(true)
    private fun applyStatus(restore:Boolean) = operation(kind = GhostOperation.Applying) { updateStatus(restore) }
    private suspend fun updateStatus(restore: Boolean) {
        if(PrivacyCapability.LastSeenAndOnline !in client.privacyCapabilities){mutable.update {it.copy(error="This provider does not support Last Seen & Online controls.")};return}
        val id = account ?: return
        val observed = readRules()
        reconcilePending(id)
        val saved = mutable.value.saved
        val journal = saved.journal
        if (journal.pending != null || (journal.applied != null && journal.applied != observed)) {
            mutable.update { it.copy(conflict = true, confirmed = false, error = "Telegram rules changed. No rules were overwritten. Review the current rules before continuing.") }; return
        }
        // A baseline without a confirmed managed write owns nothing. Rebase a failed
        // first attempt on current rules, never on a stale pre-failure snapshot.
        val baseline = journal.baseline?.takeIf {journal.applied!=null} ?: observed
        val desired=if(restore)OnlinePrivacyRequest() else requested()
        val proposed = try {if(!desired.managed || (!desired.restrictAll && desired.allowedUsers.isEmpty() && excludesRequested(baseline,desired.restrictedUsers)))baseline else client.statusRules(baseline,desired)} catch (_: IllegalArgumentException) {
            mutable.update { it.copy(error = "Telegram's 1,000 user-exception limit would be exceeded.") }; return
        }
        if (proposed != observed) {
            val restoring= !desired.managed
            val attempt = PrivacyAttempt(observed, proposed, desired.restrictedUsers,desired,restoring)
            persist(saved.copy(journal = journal.copy(baseline = baseline, pending = attempt)))
            // Recheck the most recently received update before replacing this account-wide setting.
            if (readRules() != observed) { mutable.update { it.copy(conflict = true, confirmed = false,error="Privacy changed before apply. No rules were overwritten.") }; return }
            client.setRules(id,proposed)
            val confirmed = readRules()
            if ((restoring && confirmed!=proposed) || (!restoring && !client.statusRulesMatch(proposed,confirmed,desired))) {
                mutable.update { it.copy(conflict = true, confirmed = false, error = "Telegram privacy changes could not be confirmed. Refresh to review.") }; return
            }
        }
        val applied = currentRules ?: observed
        val next = if (!desired.managed) PrivacyJournal() else PrivacyJournal(baseline, applied, desired.restrictedUsers,online=desired)
        persist(mutable.value.saved.copy(journal = next))
    }
    override fun useCurrentRules() = operation(kind = GhostOperation.Loading) {
        // Explicit conflict recovery keeps all current server rules. It never guesses ownership of exceptions.
        val observed = readRules()
        val desired = requested()
        val keep = if (policies.settings.value[GhostPolicyScope.Global]?.master == true && desired.managed) {
            // Remember this explicit choice so startup does not reapply a rejected change.
            PrivacyJournal(baseline = observed, applied = observed, target = desired.restrictedUsers, online = desired)
        } else PrivacyJournal()
        persist(mutable.value.saved.copy(journal = keep))
        mutable.update { it.copy(error = "Current Telegram rules kept. Existing exclusions remain; Apply only adds your selected exclusions.") }
    }
    override fun sendAction(chatId: Long, action: GhostActivity) {
        if (!mutable.value.authenticated || !mutable.value.initialized) return
        val identity = account ?: return
        sessionScope?.launch { try { client.chatAction(identity, chatId, action) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {} }
    }
    override fun update(contactId: Long, preferences: GhostPreferences) { if (!mutable.value.authenticated) demo.update(contactId, preferences) }
}

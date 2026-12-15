package com.vector.core.ghost

import com.vector.core.profile.ProfilePhoto
import com.vector.core.identity.AccountId
import com.vector.core.identity.ProviderId
import kotlinx.coroutines.flow.Flow

data class GhostContact(val id: Long, val name: String, val username: String? = null, val photo: ProfilePhoto? = null, val premium: Boolean = false) {
    override fun toString() = "GhostContact([redacted])"
}
data class ContactPrivacy(val typing: Boolean = true, val recording: Boolean = true, val status: Boolean = false,
    val uploading: Boolean? = null, val legacyRecordingUploads: Boolean? = null, val readReporting: Boolean? = null,
    val storyViews:Boolean?=null,val mediaConsumption:Boolean?=null,val mediaViewing:Boolean?=null,
    val inheritedActivity: Set<PrivacyCapability> = emptySet()) {
    fun overrideFor(feature: PrivacyCapability): Boolean? {
        if (feature in inheritedActivity) return null
        return when (feature) {
            PrivacyCapability.Typing -> typing
            PrivacyCapability.Recording -> recording
            PrivacyCapability.UploadActivity -> uploading
            PrivacyCapability.ReadReporting -> readReporting
            PrivacyCapability.LastSeenAndOnline -> true.takeIf { status }
            PrivacyCapability.StoryViewReporting -> storyViews
            PrivacyCapability.MediaConsumptionReporting -> mediaConsumption
            PrivacyCapability.MediaViewingActivity -> mediaViewing
        }
    }

    internal fun withOverride(feature: PrivacyCapability, value: Boolean?): ContactPrivacy {
        val next = when (feature) {
            PrivacyCapability.Typing -> copy(typing = value ?: typing)
            PrivacyCapability.Recording -> copy(recording = value ?: recording, legacyRecordingUploads = legacyRecordingUploads ?: recording)
            PrivacyCapability.UploadActivity -> copy(uploading = value)
            PrivacyCapability.ReadReporting -> return copy(readReporting = value)
            PrivacyCapability.StoryViewReporting -> return copy(storyViews = value)
            PrivacyCapability.MediaConsumptionReporting -> return copy(mediaConsumption = value)
            PrivacyCapability.MediaViewingActivity -> return copy(mediaViewing = value)
            PrivacyCapability.LastSeenAndOnline -> return copy(status = value == true)
        }
        return next.copy(inheritedActivity = if (value == null) inheritedActivity + feature else inheritedActivity - feature)
    }
}
sealed interface PrivacyRule {
    data class DenyUsers(val ids: Set<Long>) : PrivacyRule { override fun toString() = "DenyUsers([redacted])" }
    data class AllowUsers(val ids: Set<Long>) : PrivacyRule { override fun toString() = "AllowUsers([redacted])" }
    data class Other(val json: String, val userCount: Int = 0, val predicate: PrivacyPredicate? = null) : PrivacyRule {
        override fun toString() = "PrivacyRule([redacted])"
    }
}
enum class PrivacyPredicate { DenyAll, AllowAll, AllowContacts, DenyContacts, AllowPremium, AllowBots, DenyBots }
data class OnlinePrivacyRequest(val restrictAll: Boolean=false,val restrictedUsers:Set<Long> = emptySet(),val allowedUsers:Set<Long> = emptySet()) {
    init {require((restrictedUsers+allowedUsers).all {it>0});require(restrictedUsers.intersect(allowedUsers).isEmpty())}
    val managed get()=restrictAll || restrictedUsers.isNotEmpty() || allowedUsers.isNotEmpty()
    override fun toString()="OnlinePrivacyRequest([redacted])"
}
data class PrivacyAttempt(val before: List<PrivacyRule>, val after: List<PrivacyRule>, val target: Set<Long>,
    val online:OnlinePrivacyRequest?=null,val restoring:Boolean=false)
data class PrivacyJournal(val baseline: List<PrivacyRule>? = null, val applied: List<PrivacyRule>? = null,
    val target: Set<Long> = emptySet(), val pending: PrivacyAttempt? = null, val online:OnlinePrivacyRequest?=null)
data class GhostSaved(val enabled: Boolean = false, val contacts: Map<Long, ContactPrivacy> = emptyMap(), val journal: PrivacyJournal = PrivacyJournal()) {
    override fun toString() = "GhostSaved([redacted])"
    // The local indicator switch has no authority over an account-wide Telegram privacy setting.
    fun desiredStatus() = contacts.filterValues { it.status }.keys
}
enum class CapabilityStatus { Enabled, Disabled, Applying, Failed, Unsupported }
enum class GhostOperation { Idle, Loading, Saving, Applying }
data class GhostState(val authenticated: Boolean = false, val initialized: Boolean = false, val busy: Boolean = false,
    val contacts: List<GhostContact> = emptyList(), val saved: GhostSaved = GhostSaved(),
    val serverLoaded: Boolean = false, val confirmed: Boolean = false, val conflict: Boolean = false, val error: String? = null,
    val operation: GhostOperation = GhostOperation.Idle, val serverError: String? = null, val contactsLoaded: Boolean = false,
    val visibility: Map<Long, CapabilityStatus> = emptyMap(),
    val privacyCapabilities: Set<PrivacyCapability> = emptySet(),
    val suppressedActivity: Map<Long, Set<PrivacyCapability>> = emptyMap(),
    val requestedOnline:OnlinePrivacyRequest = OnlinePrivacyRequest(),
    val confirmedRules:List<PrivacyRule>?=null, val onlineStatus:CapabilityStatus=CapabilityStatus.Unsupported,
    val accountId:AccountId?=null,val onlineOverrides:Map<GhostPolicyScope,Boolean?> = emptyMap(),
    val capabilitySupport:Map<PrivacyCapability,PrivacySupport> = emptyMap(),
    val scopePolicies: Map<GhostPolicyScope, GhostPolicy> = emptyMap(),
    val contactPolicies: Map<Long, GhostPolicy> = emptyMap(),
    val configuredSuppression: Set<PrivacyCapability> = emptySet(),
    val accountSuppression: Set<PrivacyCapability> = emptySet(),
    val globalEnabled: Boolean? = null, val readMode: GhostReadMode = GhostReadMode.AfterSending) {
    override fun toString() = "GhostState(authenticated=$authenticated, initialized=$initialized, busy=$busy, confirmed=$confirmed, conflict=$conflict)"
}
fun GhostState.localFilter(userId: Long, recording: Boolean = false): CapabilityStatus =
    localFilter(userId, if (recording) PrivacyCapability.Recording else PrivacyCapability.Typing)

fun GhostState.localFilter(userId: Long, feature: PrivacyCapability): CapabilityStatus = when {
    feature !in privacyCapabilities -> CapabilityStatus.Unsupported
    !initialized -> if (error != null) CapabilityStatus.Failed else CapabilityStatus.Applying
    busy && operation == GhostOperation.Saving -> CapabilityStatus.Applying
    feature in suppressedActivity[userId].orEmpty() -> CapabilityStatus.Enabled
    else -> CapabilityStatus.Disabled
}
fun GhostState.serverFilter(userId: Long): CapabilityStatus = when {
    PrivacyCapability.LastSeenAndOnline !in privacyCapabilities -> CapabilityStatus.Unsupported
    busy && operation == GhostOperation.Applying -> CapabilityStatus.Applying
    serverError != null || conflict -> CapabilityStatus.Failed
    !serverLoaded -> CapabilityStatus.Unsupported
    else -> visibility[userId] ?: CapabilityStatus.Unsupported
}
interface GhostStore : GhostPolicyStore {
    suspend fun loadSuppressedReports(account:AccountId):Set<String> = emptySet()
    suspend fun saveSuppressedReports(account:AccountId,targets:Set<String>) {error("This store does not support durable report suppression")}
    suspend fun loadSelection(accountId: AccountId): GhostSaved
    suspend fun saveSelection(accountId: AccountId, value: GhostSaved)
}
sealed interface GhostEvent {
    data class Rules(val rules: List<PrivacyRule>) : GhostEvent
    data class Contact(val contact: GhostContact, val present: Boolean) : GhostEvent
}
interface GhostClient {
    val providerId: ProviderId
    val privacyCapabilities: Set<PrivacyCapability>
    val capabilitySupport:Map<PrivacyCapability,PrivacySupport> get()=PrivacyCapability.entries.associateWith {if(it in privacyCapabilities)PrivacySupport.Supported else PrivacySupport.Unsupported}
    val events: Flow<GhostEvent>
    val reconnects: Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()
    suspend fun accountId(): Long
    suspend fun contacts(): List<GhostContact>
    suspend fun rules(): List<PrivacyRule>
    suspend fun setRules(rules: List<PrivacyRule>)
    suspend fun rules(account:AccountId):List<PrivacyRule> {check(account.providerId==providerId && account.accountKey==accountId().toString());return rules()}
    suspend fun setRules(account:AccountId,rules:List<PrivacyRule>) {check(account.providerId==providerId && account.accountKey==accountId().toString());setRules(rules)}
    /** Provider translates a requested policy; DefaultCore never constructs provider-specific defaults. */
    fun statusRules(baseline:List<PrivacyRule>,request:OnlinePrivacyRequest):List<PrivacyRule> {
        require(!request.restrictAll && request.allowedUsers.isEmpty()) {"Provider does not implement global online privacy"}
        return statusExceptions(baseline,request.restrictedUsers)
    }
    fun statusRulesMatch(expected:List<PrivacyRule>,actual:List<PrivacyRule>,request:OnlinePrivacyRequest):Boolean =
        !request.restrictAll && request.allowedUsers.isEmpty() && excludesUsers(actual,request.restrictedUsers) &&
            preservesOtherUsers(expected,actual,request.restrictedUsers)
    fun installOnlinePolicy(policy:(AccountId)->Boolean) {}
    suspend fun quietOnline(account:AccountId) {}
    suspend fun chatAction(account: AccountId, chatId: Long, action: GhostActivity): Boolean
    /** peerId: >0 private user, 0 group/channel, -1 unresolved. Cancel always clears activity. */
    fun installActionPolicy(policy: (AccountId, Long, GhostActivity) -> Boolean)
    fun installReadPolicy(policy: (AccountId, Long) -> Boolean) {}
    fun installReadInteractionPolicy(policy: (AccountId, Long, ReadReportOrigin) -> Boolean) {}
    fun refreshActivityPolicy() {}
    fun refreshPresence() {}
    /** Target is an opaque provider identifier, not content. Protected/ephemeral requests
     * must be blocked rather than silently bypassing their required reporting semantics. */
    fun installReportPolicy(policy:suspend (AccountId,Long,PrivacyCapability,String,Boolean)->PrivacyReportDecision) {}
}

/** Old recording preferences also covered upload indicators for recordings. Preserve that intent. */
internal fun GhostSaved.contactOverride(peerId: Long, action: GhostActivity): Boolean? {
    val selected = contacts[peerId]?.takeIf { enabled } ?: return null
    return when (action) {
        GhostActivity.Typing -> selected.overrideFor(PrivacyCapability.Typing)
        GhostActivity.RecordingVoice, GhostActivity.RecordingVideo, GhostActivity.RecordingVideoNote -> selected.overrideFor(PrivacyCapability.Recording)
        GhostActivity.UploadingRecording -> if (PrivacyCapability.UploadActivity in selected.inheritedActivity) null
            else selected.uploading ?: selected.legacyRecordingUploads ?: selected.recording
        GhostActivity.Uploading -> selected.overrideFor(PrivacyCapability.UploadActivity)
        GhostActivity.Cancel -> null
    }
}

/** Adds a first-match exclusion. Never rewrites unrelated allow/deny rules or unknown rule types. */
fun statusExceptions(baseline: List<PrivacyRule>, users: Set<Long>): List<PrivacyRule> {
    require(users.all { it > 0 })
    if (users.isEmpty() || excludesUsers(baseline, users)) return baseline
    val remaining = baseline.mapNotNull { rule -> when (rule) {
        is PrivacyRule.DenyUsers -> (rule.ids - users).takeIf { it.isNotEmpty() }?.let(PrivacyRule::DenyUsers)
        is PrivacyRule.AllowUsers -> (rule.ids - users).takeIf { it.isNotEmpty() }?.let(PrivacyRule::AllowUsers)
        is PrivacyRule.Other -> rule
    } }
    require(users.size + remaining.sumOf { it.userIds().size + if (it is PrivacyRule.Other) it.userCount else 0 } <= 1000) { "Privacy exception limit exceeded" }
    return listOf(PrivacyRule.DenyUsers(users.toSortedSet())) + remaining
}
private fun PrivacyRule.userIds(): Set<Long> = when (this) {
    is PrivacyRule.DenyUsers -> ids
    is PrivacyRule.AllowUsers -> ids
    else -> emptySet()
}
enum class VisibilityDecision { Restricted, Allowed, Unknown }
fun visibilityDecision(rules: List<PrivacyRule>, userId: Long, contact: Boolean? = null, premium: Boolean? = null, bot: Boolean = false): VisibilityDecision {
    for (rule in rules) {
        when (rule) {
            is PrivacyRule.DenyUsers -> if (userId in rule.ids) return VisibilityDecision.Restricted
            is PrivacyRule.AllowUsers -> if (userId in rule.ids) return VisibilityDecision.Allowed
            is PrivacyRule.Other -> when (rule.predicate) {
                PrivacyPredicate.DenyAll -> return VisibilityDecision.Restricted
                PrivacyPredicate.AllowAll -> return VisibilityDecision.Allowed
                PrivacyPredicate.AllowContacts, PrivacyPredicate.DenyContacts -> {
                    if (contact == null) return VisibilityDecision.Unknown
                    if (contact) return if (rule.predicate == PrivacyPredicate.DenyContacts) VisibilityDecision.Restricted else VisibilityDecision.Allowed
                }
                PrivacyPredicate.AllowPremium -> {
                    if (premium == null) return VisibilityDecision.Unknown
                    if (premium) return VisibilityDecision.Allowed
                }
                PrivacyPredicate.AllowBots -> if (bot) return VisibilityDecision.Allowed
                PrivacyPredicate.DenyBots -> if (bot) return VisibilityDecision.Restricted
                null -> return VisibilityDecision.Unknown
            }
        }
    }
    return VisibilityDecision.Restricted
}
fun excludesUsers(rules: List<PrivacyRule>, users: Set<Long>) = users.all { visibilityDecision(rules, it) == VisibilityDecision.Restricted }

/** Accept harmless server normalization, but not lost/added unrelated user exceptions or changed defaults. */
fun preservesOtherUsers(before: List<PrivacyRule>, after: List<PrivacyRule>, selected: Set<Long>): Boolean {
    val beforeIds = before.flatMap { it.userIds() }.toSet() - selected
    val afterIds = after.flatMap { it.userIds() }.toSet() - selected
    if (beforeIds != afterIds) return false
    for (id in beforeIds + 0L) for (contact in listOf(false, true)) for (premium in listOf(false, true)) for (bot in listOf(false, true)) {
        val old = visibilityDecision(before, id, contact, premium, bot)
        val new = visibilityDecision(after, id, contact, premium, bot)
        if (old == VisibilityDecision.Unknown || new == VisibilityDecision.Unknown) return stripSelected(before, selected) == stripSelected(after, selected)
        if (old != new) return false
    }
    return true
}
private fun stripSelected(rules: List<PrivacyRule>, selected: Set<Long>) = rules.mapNotNull { rule -> when (rule) {
    is PrivacyRule.DenyUsers -> (rule.ids - selected).takeIf { it.isNotEmpty() }?.let(PrivacyRule::DenyUsers)
    is PrivacyRule.AllowUsers -> (rule.ids - selected).takeIf { it.isNotEmpty() }?.let(PrivacyRule::AllowUsers)
    is PrivacyRule.Other -> rule
} }

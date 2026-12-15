package com.vector.core.ghost

import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreUserId
import com.vector.core.identity.ProviderId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class PrivacyCapability { Typing, Recording, UploadActivity, ReadReporting, LastSeenAndOnline, StoryViewReporting, MediaConsumptionReporting, MediaViewingActivity }
enum class PrivacySupport { Supported, Unsupported, Unverified }
enum class PrivacyReportDecision { Allow, Suppress, Block }
enum class ReadReportOrigin { Automatic, Explicit, AfterSending, AfterTyping }
enum class GhostReadMode { AfterSending, AfterTyping, Manually;
    fun allows(origin: ReadReportOrigin) = when (origin) {
        ReadReportOrigin.AfterSending -> this != Manually
        ReadReportOrigin.AfterTyping -> this == AfterTyping
        else -> false
    }
}

sealed interface ConversationGhostEdit {
    data class Enabled(val value: Boolean) : ConversationGhostEdit
    data class Hide(val feature: PrivacyCapability, val value: Boolean) : ConversationGhostEdit
    data class ReadMode(val mode: GhostReadMode) : ConversationGhostEdit
}

/** Null means inherit. A false override explicitly allows the activity. */
data class GhostPolicy(
    val typing: Boolean? = null,
    val recording: Boolean? = null,
    val uploading: Boolean? = null,
    val readReporting: Boolean? = null,
    val online: Boolean? = null,
    val storyViews:Boolean?=null, val mediaConsumption:Boolean?=null, val mediaViewing:Boolean?=null,
    val contactEnabled: Boolean? = null, val contactReadMode: GhostReadMode? = null,
) {
    fun value(feature: PrivacyCapability): Boolean? = when (feature) {
        PrivacyCapability.Typing -> typing
        PrivacyCapability.Recording -> recording
        PrivacyCapability.UploadActivity -> uploading
        PrivacyCapability.ReadReporting -> readReporting
        PrivacyCapability.LastSeenAndOnline -> online
        PrivacyCapability.StoryViewReporting -> storyViews
        PrivacyCapability.MediaConsumptionReporting -> mediaConsumption
        PrivacyCapability.MediaViewingActivity -> mediaViewing
    }

    internal fun withValue(feature: PrivacyCapability, value: Boolean?) = when (feature) {
        PrivacyCapability.Typing -> copy(typing = value)
        PrivacyCapability.Recording -> copy(recording = value)
        PrivacyCapability.UploadActivity -> copy(uploading = value)
        PrivacyCapability.ReadReporting -> copy(readReporting = value)
        PrivacyCapability.LastSeenAndOnline -> copy(online = value)
        PrivacyCapability.StoryViewReporting -> copy(storyViews = value)
        PrivacyCapability.MediaConsumptionReporting -> copy(mediaConsumption = value)
        PrivacyCapability.MediaViewingActivity -> copy(mediaViewing = value)
    }
}

enum class GhostActivity(val capability: PrivacyCapability?) {
    Typing(PrivacyCapability.Typing),
    RecordingVoice(PrivacyCapability.Recording),
    RecordingVideo(PrivacyCapability.Recording),
    RecordingVideoNote(PrivacyCapability.Recording),
    Uploading(PrivacyCapability.UploadActivity),
    UploadingRecording(PrivacyCapability.UploadActivity),
    Cancel(null),
}

sealed interface GhostPolicyScope {
    data object Global : GhostPolicyScope
    data class Provider(val id: ProviderId) : GhostPolicyScope
    data class Account(val id: AccountId) : GhostPolicyScope
}

data class GhostPolicyRecord(
    val policy: GhostPolicy = GhostPolicy(),
    val contacts: Map<String, GhostPolicy> = emptyMap(),
    val master: Boolean? = null,
    val readMode: GhostReadMode = GhostReadMode.AfterSending,
) {
    override fun toString() = "GhostPolicyRecord([redacted])"
}

interface GhostPolicyStore {
    suspend fun load(scope: GhostPolicyScope): GhostPolicyRecord
    suspend fun save(scope: GhostPolicyScope, record: GhostPolicyRecord)
}

/** The local policy source shared by all providers. Transport and server privacy rules stay separate. */
class GhostPolicies(private val store: GhostPolicyStore) {
    private val lock = Mutex()
    private val records = MutableStateFlow<Map<GhostPolicyScope, GhostPolicyRecord>>(emptyMap())
    val settings = records.asStateFlow()

    private fun scopes(account: AccountId) = listOf(
        GhostPolicyScope.Account(account), GhostPolicyScope.Provider(account.providerId), GhostPolicyScope.Global,
    )

    suspend fun prepare(account: AccountId) = lock.withLock {
        // A cancelled atomic save can have committed to disk before its caller resumed.
        // Every session must reload its scopes instead of trusting a previous session's cache.
        records.value = records.value + scopes(account).associateWith { store.load(it) }
    }

    suspend fun set(scope: GhostPolicyScope, policy: GhostPolicy) = update(scope) { it.copy(policy = policy) }
    internal suspend fun setMaster(enabled: Boolean) = update(GhostPolicyScope.Global) { it.copy(master = enabled) }
    internal suspend fun setReadMode(mode: GhostReadMode) = update(GhostPolicyScope.Global) { it.copy(readMode = mode) }
    internal suspend fun setFeature(scope: GhostPolicyScope, feature: PrivacyCapability, value: Boolean?) =
        update(scope) { it.copy(policy = it.policy.withValue(feature, value)) }
    internal suspend fun setContactFeature(contact: CoreUserId, feature: PrivacyCapability, value: Boolean?) =
        update(GhostPolicyScope.Account(contact.accountId)) { record ->
            val next = (record.contacts[contact.remoteId] ?: GhostPolicy()).withValue(feature, value)
            record.copy(contacts = if (next == GhostPolicy()) record.contacts - contact.remoteId else record.contacts + (contact.remoteId to next))
        }
    suspend fun setOnline(scope:GhostPolicyScope,value:Boolean?)=update(scope){it.copy(policy=it.policy.copy(online=value))}
    suspend fun setContactOnline(contact: CoreUserId, value: Boolean?) =
        setContactFeature(contact, PrivacyCapability.LastSeenAndOnline, value)

    suspend fun setContact(contact: CoreUserId, policy: GhostPolicy?) = update(GhostPolicyScope.Account(contact.accountId)) { record ->
        val contacts = if (policy == null) record.contacts - contact.remoteId else record.contacts + (contact.remoteId to policy)
        record.copy(contacts = contacts)
    }

    private suspend fun update(scope: GhostPolicyScope, change: (GhostPolicyRecord) -> GhostPolicyRecord) = lock.withLock {
        val current = records.value[scope] ?: store.load(scope)
        val next = change(current)
        if (next != current) store.save(scope, next)
        records.value = records.value + (scope to next)
    }

    /** Resolves each capability independently. A contact from any other account is rejected. */
    fun suppresses(
        account: AccountId, contact: CoreUserId?, feature: PrivacyCapability, supported: Set<PrivacyCapability>,
        inheritedContactOverride: Boolean? = null,
    ): Boolean {
        require(contact == null || contact.accountId == account)
        if (feature !in supported) return false
        val current = records.value
        return resolve(feature, contact, inheritedContactOverride, current[GhostPolicyScope.Account(account)],
            current[GhostPolicyScope.Provider(account.providerId)], current[GhostPolicyScope.Global])
    }

    /** Saved switch positions, even while the master is paused. */
    internal fun configured(account: AccountId, feature: PrivacyCapability): Boolean {
        val current = records.value
        return resolve(feature, null, null, current[GhostPolicyScope.Account(account)],
            current[GhostPolicyScope.Provider(account.providerId)],
            (current[GhostPolicyScope.Global] ?: GhostPolicyRecord()).copy(master = true))
    }

    private fun resolve(feature: PrivacyCapability, contact: CoreUserId?, inheritedContactOverride: Boolean?,
        accountRecord: GhostPolicyRecord?, providerRecord: GhostPolicyRecord?, globalRecord: GhostPolicyRecord?): Boolean {
        val specific = contact?.let { accountRecord?.contacts?.get(it.remoteId) }
        val enabled = specific?.contactEnabled ?: globalRecord?.master
        if (enabled == false) return false
        val override = specific?.value(feature)
        if (enabled == true) return override ?: inheritedContactOverride ?: globalRecord?.policy?.value(feature)
            ?: accountRecord?.policy?.value(feature) ?: providerRecord?.policy?.value(feature)
            ?: (feature in setOf(PrivacyCapability.Typing, PrivacyCapability.Recording, PrivacyCapability.UploadActivity, PrivacyCapability.ReadReporting))
        return override ?: inheritedContactOverride
            ?: accountRecord?.policy?.value(feature)
            ?: providerRecord?.policy?.value(feature)
            ?: globalRecord?.policy?.value(feature)
            ?: false
    }

    /** Requested server policy only; false at account/provider/global scope means restore
     * managed restrictions, never publish everyone over the user's existing privacy rules. */
    fun onlineRequest(account: AccountId, legacy: Set<Long>, supported: Set<PrivacyCapability>): OnlinePrivacyRequest {
        if (PrivacyCapability.LastSeenAndOnline !in supported) return OnlinePrivacyRequest()
        val current = records.value
        val accountRecord = current[GhostPolicyScope.Account(account)]
        val all = resolve(PrivacyCapability.LastSeenAndOnline, null, null, accountRecord,
            current[GhostPolicyScope.Provider(account.providerId)], current[GhostPolicyScope.Global])
        val contacts = accountRecord?.contacts.orEmpty()
        val ids=legacy + contacts.keys.mapNotNull {it.toLongOrNull()?.takeIf {id -> id>0}}
        val restricted=linkedSetOf<Long>();val allowed=linkedSetOf<Long>()
        for(id in ids) {
            val specific = contacts[id.toString()]
            val override = when (specific?.contactEnabled ?: current[GhostPolicyScope.Global]?.master) {
                false -> false
                else -> specific?.online ?: true.takeIf { id in legacy }
                    ?: if (specific?.contactEnabled == true) configured(account, PrivacyCapability.LastSeenAndOnline) else null
            }
            if(override==true)restricted+=id
            else if(all && override==false)allowed+=id
        }
        return OnlinePrivacyRequest(all,restricted,allowed)
    }

    /** Cancels always pass. Supported indicators fail closed until the account policy is loaded. */
    fun allows(
        account: AccountId, contact: CoreUserId?, activity: GhostActivity, supported: Set<PrivacyCapability>,
        legacyContactOverride: Boolean? = null,
    ): Boolean {
        val feature = activity.capability ?: return true
        if (feature !in supported) return true
        return allowsPrepared(account, contact, feature, legacyContactOverride)
    }

    fun allowsReadReporting(
        account: AccountId, contact: CoreUserId?, origin: ReadReportOrigin, supported: Set<PrivacyCapability>,
        contactOverride: Boolean? = null,
    ): Boolean {
        require(contact == null || contact.accountId == account)
        if (origin == ReadReportOrigin.Explicit) return true
        if (PrivacyCapability.ReadReporting !in supported) return origin == ReadReportOrigin.Automatic
        val current = records.value
        val accountRecord = current[GhostPolicyScope.Account(account)] ?: return false
        val providerRecord = current[GhostPolicyScope.Provider(account.providerId)] ?: return false
        val globalRecord = current[GhostPolicyScope.Global] ?: return false
        val hidden = resolve(PrivacyCapability.ReadReporting, contact, contactOverride, accountRecord, providerRecord, globalRecord)
        val specific = contact?.let { accountRecord.contacts[it.remoteId] }
        if (origin == ReadReportOrigin.Automatic) return !hidden
        return (specific?.contactEnabled ?: globalRecord.master) == true && hidden &&
            (specific?.contactReadMode ?: globalRecord.readMode).allows(origin)
    }

    private fun allowsPrepared(account: AccountId, contact: CoreUserId?, feature: PrivacyCapability, override: Boolean?): Boolean {
        require(contact == null || contact.accountId == account)
        val current = records.value
        val accountRecord = current[GhostPolicyScope.Account(account)] ?: return false
        val providerRecord = current[GhostPolicyScope.Provider(account.providerId)] ?: return false
        val globalRecord = current[GhostPolicyScope.Global] ?: return false
        return !resolve(feature, contact, override, accountRecord, providerRecord, globalRecord)
    }
}

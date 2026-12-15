package com.vector.messenger.telegram

import com.vector.core.ghost.*
import com.vector.core.identity.AccountId
import com.vector.messenger.telegram.provider.TelegramIds
import com.vector.messenger.telegram.provider.TelegramPrivacyCapabilities
import com.vector.messenger.telegram.provider.telegramStatusRules
import com.vector.messenger.telegram.provider.telegramStatusRulesMatch
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

internal fun canonicalJson(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonicalJson(value.get(it)) }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it)) }
    null, JSONObject.NULL -> "null"
    is String -> JSONObject.quote(value)
    else -> value.toString()
}
internal fun decodePrivacyRules(array: JSONArray): List<PrivacyRule> = array.objects().map { rule ->
    val users = rule.optJSONArray("user_ids")
    if (rule.optString("@type") == "userPrivacySettingRuleRestrictUsers")
        PrivacyRule.DenyUsers((0 until (users?.length() ?: 0)).map { users!!.getLong(it) }.toSortedSet())
    else if (rule.optString("@type") == "userPrivacySettingRuleAllowUsers")
        PrivacyRule.AllowUsers((0 until (users?.length() ?: 0)).map { users!!.getLong(it) }.toSortedSet())
    else {
        // User-id order is immaterial; normalize known set-valued fields without dropping unknown fields.
        if (users != null) rule.put("user_ids", JSONArray((0 until users.length()).map { users.getLong(it) }.sorted()))
        val predicate = if (rule.length() != 1) null else when (rule.optString("@type")) {
            "userPrivacySettingRuleRestrictAll" -> PrivacyPredicate.DenyAll
            "userPrivacySettingRuleAllowAll" -> PrivacyPredicate.AllowAll
            "userPrivacySettingRuleAllowContacts" -> PrivacyPredicate.AllowContacts
            "userPrivacySettingRuleRestrictContacts" -> PrivacyPredicate.DenyContacts
            "userPrivacySettingRuleAllowPremiumUsers" -> PrivacyPredicate.AllowPremium
            "userPrivacySettingRuleAllowBots" -> PrivacyPredicate.AllowBots
            "userPrivacySettingRuleRestrictBots" -> PrivacyPredicate.DenyBots
            else -> null
        }
        PrivacyRule.Other(canonicalJson(rule), users?.length() ?: 0, predicate)
    }
}
internal fun encodePrivacyRules(rules: List<PrivacyRule>) = JSONArray().apply {
    rules.forEach { rule -> put(when (rule) {
        is PrivacyRule.DenyUsers -> request("userPrivacySettingRuleRestrictUsers", "user_ids" to JSONArray(rule.ids.sorted()))
        is PrivacyRule.AllowUsers -> request("userPrivacySettingRuleAllowUsers", "user_ids" to JSONArray(rule.ids.sorted()))
        is PrivacyRule.Other -> JSONObject(rule.json)
    }) }
}
internal fun ghostContact(user: JSONObject, manager: TdlibClientManager): GhostContact = GhostContact(
    user.getLong("id"), listOf(user.safeText("first_name"), user.safeText("last_name")).filter(String::isNotBlank).joinToString(" ").ifBlank { "Unnamed Telegram contact" },
    user.optJSONObject("usernames")?.optJSONArray("active_usernames")?.optString(0)?.takeIf { it.isNotBlank() },
    user.optJSONObject("profile_photo")?.optJSONObject("small")?.let(manager::messagingPhoto), premium = user.optBoolean("is_premium"))

class TdlibGhostClient(private val manager: TdlibClientManager) : GhostClient {
    override val providerId = TelegramIds.provider
    override val privacyCapabilities = TelegramPrivacyCapabilities
    override val capabilitySupport=com.vector.messenger.telegram.provider.TelegramPrivacySupport
    private val setting get() = request("userPrivacySettingShowStatus")
    override val events: Flow<GhostEvent> = manager.ghostUpdates.mapNotNull { json ->
        try { when (json.optString("@type")) {
            "updateUserPrivacySettingRules" -> if (json.optJSONObject("setting")?.optString("@type") == "userPrivacySettingShowStatus")
                GhostEvent.Rules(decodePrivacyRules(json.getJSONObject("rules").getJSONArray("rules"))) else null
            "updateUser" -> json.getJSONObject("user").let { GhostEvent.Contact(ghostContact(it, manager), it.optBoolean("is_contact") && it.optJSONObject("type")?.optString("@type") == "userTypeRegular") }
            else -> null
        } } catch (_: Exception) { null }
    }.flowOn(Dispatchers.IO)
    private suspend fun call(payload: JSONObject, owner: Long = manager.messagingAccount): JSONObject {
        check(owner > 0L)
        val result = manager.messagingRequest(payload, owner)
        check(result.optString("@type") != "error") { "Telegram privacy request failed" }
        return result
    }
    override val reconnects = manager.connection.drop(1)
        .filter { it == com.vector.core.profile.ProfileConnection.Ready }.map { Unit }

    override suspend fun accountId(): Long {
        // Authorization can precede the first profile update. The profile request bootstraps
        // the owner, whereas scoped messaging requests already require an established owner.
        return manager.coreAccount.value ?: manager.getMe().id.also { check(it == manager.messagingAccount) }
    }
    override suspend fun contacts(): List<GhostContact> = withContext(Dispatchers.IO) {
        val owner = manager.messagingAccount
        val users = call(request("getContacts"), owner).getJSONArray("user_ids")
        val semaphore = Semaphore(4)
        coroutineScope { (0 until users.length()).map { index -> async {
            semaphore.withPermit {
                val user = call(request("getUser", "user_id" to users.getLong(index)), owner)
                if (user.optBoolean("is_contact") && user.optJSONObject("type")?.optString("@type") == "userTypeRegular") ghostContact(user, manager) else null
            }
        } }.awaitAll().filterNotNull() }
    }
    override suspend fun rules() = decodePrivacyRules(call(request("getUserPrivacySettingRules", "setting" to setting)).getJSONArray("rules"))
    override suspend fun setRules(rules: List<PrivacyRule>) {
        call(request("setUserPrivacySettingRules", "setting" to setting, "rules" to request("userPrivacySettingRules", "rules" to encodePrivacyRules(rules))))
    }
    private fun owner(account:AccountId):Long {
        require(account.providerId==providerId)
        return account.accountKey.toLong().also {check(it>0)}
    }
    override suspend fun rules(account:AccountId)=decodePrivacyRules(call(request("getUserPrivacySettingRules","setting" to setting),owner(account)).getJSONArray("rules"))
    override suspend fun setRules(account:AccountId,rules:List<PrivacyRule>) {
        val result=call(request("setUserPrivacySettingRules","setting" to setting,"rules" to request("userPrivacySettingRules","rules" to encodePrivacyRules(rules))),owner(account))
        check(result.optString("@type")=="ok")
    }
    override fun statusRules(baseline:List<PrivacyRule>,request:OnlinePrivacyRequest)=telegramStatusRules(baseline,request)
    override fun statusRulesMatch(expected:List<PrivacyRule>,actual:List<PrivacyRule>,request:OnlinePrivacyRequest)=telegramStatusRulesMatch(expected,actual,request)
    override fun installOnlinePolicy(policy:(AccountId)->Boolean)=manager.installOnlinePolicy(policy)
    override suspend fun quietOnline(account:AccountId) {
        if (owner(account) == manager.messagingAccount) manager.refreshPresence()
    }
    override fun refreshPresence() = manager.refreshPresence()
    override fun installActionPolicy(policy: (AccountId, Long, GhostActivity) -> Boolean) = manager.installChatActionPolicy(policy)
    override fun installReadPolicy(policy: (AccountId, Long) -> Boolean) = manager.installReadReportingPolicy(policy)
    override fun installReadInteractionPolicy(policy: (AccountId, Long, ReadReportOrigin) -> Boolean) = manager.installReadInteractionPolicy(policy)
    override fun refreshActivityPolicy() = manager.refreshGhostActivity()
    override fun installReportPolicy(policy:suspend (AccountId,Long,PrivacyCapability,String,Boolean)->PrivacyReportDecision)=manager.installPrivacyReportPolicy(policy)
    override suspend fun chatAction(account: AccountId, chatId: Long, action: GhostActivity): Boolean {
        if (account.providerId != providerId) return false
        val owner = account.accountKey.toLongOrNull() ?: return false
        val type = when (action) {
            GhostActivity.Typing -> "chatActionTyping"
            GhostActivity.RecordingVoice -> "chatActionRecordingVoiceNote"
            GhostActivity.RecordingVideo -> "chatActionRecordingVideo"
            GhostActivity.RecordingVideoNote -> "chatActionRecordingVideoNote"
            GhostActivity.Cancel -> "chatActionCancel"
            GhostActivity.Uploading, GhostActivity.UploadingRecording -> return false // Upload hints need the file type and progress.
        }
        return manager.broadcastGhostActivity(owner, chatId, action, type)
    }
}

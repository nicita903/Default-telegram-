package com.vector.messenger.telegram.provider

import com.vector.core.ghost.GhostActivity
import com.vector.core.ghost.PrivacyCapability
import com.vector.core.ghost.ReadReportOrigin
import com.vector.core.ghost.*

/** Preserve every unrelated rule verbatim, including unknown predicates. Global restriction
 * replaces the inherited default while retaining the leading explicit user exceptions. */
fun telegramStatusRules(baseline:List<PrivacyRule>,request:OnlinePrivacyRequest):List<PrivacyRule> {
    val managed=request.restrictedUsers+request.allowedUsers
    val remaining=baseline.mapNotNull {rule -> when(rule) {
        is PrivacyRule.AllowUsers -> (rule.ids-managed).takeIf {it.isNotEmpty()}?.let(PrivacyRule::AllowUsers)
        is PrivacyRule.DenyUsers -> (rule.ids-managed).takeIf {it.isNotEmpty()}?.let(PrivacyRule::DenyUsers)
        is PrivacyRule.Other -> rule
    }}
    val leading=if(request.restrictAll)remaining.takeWhile {it is PrivacyRule.AllowUsers || it is PrivacyRule.DenyUsers} else emptyList()
    val tail=remaining.drop(leading.size)
    val result=buildList {
        if(request.restrictedUsers.isNotEmpty())add(PrivacyRule.DenyUsers(request.restrictedUsers.toSortedSet()))
        if(request.allowedUsers.isNotEmpty())add(PrivacyRule.AllowUsers(request.allowedUsers.toSortedSet()))
        addAll(leading)
        if(request.restrictAll)add(PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleRestrictAll\"}",predicate=PrivacyPredicate.DenyAll))
        addAll(tail)
    }
    require(result.sumOf {when(it){is PrivacyRule.AllowUsers->it.ids.size;is PrivacyRule.DenyUsers->it.ids.size;is PrivacyRule.Other->it.userCount}}<=1000)
    return result
}
fun telegramStatusRulesMatch(expected:List<PrivacyRule>,actual:List<PrivacyRule>,request:OnlinePrivacyRequest):Boolean {
    // Unknown/future rules must survive even when an earlier terminal rule makes them
    // unreachable today. We cannot infer their ownership or future semantics.
    if(expected.filterIsInstance<PrivacyRule.Other>().filter {it.predicate==null} !=
        actual.filterIsInstance<PrivacyRule.Other>().filter {it.predicate==null})return false
    if(!preservesOtherUsers(expected,actual,request.restrictedUsers+request.allowedUsers))return false
    for(contact in listOf(false,true))for(premium in listOf(false,true))for(bot in listOf(false,true)) {
        if(request.restrictedUsers.any {visibilityDecision(actual,it,contact,premium,bot)!=VisibilityDecision.Restricted})return false
        if(request.allowedUsers.any {visibilityDecision(actual,it,contact,premium,bot)!=VisibilityDecision.Allowed})return false
        if(request.restrictAll && visibilityDecision(actual,0,contact,premium,bot)!=VisibilityDecision.Restricted)return false
    }
    return true
}

val TelegramPrivacyCapabilities = setOf(
    PrivacyCapability.Typing, PrivacyCapability.Recording,
    PrivacyCapability.UploadActivity, PrivacyCapability.LastSeenAndOnline, PrivacyCapability.ReadReporting,
)

/** Automatic requests are the only ones intercepted. A payload's force_read flag is not an explicit intent. */
fun telegramMayReportRead(request: String, origin: ReadReportOrigin, automaticPolicy: () -> Boolean): Boolean =
    when (request) {
        "openChat" -> automaticPolicy()
        "viewMessages" -> origin == ReadReportOrigin.Explicit || automaticPolicy()
        else -> true
    }

/** Zero means a known shared conversation. Missing or unsupported peers fail closed. */
fun telegramPrivacyPeer(chatType: String, userId: Long): Long = when (chatType) {
    "chatTypePrivate" -> userId.takeIf { it > 0L } ?: -1L
    "chatTypeBasicGroup", "chatTypeSupergroup" -> 0L
    else -> -1L
}

fun telegramGhostActivity(requestType: String, action: String?): GhostActivity? {
    if (requestType != "sendChatAction") return null
    return when (action) {
        "chatActionTyping" -> GhostActivity.Typing
        "chatActionRecordingVoiceNote" -> GhostActivity.RecordingVoice
        "chatActionRecordingVideo" -> GhostActivity.RecordingVideo
        "chatActionRecordingVideoNote" -> GhostActivity.RecordingVideoNote
        "chatActionUploadingVoiceNote", "chatActionUploadingVideoNote", "chatActionUploadingVideo" -> GhostActivity.UploadingRecording
        "chatActionUploadingPhoto", "chatActionUploadingDocument" -> GhostActivity.Uploading
        "chatActionCancel" -> GhostActivity.Cancel
        else -> null
    }
}

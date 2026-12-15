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
    PrivacyCapability.StoryViewReporting,PrivacyCapability.MediaConsumptionReporting,PrivacyCapability.MediaViewingActivity,
)
/** Local request interception is implemented; remote visibility needs second-account testing.
 * This does not claim a Telegram-wide anonymous-view mode or private channel-view counters. */
val TelegramPrivacySupport=PrivacyCapability.entries.associateWith {feature ->when(feature) {
    PrivacyCapability.StoryViewReporting,PrivacyCapability.MediaConsumptionReporting,PrivacyCapability.MediaViewingActivity->PrivacySupport.Unverified
    else->if(feature in TelegramPrivacyCapabilities)PrivacySupport.Supported else PrivacySupport.Unsupported
}}

fun telegramContentReportCapability(content:String):PrivacyCapability?=when(content) {
    "messageVoiceNote","messageVideoNote"->PrivacyCapability.MediaConsumptionReporting
    "messagePhoto","messageVideo","messageAudio","messageDocument","messageAnimation","messageLocation","messageVenue","messageLiveLocation"->PrivacyCapability.MediaViewingActivity
    else->null
}
fun telegramReportTarget(story:Boolean,chat:Long,id:Long):String {
    require(chat!=0L && id>0L)
    return "${if(story)"story" else "content"}:$chat:$id"
}

/** Session-local tracking pairs only opens actually handed to TDLib with their cleanup.
 * Suppressed opens never acquire a lease, and close never replays their original report. */
class TelegramStoryReportLeases {
    private data class Key(val account:Long,val epoch:Long,val target:String)
    private val opens=mutableMapOf<Key,Int>()
    @Synchronized fun begin(account:Long,epoch:Long,target:String):Boolean {
        val key=Key(account,epoch,target)
        if(opens.size>=256 && key !in opens)return false
        opens[key]=(opens[key] ?: 0)+1;return true
    }
    @Synchronized fun close(account:Long,epoch:Long,target:String):Boolean {
        val key=Key(account,epoch,target);val count=opens[key] ?: return false
        if(count==1)opens.remove(key) else opens[key]=count-1
        return true
    }
    @Synchronized fun clear(){opens.clear()}
}

/** Automatic requests are the only ones intercepted. A payload's force_read flag is not an explicit intent. */
fun telegramMayReportRead(request: String, origin: ReadReportOrigin, automaticPolicy: () -> Boolean): Boolean =
    when (request) {
        "openChat" -> automaticPolicy()
        "viewMessages" -> origin == ReadReportOrigin.Explicit || automaticPolicy()
        else -> true
    }

/** Zero means a known shared conversation. Missing or unsupported peers fail closed. */
fun telegramPrivacyPeer(chatType: String, userId: Long): Long = when (chatType) {
    "chatTypePrivate", "chatTypeSecret" -> userId.takeIf { it > 0L } ?: -1L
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

/** Format consumed by the pinned TDLib upload timer: default bit and inverted chat IDs,
 * first for files, then for voice and video. IDs are Telegram chat IDs, not user IDs. */
fun telegramNativeUploadPolicy(chats: Map<Long, Long>, quietChats: Set<Long> = emptySet(),
    allows: (Long, GhostActivity) -> Boolean): String {
    fun rule(action: GhostActivity): String {
        val defaultHidden = !allows(0, action)
        val exceptions = chats.entries.asSequence().filter { (chat, peer) ->
            (chat in quietChats || !allows(peer, action)) != defaultHidden
        }.map { it.key }.toSet()
        val all = if (defaultHidden) exceptions else exceptions + quietChats
        return all.sorted().joinToString(",", prefix = if (defaultHidden) "1," else "0,", postfix = ",")
    }
    val rules = "${rule(GhostActivity.Uploading)};${rule(GhostActivity.UploadingRecording)}"
    return rules.takeIf { it.length <= 65_536 } ?: "1"
}

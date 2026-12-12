package com.vector.messenger.telegram.provider

import com.vector.core.ghost.GhostActivity
import com.vector.core.ghost.PrivacyCapability
import com.vector.core.ghost.ReadReportOrigin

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

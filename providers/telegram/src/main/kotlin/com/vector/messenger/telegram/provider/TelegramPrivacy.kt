package com.vector.messenger.telegram.provider

import com.vector.core.ghost.GhostActivity
import com.vector.core.ghost.PrivacyCapability

val TelegramPrivacyCapabilities = setOf(
    PrivacyCapability.Typing, PrivacyCapability.Recording,
    PrivacyCapability.UploadActivity, PrivacyCapability.LastSeenAndOnline,
)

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

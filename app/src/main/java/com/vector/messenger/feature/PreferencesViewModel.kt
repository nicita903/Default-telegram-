package com.vector.messenger.feature

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.vector.core.*
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Appearance persists locally; existing privacy demonstration state remains separate. */
@HiltViewModel
class PreferencesViewModel @Inject constructor(
    private val ghost: GhostRepository,
    private val savedState: SavedStateHandle,
    private val appearanceStore: AppearancePreferences,
    private val notificationStore: com.vector.messenger.notifications.NotificationPreferenceStore,
    private val soundStore: com.vector.messenger.sound.SoundPreferences,
    private val storageRepository: SettingsStorageRepository,
    val telegram: TelegramSettingsRepository,
    val appLock: AppPasscode,
    val antiDelete: com.vector.messenger.feature.antidelete.AntiDeleteStore,
    val personalization: AppearanceStore,
    val wallpaperFiles: WallpaperFiles,
    val telegramBackgrounds: com.vector.messenger.telegram.TelegramBackgrounds,
    private val telegramProvider: com.vector.messenger.telegram.provider.TelegramProvider,
) : ViewModel() {
    val storage = storageRepository.state
    fun refreshStorage() = storageRepository.refresh()
    val sounds = soundStore.state
    fun soundPreference(change: (com.vector.messenger.sound.SoundSettings) -> com.vector.messenger.sound.SoundSettings) = soundStore.update(change)
    val appearance = appearanceStore.state
    fun appearance(change: (AppearanceSettings) -> AppearanceSettings) = appearanceStore.update(change)
    fun chatAppearanceKey(chatId: Long): String? = telegramProvider.currentAccount()?.let {
        com.vector.core.identity.CoreIdentityCodec.encode(com.vector.messenger.telegram.provider.TelegramIds.chat(it, chatId))
    }
    fun saveWallpaper(key: String?, value: ChatWallpaper?) {
        appearance { if (key == null) it.copy(wallpaper = value ?: ChatWallpaper())
            else it.copy(chatWallpapers = if (value == null) it.chatWallpapers - key else it.chatWallpapers + (key to value)) }
        cleanupWallpapers()
    }
    fun resetAppearance() { appearance { it.resetPersonalization() }; cleanupWallpapers() }
    fun cleanupWallpapers() { viewModelScope.launch { wallpaperFiles.cleanup(appearance.value) } }
    val ghostPreferences = ghost.preferences
    val ghostState = ghost.state
    fun ghostEnabled(value: Boolean) = ghost.globalEnabled(value)
    fun editConversationGhost(contact: com.vector.core.identity.CoreUserId, edit: com.vector.core.ghost.ConversationGhostEdit) =
        ghost.editConversation(contact, edit)
    fun ghostReadMode(mode: com.vector.core.ghost.GhostReadMode) = ghost.readMode(mode)
    fun selectGhost(id: Long) = ghost.select(id)
    fun selectGhostContacts(ids: Set<Long>) = ghost.selectContacts(ids)
    fun removeGhost(id: Long) = ghost.remove(id)
    fun ghostPolicy(id: Long, value: com.vector.core.ghost.ContactPrivacy) = ghost.policy(id, value)
    fun refreshGhost() = ghost.refresh()
    fun applyGhostPrivacy() = ghost.applyPrivacy()
    fun keepCurrentPrivacy() = ghost.useCurrentRules()
    fun restoreGhostPrivacy()=ghost.restorePrivacy()
    fun ghostOnlineScope(scope:com.vector.core.ghost.GhostPolicyScope,value:Boolean?)=ghost.onlinePolicy(scope,value)
    fun ghostOnlineContact(id:Long,value:Boolean?)=ghost.onlineContact(id,value)
    fun ghostLocalPolicy(scope: com.vector.core.ghost.GhostPolicyScope, feature: com.vector.core.ghost.PrivacyCapability, value: Boolean?) =
        ghost.localPolicy(scope, feature, value)
    fun ghostContactPolicy(id: Long, feature: com.vector.core.ghost.PrivacyCapability, value: Boolean?) =
        ghost.contactPolicy(id, feature, value)
    val notifications = notificationStore.state
    fun notificationPreference(change: (com.vector.messenger.notifications.NotificationPreferences) -> com.vector.messenger.notifications.NotificationPreferences) = notificationStore.update(change)
    var notificationPermissionAsked: Boolean
        get() = notificationStore.permissionAsked
        set(value) { notificationStore.permissionAsked = value }
    val hidePreviews = notifications.map { it.hideContent }.stateIn(viewModelScope, SharingStarted.Eagerly, notifications.value.hideContent)
    val moduleGestures = appearance.map { it.modules }.stateIn(viewModelScope, SharingStarted.Eagerly, appearance.value.modules)
    fun moduleGestures(value: Boolean) { appearance { it.copy(modules = value) } }
    fun hidePreviews(value: Boolean) { notificationPreference { it.copy(hideContent = value) } }
    fun updateGhost(id: Long, value: GhostPreferences) = ghost.update(id, value)
}

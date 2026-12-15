package com.vector.messenger.telegram

import android.content.Context
import android.os.Build
import android.util.Base64
import com.vector.core.auth.*
import com.vector.core.ghost.GhostActivity
import com.vector.core.ghost.ReadReportOrigin
import com.vector.core.ghost.PrivacyCapability
import com.vector.core.ghost.PrivacyReportDecision
import com.vector.core.identity.AccountId
import com.vector.core.messaging.SessionEvent
import com.vector.core.profile.*
import com.vector.messenger.telegram.provider.TelegramIds
import com.vector.messenger.telegram.provider.telegramGhostActivity
import com.vector.messenger.telegram.provider.telegramMayReportRead
import com.vector.messenger.telegram.provider.telegramNativeUploadPolicy
import com.vector.messenger.telegram.provider.telegramPrivacyPeer
import org.json.JSONArray
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.JsonClient
import org.json.JSONObject

/** One process-owned TDLib client and exactly one blocking receive loop. Composables never access JNI. */
class TdlibClientManager(private val context: Context, private val scope: CoroutineScope) : TelegramAuthClient, TelegramProfileClient {
    private val events = Channel<AuthStep>(Channel.UNLIMITED)
    override val steps = events.receiveAsFlow()
    private val authGuard = Any()
    private val authRequests = Mutex()
    @Volatile private var authStep: AuthStep = AuthStep.Starting
    private var authRevision = 0L
    private var resendDeadline = 0L
    private var initializingClient = 0
    private var authWatchdog: Job? = null
    private val authDiagnostics = AuthDiagnostics(context)
    private val lifecycle = Mutex()
    private val ids = AtomicLong()
    private class Pending(val result: CompletableDeferred<JSONObject>, val type: String, val epoch: Long, val profileRevision: Long)
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val profileEvents = OrderedUpdateRelay<ProfileUpdate>(scope, context, { sessionEpoch }, { authorized })
    override val profileUpdates = profileEvents.asSharedFlow()
    private val connectionState = MutableStateFlow(ProfileConnection.Connecting)
    override val connection = connectionState.asStateFlow()
    private val ghostEvents = OrderedUpdateRelay<JSONObject>(scope, context, { sessionEpoch }, { authorized })
    internal val ghostUpdates = ghostEvents.asSharedFlow()
    private val mediaEvents = OrderedUpdateRelay<JSONObject>(scope, context, { sessionEpoch }, { authorized })
    internal val mediaUpdates = mediaEvents.asSharedFlow()
    private val expressionTypes = setOf("updateInstalledStickerSets", "updateRecentStickers", "updateFavoriteStickers", "updateSavedAnimations", "updateStickerSet")
    private val expressionEvents = OrderedUpdateRelay<AvatarEnvelope>(scope, context, { sessionEpoch }, { authorized })
    internal val expressionUpdates = expressionEvents.asSharedFlow().filter { it.epoch == sessionEpoch && authorized }.map { it.value }
    internal val expressionEpoch: Long get() = sessionEpoch
    internal val messagingAccount: Long get() = if (authorized) selfId else 0L
    private val coreAccountState = MutableStateFlow<Long?>(null)
    internal val coreAccount = coreAccountState.asStateFlow()
    private val avatarTypes = setOf("updateUser", "updateChatPhoto", "updateFile", "updateUserFullInfo")
    private class AvatarEnvelope(val epoch: Long, val value: JSONObject)
    private val avatarEvents = OrderedUpdateRelay<AvatarEnvelope>(scope, context, { sessionEpoch }, { authorized })
    internal val avatarUpdates = avatarEvents.asSharedFlow()
        .filter { it.epoch == sessionEpoch && authorized }.map { it.value }
    private val callTypes = setOf("updateCall", "updateNewCallSignalingData")
    private val callEvents = Channel<AvatarEnvelope>(Channel.UNLIMITED)
    private val restoringCallUpdates = ArrayDeque<JSONObject>()
    private val restoringNotificationUpdates = ArrayDeque<JSONObject>()
    internal val callUpdates = callEvents.receiveAsFlow().filter { it.epoch == sessionEpoch && authorized }.map { it.value }
    private val contactLibraryTypes = setOf("updateNewMessage", "updateDeleteMessages", "updateMessageContent", "updateUser", "updateUserFullInfo", "updateChatNotificationSettings", "updateSupergroup", "updateSupergroupFullInfo", "updateMessageIsPinned")
    private val contactLibraryEvents = OrderedUpdateRelay<AvatarEnvelope>(scope, context, { sessionEpoch }, { authorized })
    internal val contactLibraryUpdates = contactLibraryEvents.asSharedFlow().filter { it.epoch == sessionEpoch && authorized }.map { it.value }
    private val storyTypes = setOf("updateStory", "updateStoryDeleted", "updateStoryPostSucceeded", "updateStoryPostFailed", "updateChatActiveStories", "updateFile")
    private val storyEvents = OrderedUpdateRelay<AvatarEnvelope>(scope, context, { sessionEpoch }, { authorized })
    internal val storyUpdates = storyEvents.asSharedFlow().filter { it.epoch == sessionEpoch && authorized }.map { it.value }
    private val activityTypes = setOf("updateUserStatus", "updateUser", "updateChatAction", "updateNewMessage")
    private val activityEvents = OrderedUpdateRelay<AvatarEnvelope>(scope, context, { sessionEpoch }, { authorized })
    internal val activityUpdates = activityEvents.asSharedFlow().filter { it.epoch == sessionEpoch && authorized }.map { it.value }
    private val notificationTypes = setOf("updateChatReadInbox", "updateUser", "updateNotificationGroup", "updateNotification", "updateActiveNotifications", "updateHavePendingNotifications", "updateFile", "updateChatPhoto", "updateChatNotificationSettings", "updateScopeNotificationSettings", "updateMessageSendSucceeded", "updateMessageSendFailed")
    private val pushNotificationTypes = setOf("updateActiveNotifications", "updateNotificationGroup", "updateNotification", "updateHavePendingNotifications")
    private class NotificationEnvelope(val epoch: Long, val value: JSONObject, val done: CompletableDeferred<Unit>? = null)
    private val notificationEvents = Channel<NotificationEnvelope>(Channel.UNLIMITED)
    internal val notificationUpdates = kotlinx.coroutines.flow.flow {
        for (event in notificationEvents) {
            if (event.epoch == sessionEpoch && authorized) emit(event.value)
            event.done?.complete(Unit)
        }
    }
    internal suspend fun flushNotificationUpdates() {
        val done = CompletableDeferred<Unit>()
        notificationEvents.send(NotificationEnvelope(sessionEpoch, request("defaultNotificationDrain"), done))
        withTimeout(15_000) { done.await() }
    }
    internal suspend fun pushReceiverId(payload: String): Long = withContext(Dispatchers.IO) {
        // Documented synchronous API; no new client or manual push decryption.
        JsonClient.execute(request("setLogStream", "log_stream" to request("logStreamEmpty")).toString())
        val result = JSONObject(JsonClient.execute(request("getPushReceiverId", "payload" to payload).toString()) ?: error("Push receiver unavailable"))
        check(result.optString("@type") == "pushReceiverId")
        result.exactLong("id")
    }
    internal suspend fun processNotificationPush(payload: String, expectedAccount: Long): JSONObject = withContext(Dispatchers.IO) {
        start()
        if (clientId == 0) return@withContext request("error", "code" to 503)
        if (selfId != 0L && selfId != expectedAccount) return@withContext request("error", "code" to 403)
        send(request("processPushNotification", "payload" to payload))
    }
    private val mediaTypes = setOf("updateFile", "updateFileAddedToDownloads", "updateFileDownload", "updateFileRemovedFromDownloads")
    private data class ActionTarget(val account: Long, val epoch: Long, val peer: Long)
    private val actionTargets = ConcurrentHashMap<Long, ActionTarget>()
    @Volatile private var actionPolicy: (AccountId, Long, GhostActivity) -> Boolean = { _, _, action -> action == GhostActivity.Cancel }
    @Volatile private var readPolicy: (AccountId, Long) -> Boolean = { _, _ -> false }
    @Volatile private var readInteractionPolicy: (AccountId, Long, ReadReportOrigin) -> Boolean = { _, _, _ -> false }
    internal fun installChatActionPolicy(policy: (AccountId, Long, GhostActivity) -> Boolean) { actionPolicy = policy }
    @Volatile private var onlinePolicy:(AccountId)->Boolean={false}
    internal fun installOnlinePolicy(policy:(AccountId)->Boolean){onlinePolicy=policy}
    @Volatile private var presenceForeground = false
    private val presenceChanges = Channel<Unit>(Channel.CONFLATED)
    private val presenceInteraction = java.util.concurrent.atomic.AtomicBoolean()
    private val presence = com.vector.messenger.telegram.provider.TelegramPresence()
    private var presenceCheckedAt = -1L
    private var presenceCheckedSession: Pair<Long, Long>? = null
    internal fun setPresenceForeground(value: Boolean) {
        presenceForeground = value
        refreshPresence(verify = true)
        if (!value) refreshUploadPolicy()
    }
    internal fun refreshPresence(verify: Boolean = false) {
        if (verify) presenceInteraction.set(true)
        presenceChanges.trySend(Unit)
    }
    init {
        scope.launch(Dispatchers.IO) {
            for (event in presenceChanges) {
                val owner = messagingAccount
                val epoch = sessionEpoch
                val verify = presenceInteraction.getAndSet(false)
                if (owner <= 0 || !authorized) continue
                val session = owner to epoch
                val now = android.os.SystemClock.elapsedRealtime()
                try {
                    withTimeoutOrNull(5_000) {
                        if (presenceCheckedSession != session || verify && now - presenceCheckedAt >= 500) {
                            val actual = send(request("getOption", "name" to "online"), expectedOwner = owner, expectedEpoch = epoch)
                            if (actual.optString("@type") == "optionValueBoolean") {
                                presence.observed(owner, epoch, actual.getBoolean("value"))
                                presenceCheckedSession = session
                                presenceCheckedAt = now
                            }
                        }
                        val online = presence.desired(owner, epoch, presenceForeground,
                            onlinePolicy(TelegramIds.account(owner))) ?: return@withTimeoutOrNull
                        presence.invalidate()
                        val result = send(request("setOption", "name" to "online",
                            "value" to request("optionValueBoolean", "value" to online)), expectedOwner = owner, expectedEpoch = epoch)
                        if (result.optString("@type") == "ok" && !result.optBoolean("@default_online_suppressed"))
                            presence.observed(owner, epoch, online)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Lifecycle, policy or reconnect will reconcile again. */ }
            }
        }
    }
    internal fun installReadReportingPolicy(policy: (AccountId, Long) -> Boolean) { readPolicy = policy }
    internal fun installReadInteractionPolicy(policy: (AccountId, Long, ReadReportOrigin) -> Boolean) { readInteractionPolicy = policy }
    private val uploadPolicyLock = Mutex()
    private var nativeUploadPolicy: Pair<Long, String>? = null
    // TDLib emits upload hints without using sendChatAction. Keep its transfer running on exit.
    private val quietUploadChats = ConcurrentHashMap<Long, Long>()
    private val possibleUploadAnnouncements = ConcurrentHashMap<Long, Long>()
    private val uploadPolicyChanges = Channel<Unit>(Channel.CONFLATED)
    private val ghostActivityLock = Mutex()
    private val announcedActivities = mutableMapOf<Long, GhostActivity>()
    private var activityEpoch = -1L
    internal val readPolicyRevision = MutableStateFlow(0L)
    init { scope.launch(Dispatchers.IO) {
        for (change in uploadPolicyChanges) {
            withTimeoutOrNull(1_500) { syncUploadPolicy(messagingAccount, sessionEpoch) }
            try { withTimeoutOrNull(2_000) { clearDisallowedActivity() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* An unacknowledged cancel can be retried on reconnect. */ }
        }
    } }
    internal fun refreshUploadPolicy() { uploadPolicyChanges.trySend(Unit) }
    internal fun refreshGhostActivity() {
        readPolicyRevision.value++
        refreshUploadPolicy()
        refreshPresence()
    }

    private fun resetActivityEpoch(epoch: Long) {
        if (activityEpoch != epoch) { announcedActivities.clear(); activityEpoch = epoch }
    }

    private fun permitsActivity(owner: Long, epoch: Long, chat: Long, action: GhostActivity): Boolean =
        presenceForeground && connection.value == ProfileConnection.Ready && actionTargets[chat]?.let {
            it.account == owner && it.epoch == epoch && actionPolicy(TelegramIds.account(owner), it.peer, action)
        } == true

    internal suspend fun broadcastGhostActivity(owner: Long, chat: Long, action: GhostActivity, type: String): Boolean {
        val epoch = sessionEpoch
        return withTimeoutOrNull(3_000) {
            ghostActivityLock.withLock {
                if (owner <= 0 || owner != messagingAccount || epoch != sessionEpoch || !authorized) return@withLock false
                resetActivityEpoch(epoch)
                if (action == GhostActivity.Cancel) return@withLock cancelAnnouncement(owner, epoch, chat)
                if (!presenceForeground || connection.value != ProfileConnection.Ready) return@withLock false
                if (!hasActionTarget(chat)) send(request("getChat", "chat_id" to chat), expectedOwner = owner, expectedEpoch = epoch)
                if (!permitsActivity(owner, epoch, chat, action)) return@withLock false
                // Remember an attempted announcement even if its response times out, so stop can clear it.
                announcedActivities[chat] = action
                val result = send(activityRequest(chat, type), expectedOwner = owner, expectedEpoch = epoch)
                result.optString("@type") == "ok" && !result.optBoolean("@default_suppressed")
            }
        } ?: false
    }

    private fun activityRequest(chat: Long, type: String) = request("sendChatAction", "chat_id" to chat,
        "topic_id" to null, "business_connection_id" to "", "action" to request(type))

    private suspend fun cancelAnnouncement(owner: Long, epoch: Long, chat: Long, includeUpload: Boolean = false): Boolean {
        if (chat !in announcedActivities && !includeUpload) return false
        val result = send(activityRequest(chat, "chatActionCancel"), expectedOwner = owner, expectedEpoch = epoch)
        if (result.optString("@type") == "ok") { announcedActivities.remove(chat); return true }
        return false
    }

    private suspend fun clearDisallowedActivity() = ghostActivityLock.withLock {
        val epoch = sessionEpoch
        val owner = messagingAccount
        resetActivityEpoch(epoch)
        if (owner <= 0 || connection.value != ProfileConnection.Ready) return@withLock
        val chats = announcedActivities.filter { (chat, action) -> !permitsActivity(owner, epoch, chat, action) }.keys
        for (chat in chats) cancelAnnouncement(owner, epoch, chat)
    }

    internal suspend fun conversationExited(owner: Long, chat: Long) {
        val epoch = sessionEpoch
        if (owner <= 0 || owner != messagingAccount) return
        val hadUpload = possibleUploadAnnouncements.remove(chat, epoch)
        if (hadUpload) {
            quietUploadChats[chat] = epoch
            refreshUploadPolicy()
        }
        try {
            if (hadUpload) withTimeoutOrNull(1_500) { syncUploadPolicy(owner, epoch) }
            withTimeoutOrNull(3_000) {
                ghostActivityLock.withLock {
                    if (owner != messagingAccount || epoch != sessionEpoch) return@withLock
                    resetActivityEpoch(epoch)
                    cancelAnnouncement(owner, epoch, chat, includeUpload = hadUpload)
                }
            }
        }
        finally { if (owner == messagingAccount) refreshPresence(verify = true) }
    }

    private suspend fun syncUploadPolicy(owner: Long, epoch: Long) = uploadPolicyLock.withLock {
        if (owner <= 0L || owner != messagingAccount || epoch != sessionEpoch || !authorized) return@withLock
        val account = TelegramIds.account(owner)
        val chats = actionTargets.entries.asSequence().filter { (_, target) -> target.account == owner && target.epoch == epoch }
            .associate { (chat, target) -> chat to target.peer }
        val quiet = quietUploadChats.filterValues { it == epoch }.keys
        val value = telegramNativeUploadPolicy(chats, quiet) { peer, action -> actionPolicy(account, peer, action) }
        if (nativeUploadPolicy == (epoch to value)) return@withLock
        try {
            val result = send(request("setOption", "name" to "default_upload_activity", "value" to
                request("optionValueString", "value" to value)), expectedOwner = owner, expectedEpoch = epoch)
            if (result.optString("@type") == "ok") nativeUploadPolicy = epoch to value
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Native upload policy must never block message delivery. */ }
    }
    @Volatile private var privacyReportPolicy:suspend (AccountId,Long,PrivacyCapability,String,Boolean)->PrivacyReportDecision={_,_,_,_,_->PrivacyReportDecision.Block}
    internal fun installPrivacyReportPolicy(policy:suspend (AccountId,Long,PrivacyCapability,String,Boolean)->PrivacyReportDecision){privacyReportPolicy=policy}
    private val storyReportLeases=com.vector.messenger.telegram.provider.TelegramStoryReportLeases()
    private data class ContentOpen(val epoch: Long, val chat: Long, val message: Long)
    private val contentReports = object : LinkedHashMap<ContentOpen, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ContentOpen, Boolean>?) = size > 1_024
    }
    internal suspend fun reportContentOpened(chat: Long, message: Long) {
        if (!presenceForeground || connection.value != ProfileConnection.Ready || chat == 0L || message <= 0L) return
        val owner = messagingAccount
        if (owner <= 0) return
        val key = ContentOpen(sessionEpoch, chat, message)
        if (synchronized(contentReports) { contentReports.putIfAbsent(key, true) != null }) return
        var handled = false
        try {
            val result = messagingRequest(request("openMessageContent", "chat_id" to chat, "message_id" to message), owner)
            handled = result.optString("@type") == "ok"
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Reports never block playback or retry in the background. */ }
        finally { if (!handled) synchronized(contentReports) { contentReports.remove(key) } }
    }
    internal fun hasActionTarget(chatId: Long) = actionTargets[chatId]?.let { it.account == messagingAccount && it.epoch == sessionEpoch } == true
    private fun cacheActionTarget(chat: JSONObject) {
        val type = chat.optJSONObject("type") ?: return
        val peer = telegramPrivacyPeer(type.optString("@type"), type.optLong("user_id"))
        val owner = messagingAccount
        if (owner > 0) actionTargets[chat.optLong("id")] = ActionTarget(owner, sessionEpoch, peer)
    }
    private val debugUpdateTiming = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
    private class MessagingEnvelope(val epoch: Long, val value: JSONObject, val queuedAt: Long)
    // Preserve startup updates before the chat repository subscribes. There is exactly one consumer.
    private val messagingEvents = Channel<MessagingEnvelope>(Channel.UNLIMITED)
    internal val messagingUpdates = messagingEvents.receiveAsFlow()
        .filter { it.epoch == sessionEpoch && authorized }.map { event ->
            if (event.queuedAt != 0L) {
                val wait = android.os.SystemClock.elapsedRealtime() - event.queuedAt
                if (wait >= 100) SessionDiagnostics.mark(context, SessionEvent.DispatchDelayed, wait)
            }
            event.value
        }
    @Volatile private var authorized = false
    @Volatile private var sessionEpoch = 0L
    @Volatile private var profileRevision = 0L
    @Volatile private var selfId = 0L // Mutated only by the existing receive loop.
    private var selfPhotoId = 0
    private val vault = TdlibKeyVault(context)
    private val database = File(context.noBackupFilesDir, "telegram/database")
    private val files = File(context.noBackupFilesDir, "telegram/files")
    @Volatile private var clientId = 0
    @Volatile private var logoutConfirmed = false
    private var receiver: Job? = null
    private var networkMonitor: Job? = null

    override suspend fun start() = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            if (clientId != 0) return@withLock
            val configuration = try { TelegramConfiguration.load(context) } catch (_: Exception) {
                publishAuthorization(AuthStep.SetupRequired("Add your Telegram API ID and hash to the ignored telegram.properties file, then rebuild. See docs/TDLIB_AUTH.md.")); return@withLock
            }
            try {
                // Only synchronous documented functions are used with execute. Suppress native logs before any credentials.
                JsonClient.execute(request("setLogStream", "log_stream" to request("logStreamEmpty")).toString())
                JsonClient.execute(request("setLogVerbosityLevel", "new_verbosity_level" to 0).toString())
                clientId = JsonClient.createClientId()
                SessionDiagnostics.mark(context, SessionEvent.ClientCreated)
            } catch (_: LinkageError) {
                publishAuthorization(AuthStep.SetupRequired("The official TDLib native library is unavailable for this device. Build/import the verified Android library described in docs/TDLIB_AUTH.md.")); return@withLock
            }
            logoutConfirmed = false
            initializingClient = 0
            publishAuthorization(AuthStep.Starting)
            val id = clientId
            receiver = scope.launch(Dispatchers.IO) {
                try {
                    while (isActive && clientId == id) {
                        val raw = JsonClient.receive(.5) ?: continue // Blocking official TDLib receive, not busy polling.
                        val json = JSONObject(raw)
                        if (json.optInt("@client_id") != id) continue
                        val extra = json.optLong("@extra", -1)
                        if (extra != -1L) {
                            pending.remove(extra)?.let { waiting ->
                                if (waiting.type == "getChat" && waiting.epoch == sessionEpoch && authorized && json.optString("@type") == "chat") cacheActionTarget(json)
                                if (waiting.type == "getMe" && waiting.epoch == sessionEpoch && authorized &&
                                    (selfId == 0L || waiting.profileRevision == profileRevision) && json.optString("@type") == "user") {
                                    publishCurrentUser(json)
                                }
                                waiting.result.complete(json)
                            }
                            continue
                        }
                        when (json.optString("@type")) {
                            "updateNewChat" -> json.optJSONObject("chat")?.let(::cacheActionTarget)
                            "updateUser" -> json.optJSONObject("user")?.let { user ->
                                if (authorized && selfId != 0L && user.optLong("id") == selfId) publishCurrentUser(user)
                            }
                            "updateFile" -> json.optJSONObject("file")?.let { file ->
                                if (authorized && selfPhotoId != 0 && file.optInt("id") == selfPhotoId)
                                    mapProfileFile(file, files, database)?.let { profileEvents.emit(ProfileUpdate.Photo(it)) }
                            }
                            "updateConnectionState" -> {
                                val next = mapProfileConnection(json.optJSONObject("state") ?: JSONObject())
                                if (next != connectionState.value) com.vector.messenger.notifications.PushDiagnostics.event("TDLIB_CONNECTION_STATE state=${next.name}")
                                if (next != connectionState.value) SessionDiagnostics.mark(context, when (next) {
                                    ProfileConnection.Ready -> SessionEvent.ConnectionReady
                                    ProfileConnection.Updating -> SessionEvent.ConnectionUpdating
                                    ProfileConnection.Connecting -> SessionEvent.ConnectionConnecting
                                    else -> SessionEvent.ConnectionWaiting
                                })
                                connectionState.value = next
                                if (next == ProfileConnection.Ready) { refreshPresence(verify = true); refreshUploadPolicy() }
                            }
                        }
                        if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && json.optString("@type") in setOf("updateNewMessage", "updateActiveNotifications", "updateNotificationGroup"))
                            android.util.Log.d("DefaultNotificationTrace", "TDLib received ${json.optString("@type")} authorized=$authorized")
                        if (json.optString("@type") in notificationTypes) {
                            if (authorized) notificationEvents.send(NotificationEnvelope(sessionEpoch, json))
                            else if (json.optString("@type") in pushNotificationTypes) restoringNotificationUpdates.addLast(json)
                        }
                        if (authorized && json.optString("@type") == "updateMessageSendSucceeded") refreshPresence(verify = true)
                        if (authorized && json.optString("@type") in messagingTypes) messagingEvents.send(MessagingEnvelope(sessionEpoch, json, if (debugUpdateTiming) android.os.SystemClock.elapsedRealtime() else 0L))
                        if (authorized && json.optString("@type") in mediaTypes) mediaEvents.emit(json)
                        if (authorized && json.optString("@type") in expressionTypes) expressionEvents.emit(AvatarEnvelope(sessionEpoch, json))
                        if (authorized && json.optString("@type") in activityTypes) activityEvents.emit(AvatarEnvelope(sessionEpoch, json))
                        if (authorized && json.optString("@type") in storyTypes) storyEvents.emit(AvatarEnvelope(sessionEpoch, json))
                        if (json.optString("@type") in callTypes) {
                            if (authorized) callEvents.send(AvatarEnvelope(sessionEpoch, json))
                            else if (restoringCallUpdates.size < 64) restoringCallUpdates.addLast(json)
                        }
                        if (authorized && json.optString("@type") in contactLibraryTypes) contactLibraryEvents.emit(AvatarEnvelope(sessionEpoch, json))
                        if (authorized && json.optString("@type") in avatarTypes) avatarEvents.emit(AvatarEnvelope(sessionEpoch, json))
                        if (authorized && (json.optString("@type") == "updateUserPrivacySettingRules" || json.optString("@type") == "updateUser")) ghostEvents.emit(json)
                        if (json.optString("@type") != "updateAuthorizationState") continue
                        val auth = json.getJSONObject("authorization_state")
                        authorized = auth.optString("@type") == "authorizationStateReady"
                        if (!authorized) {
                            sessionEpoch++; selfId = 0; selfPhotoId = 0
                            storyReportLeases.clear()
                            quietUploadChats.clear()
                            possibleUploadAnnouncements.clear()
                            synchronized(contentReports) { contentReports.clear() }
                            coreAccountState.value = null
                            actionTargets.clear()
                            while (messagingEvents.tryReceive().isSuccess) { /* Discard prior-session account data. */ }
                        }
                        if (auth.optString("@type") in setOf("authorizationStateWaitPhoneNumber", "authorizationStateLoggingOut", "authorizationStateClosed")) {
                            restoringCallUpdates.clear()
                            restoringNotificationUpdates.clear()
                        }
                        when (auth.optString("@type")) {
                            "authorizationStateLoggingOut" -> { logoutConfirmed = true; publishAuthorization(AuthStep.LoggingOut) }
                            "authorizationStateReady" -> {
                                logoutConfirmed = false
                                SessionDiagnostics.mark(context, SessionEvent.AuthorizationReady)
                                // Early active/push notifications belong to this restored database. Bind them
                                // to the ready session, not intermediate authorization-state epochs.
                                while (restoringNotificationUpdates.isNotEmpty()) notificationEvents.send(NotificationEnvelope(sessionEpoch, restoringNotificationUpdates.removeFirst()))
                                while (restoringCallUpdates.isNotEmpty()) callEvents.send(AvatarEnvelope(sessionEpoch, restoringCallUpdates.removeFirst()))
                                publishAuthorization(AuthStep.Ready)
                            }
                            "authorizationStateWaitTdlibParameters" -> if (initializingClient != id) {
                                initializingClient = id
                                val revision = publishAuthorization(AuthStep.Starting)
                                scope.launch(Dispatchers.IO) { initialize(configuration, id, revision) }
                            }
                            "authorizationStateClosed" -> {
                                lifecycle.withLock {
                                    SessionDiagnostics.mark(context, SessionEvent.ClientClosed)
                                    clientId = 0
                                    networkMonitor?.cancel(); networkMonitor = null
                                    pending.values.forEach { it.result.cancel() }; pending.clear()
                                    if (logoutConfirmed) {
                                        try { vault.clearAfterLogout() }
                                        catch (_: Exception) { publishAuthorization(AuthStep.SetupRequired("Logout completed, but local key cleanup failed. Restart the app before signing in again.")); return@launch }
                                    }
                                    publishAuthorization(AuthStep.Closed)
                                }
                            }
                            else -> publishAuthorization(mapAuthorization(auth))
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { publishAuthorization(AuthStep.SetupRequired("Telegram stopped unexpectedly. Restart the application; existing session data has been preserved.")) }
                finally { SessionDiagnostics.mark(context, SessionEvent.ReceiverStopped) }
            }
            // The first asynchronous request starts TDLib update delivery; auth updates remain the source of truth.
            JsonClient.send(id, request("getAuthorizationState").toString())
        }
    }

    /** An unbounded FIFO keeps early updates even before the repository subscribes. */
    private fun publishAuthorization(step: AuthStep, expectedRevision: Long? = null): Long = synchronized(authGuard) {
        if (expectedRevision != null && authRevision != expectedRevision) return@synchronized authRevision
        authWatchdog?.cancel(); authWatchdog = null
        authStep = step
        resendDeadline = android.os.SystemClock.elapsedRealtime() + ((step as? AuthStep.Code)?.resendAfterSeconds ?: 0) * 1000L
        authRevision++
        check(events.trySend(step).isSuccess)
        authDiagnostics.state(step)
        authRevision
    }

    private suspend fun initialize(configuration: TelegramConfiguration, client: Int, revision: Long) {
        try {
            val key = vault.loadOrCreate(database)
            try {
                check(database.exists() || database.mkdirs())
                check(files.exists() || files.mkdirs())
                // Submit parameters first: TDLib queues pre-authentication setOption requests
                // until this completes. Awaiting an option here would deadlock initialization.
                val parameters = request("setTdlibParameters",
                    "use_test_dc" to false, "database_directory" to database.absolutePath, "files_directory" to files.absolutePath,
                    "database_encryption_key" to Base64.encodeToString(key, Base64.NO_WRAP),
                    "use_file_database" to true, "use_chat_info_database" to true, "use_message_database" to true,
                    "use_secret_chats" to false,
                    "api_id" to configuration.apiId, "api_hash" to configuration.apiHash,
                    "system_language_code" to Locale.getDefault().toLanguageTag(), "device_model" to Build.MODEL,
                    "system_version" to Build.VERSION.RELEASE, "application_version" to "DEFAULT 0.1.0")
                val result = send(parameters, client)
                if (result.optString("@type") == "error") {
                    val failure = mapTdlibFailure(result)
                    authDiagnostics.result("setTdlibParameters", "rejected", 0, failure, result.optInt("code"))
                    publishAuthorization(AuthStep.SetupRequired(if (failure == AuthFailure.InvalidConfiguration) failure.description else
                        "Telegram initialization was rejected. Check the API configuration and original storage key; existing data has been preserved."), revision)
                } else if (clientId == client) observeNetwork()
            } finally { key.fill(0) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { publishAuthorization(AuthStep.SetupRequired(AuthFailure.Storage.description), revision) }
    }

    private fun observeNetwork() {
        if (networkMonitor?.isActive == true) return
        val client = clientId
        networkMonitor = scope.launch(Dispatchers.IO) {
            try {
                telegramNetworkChanges(context).collect { hint ->
                    if (clientId != client) return@collect
                    com.vector.messenger.notifications.PushDiagnostics.network(hint.type, hint.validated)
                    com.vector.messenger.notifications.PushDiagnostics.event("ANDROID_NETWORK_CHANGED")
                    SessionDiagnostics.mark(context, SessionEvent.NetworkChanged)
                    try {
                        val result = send(request("setNetworkType", "type" to request(hint.type)))
                        if (result.optString("@type") == "error") android.util.Log.w("DefaultConnectivity", "TDLib rejected a network hint")
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { android.util.Log.w("DefaultConnectivity", "Network hint failed; TDLib retains connection control") }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { android.util.Log.w("DefaultConnectivity", "Android connectivity monitoring unavailable") }
        }
    }

    override suspend fun execute(action: AuthAction): AuthFailure? = withContext(Dispatchers.IO) {
        val type = action.toRequest().optString("@type")
        if (!authRequests.tryLock()) { authDiagnostics.result(type, "not_sent_busy", 0); return@withContext AuthFailure.Unavailable }
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            val revision = synchronized(authGuard) {
                if (clientId == 0 || !authStep.accepts(action) ||
                    (action == AuthAction.Resend && authStep is AuthStep.Code && started < resendDeadline)) null else authRevision
            }
            if (revision == null) { authDiagnostics.result(type, "not_sent_state", 0); return@withContext AuthFailure.Unavailable }
            authDiagnostics.result(type, "sent", 0)
            val result = send(action.toRequest())
            if (result.optString("@type") == "error") {
                mapTdlibFailure(result).also { authDiagnostics.result(type, "rejected", android.os.SystemClock.elapsedRealtime() - started, it, result.optInt("code")) }
            } else {
                authDiagnostics.result(type, "accepted", android.os.SystemClock.elapsedRealtime() - started)
                synchronized(authGuard) {
                    if (authRevision == revision) {
                        authWatchdog?.cancel()
                        authWatchdog = scope.launch {
                            delay(15_000)
                            synchronized(authGuard) { if (authRevision == revision) authDiagnostics.result(type, "accepted_no_state_change", 15_000) }
                        }
                    }
                }
                null
            }
        } catch (_: TimeoutCancellationException) { authDiagnostics.result(type, "timeout", android.os.SystemClock.elapsedRealtime() - started, AuthFailure.Network); AuthFailure.Network }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { authDiagnostics.result(type, "failed", android.os.SystemClock.elapsedRealtime() - started, AuthFailure.Unavailable); AuthFailure.Unavailable }
        finally { authRequests.unlock() }
    }

    private suspend fun publishCurrentUser(json: JSONObject) {
        // A malformed optional profile must never terminate the authentication receive loop.
        val profile = try { mapProfile(json, files, database) } catch (_: Exception) { return }
        val ownerChanged = selfId != profile.id
        selfId = profile.id; selfPhotoId = profile.photo?.fileId ?: 0; profileRevision++
        if (ownerChanged) refreshPresence()
        if (authorized) coreAccountState.value = profile.id.takeIf { it > 0 }
        profileEvents.emit(ProfileUpdate.CurrentUser(profile))
    }

    override suspend fun getMe(): TelegramProfile = profileRequest {
        mapProfile(checkedProfileRequest(request("getMe")), files, database)
    }

    override suspend fun downloadPhoto(fileId: Int): ProfilePhoto = profileRequest {
        require(fileId > 0)
        mapProfileFile(checkedProfileRequest(request("downloadFile", "file_id" to fileId, "priority" to 1,
            "offset" to 0, "limit" to 0, "synchronous" to false)), files, database)
            ?: throw ProfileRequestException(ProfileFailure.Unavailable)
    }

    private suspend fun checkedProfileRequest(payload: JSONObject): JSONObject {
        if (!authorized || clientId == 0) throw ProfileRequestException(ProfileFailure.Unavailable)
        val result = send(payload)
        if (result.optString("@type") == "error") throw ProfileRequestException(
            if (mapTdlibFailure(result) == AuthFailure.Network) ProfileFailure.Network else ProfileFailure.Unavailable)
        return result
    }

    internal suspend fun messagingRequest(payload: JSONObject, expectedAccount: Long? = null): JSONObject =
        messagingRequest(payload, expectedAccount, ReadReportOrigin.Automatic)

    internal suspend fun markMessagesRead(owner: Long, chat: Long, ids: List<Long>, fromNotification: Boolean = false): JSONObject =
        messagingRequest(request("viewMessages", "chat_id" to chat, "message_ids" to JSONArray(ids),
            "source" to request(if (fromNotification) "messageSourceNotification" else "messageSourceChatHistory"),
            "force_read" to true), owner, ReadReportOrigin.Explicit)

    internal suspend fun reportReadInteraction(owner: Long, chat: Long, id: Long, origin: ReadReportOrigin): Boolean {
        if (connection.value != ProfileConnection.Ready) return false
        val result = messagingRequest(request("viewMessages", "chat_id" to chat, "message_ids" to JSONArray().put(id),
            "source" to request("messageSourceChatHistory"), "force_read" to true), owner, origin)
        return (result.optString("@type") == "ok" && !result.optBoolean("@default_read_suppressed")).also {
            if (it) refreshPresence(verify = true)
        }
    }

    private suspend fun messagingRequest(payload: JSONObject, expectedAccount: Long?, readOrigin: ReadReportOrigin): JSONObject = withContext(Dispatchers.IO) {
        if (expectedAccount != null && selfId != expectedAccount) throw com.vector.core.messaging.MessagingException(com.vector.core.messaging.MessagingFailure.Unavailable, com.vector.core.provider.ProviderError.AccountUnavailable, false)
        if (!authorized || clientId == 0) throw com.vector.core.messaging.MessagingException(com.vector.core.messaging.MessagingFailure.Unavailable, com.vector.core.provider.ProviderError.AuthenticationRequired, false)
        val epoch = sessionEpoch
        val result = try { send(payload, readOrigin = readOrigin, expectedOwner = expectedAccount, expectedEpoch = epoch) }
        catch (_: TimeoutCancellationException) { throw com.vector.core.messaging.MessagingException(com.vector.core.messaging.MessagingFailure.Network) }
        if (epoch != sessionEpoch || !authorized) throw com.vector.core.messaging.MessagingException(com.vector.core.messaging.MessagingFailure.Unavailable, com.vector.core.provider.ProviderError.AccountUnavailable, true)
        result
    }
    internal fun messagingPhoto(file: JSONObject) = mapProfileFile(file, files, database)

    private val messagingTypes = setOf("updateNewChat", "updateChatPosition", "updateChatDraftMessage", "updateChatLastMessage", "updateChatTitle", "updateChatPhoto",
        "updateChatReadInbox", "updateChatReadOutbox", "updateChatPermissions", "updateChatHasProtectedContent", "updateNewMessage",
        "updateMessageSendSucceeded", "updateMessageSendFailed", "updateMessageContent", "updateMessageEdited", "updateMessageInteractionInfo", "updateMessageIsPinned", "updateDeleteMessages", "updateFile", "updateUser", "updateSupergroup")

    private suspend fun <T> profileRequest(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try { block() }
        catch (_: TimeoutCancellationException) { throw ProfileRequestException(ProfileFailure.Network) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: ProfileRequestException) { throw failure }
        catch (_: Exception) { throw ProfileRequestException(ProfileFailure.Unavailable) }
    }

    /** Returns an explicit local suppression/block result before TDLib can queue the report. */
    private suspend fun guardPrivacyReport(payload:JSONObject,owner:Long,epoch:Long):JSONObject? {
        val type=payload.optString("@type")
        if(type!="openStory" && type!="closeStory" && type!="openMessageContent")return null
        if(owner<=0L)return request("error","code" to 403,"message" to "Privacy policy is not ready")
        val story=type!="openMessageContent"
        val chat=payload.optLong(if(story)"story_poster_chat_id" else "chat_id")
        val id=payload.optLong(if(story)"story_id" else "message_id")
        if(chat==0L || id<=0L)return request("error","code" to 400,"message" to "Invalid report target")
        val target=com.vector.messenger.telegram.provider.telegramReportTarget(story,chat,id)
        if(type=="closeStory")return if(storyReportLeases.close(owner,epoch,target))null else request("ok","@default_report_suppressed" to true)
        val conversation=send(request("getChat","chat_id" to chat),expectedOwner=owner,expectedEpoch=epoch)
        if(conversation.optString("@type")!="chat")return request("error","code" to 503,"message" to "Unable to verify media privacy")
        val chatType=conversation.optJSONObject("type")
        val peer=telegramPrivacyPeer(chatType?.optString("@type").orEmpty(),chatType?.optLong("user_id") ?: 0L)
        var protected=conversation.optBoolean("has_protected_content") || restricted(conversation) || conversation.optJSONObject("type")?.optString("@type")=="chatTypeSecret"
        val feature=if(story) {
            val value=send(request("getStory","story_poster_chat_id" to chat,"story_id" to id.toInt(),"only_local" to false),expectedOwner=owner,expectedEpoch=epoch)
            if(value.optString("@type")!="story")return request("error","code" to 503,"message" to "Unable to verify Story privacy")
            protected=protected || !value.optBoolean("can_be_forwarded") || value.optBoolean("is_live")
            PrivacyCapability.StoryViewReporting
        } else {
            val value=send(request("getMessage","chat_id" to chat,"message_id" to id),expectedOwner=owner,expectedEpoch=epoch)
            if(value.optString("@type")!="message")return request("error","code" to 503,"message" to "Unable to verify media privacy")
            val content=value.optJSONObject("content")
            // These playback UI paths do not implement view-once or self-destruct sequencing.
            if (value.optJSONObject("self_destruct_type") != null || value.optJSONObject("ephemeral_content") != null ||
                value.optDouble("self_destruct_in", 0.0) > 0 || content?.optBoolean("is_secret") == true)
                return request("error", "code" to 403, "message" to "Ephemeral content requires a dedicated viewer")
            if (value.optBoolean("is_outgoing") || content?.optBoolean("is_listened") == true || content?.optBoolean("is_viewed") == true)
                return request("ok")
            protected=protected || restricted(value) || value.optJSONObject("self_destruct_type")!=null || value.optJSONObject("ephemeral_content")!=null ||
                value.optDouble("self_destruct_in",0.0)>0 || value.optDouble("auto_delete_in",0.0)>0 || content?.optBoolean("is_secret")==true
            val properties=send(request("getMessageProperties","chat_id" to chat,"message_id" to id),expectedOwner=owner,expectedEpoch=epoch)
            if(properties.optString("@type")!="messageProperties")return request("error","code" to 503,"message" to "Unable to verify media privacy")
            protected=protected || properties.optBoolean("has_protected_content_by_current_user") || properties.optBoolean("has_protected_content_by_other_user")
            com.vector.messenger.telegram.provider.telegramContentReportCapability(content?.optString("@type").orEmpty()) ?: return null
        }
        val decision=privacyReportPolicy(TelegramIds.account(owner),peer,feature,target,protected)
        return when(decision) {
            PrivacyReportDecision.Allow->null
            PrivacyReportDecision.Suppress->request("ok","@default_report_suppressed" to true)
            PrivacyReportDecision.Block->request("error","code" to 403,"message" to "Privacy reporting is blocked; protected content or local policy could not be verified")
        }
    }

    private suspend fun send(payload: JSONObject, expectedClient: Int = clientId,
        readOrigin: ReadReportOrigin = ReadReportOrigin.Automatic, expectedOwner: Long? = null, expectedEpoch: Long? = null): JSONObject {
        check(expectedClient != 0 && clientId == expectedClient)
        if((expectedOwner!=null && expectedOwner!=messagingAccount) || (expectedEpoch!=null && expectedEpoch!=sessionEpoch))
            throw com.vector.core.messaging.MessagingException(com.vector.core.messaging.MessagingFailure.Unavailable,com.vector.core.provider.ProviderError.AccountUnavailable,false)
        val type = payload.optString("@type")
        val reportOwner=messagingAccount;val reportEpoch=sessionEpoch
        if (type == "sendMessage" || type == "sendMessageAlbum" || type == "resendMessages") {
            val chat = payload.optLong("chat_id")
            val content = payload.optJSONObject("input_message_content")?.optString("@type")
            if (type != "sendMessage" || content in setOf("inputMessagePhoto", "inputMessageVideo", "inputMessageVideoNote",
                    "inputMessageVoiceNote", "inputMessageAudio", "inputMessageDocument", "inputMessageAnimation", "inputMessageSticker")) {
                if (reportOwner > 0L && chat != 0L && !hasActionTarget(chat)) {
                    try { withTimeoutOrNull(1_500) { send(request("getChat", "chat_id" to chat), expectedOwner = reportOwner, expectedEpoch = reportEpoch) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { }
                }
                if (reportOwner > 0L && reportOwner == messagingAccount && reportEpoch == sessionEpoch && chat != 0L) {
                    quietUploadChats.remove(chat, reportEpoch)
                    val target = actionTargets[chat]?.takeIf { it.account == reportOwner && it.epoch == reportEpoch }
                    if (target != null && listOf(GhostActivity.Uploading, GhostActivity.UploadingRecording).any {
                            actionPolicy(TelegramIds.account(reportOwner), target.peer, it)
                        }) possibleUploadAnnouncements[chat] = reportEpoch
                }
                withTimeoutOrNull(1_500) { syncUploadPolicy(reportOwner, reportEpoch) }
            }
        }
        guardPrivacyReport(payload,reportOwner,reportEpoch)?.let {return it}
        if (type == "openMessageContent" && (!presenceForeground || connection.value != ProfileConnection.Ready))
            return request("error", "code" to 503)
        if((type=="openStory" || type=="closeStory" || type=="openMessageContent") && (reportOwner!=messagingAccount || reportEpoch!=sessionEpoch))
            throw com.vector.core.messaging.MessagingException(com.vector.core.messaging.MessagingFailure.Unavailable,com.vector.core.provider.ProviderError.AccountUnavailable,false)
        val onlineValue = payload.optJSONObject("value")
        if(type=="setOption" && payload.optString("name")=="online" &&
            com.vector.messenger.telegram.provider.telegramEnablesOnline(onlineValue?.optString("@type"), onlineValue?.optBoolean("value") == true)) {
            val owner=messagingAccount
            if(owner==0L || !presenceForeground || !onlinePolicy(TelegramIds.account(owner)))return request("ok","@default_online_suppressed" to true)
        }
        if (!telegramMayReportRead(type, readOrigin) {
                val owner = messagingAccount
                val epoch = sessionEpoch
                val target = actionTargets[payload.optLong("chat_id")]?.takeIf { it.account == owner && it.epoch == epoch }
                owner != 0L && target != null && (if (readOrigin == ReadReportOrigin.Automatic)
                    readPolicy(TelegramIds.account(owner), target.peer) else connection.value == ProfileConnection.Ready &&
                    readInteractionPolicy(TelegramIds.account(owner), target.peer, readOrigin)) &&
                    owner == messagingAccount && epoch == sessionEpoch
            }) return request("ok", "@default_read_suppressed" to true)
        val activity = telegramGhostActivity(type, payload.optJSONObject("action")?.optString("@type"))
        if (activity != null && activity != GhostActivity.Cancel) {
            val owner = messagingAccount
            val epoch = sessionEpoch
            val target = actionTargets[payload.optLong("chat_id")]?.takeIf { it.account == owner && it.epoch == epoch }
            if (!presenceForeground || connection.value != ProfileConnection.Ready || owner == 0L ||
                !actionPolicy(AccountId(TelegramIds.provider, owner.toString()), target?.peer ?: -1L, activity) ||
                owner != messagingAccount || epoch != sessionEpoch) return request("ok", "@default_suppressed" to true)
        }
        currentCoroutineContext().ensureActive()
        if ((expectedOwner != null && expectedOwner != messagingAccount) || (expectedEpoch != null && expectedEpoch != sessionEpoch)) {
            throw com.vector.core.messaging.MessagingException(com.vector.core.messaging.MessagingFailure.Unavailable,
                com.vector.core.provider.ProviderError.AccountUnavailable, false)
        }
        val id = ids.incrementAndGet()
        val openedStory=if(type=="openStory")com.vector.messenger.telegram.provider.telegramReportTarget(true,payload.optLong("story_poster_chat_id"),payload.optLong("story_id")) else null
        if(openedStory!=null && !storyReportLeases.begin(reportOwner,reportEpoch,openedStory))return request("error","code" to 429,"message" to "Too many active Story viewers")
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = Pending(deferred, payload.optString("@type"), sessionEpoch, profileRevision)
        var accepted=false
        return try {
            JsonClient.send(expectedClient, payload.put("@extra", id).toString())
            withTimeout(45_000) { deferred.await() }.also {
                accepted = it.optString("@type") != "error"
            }
        } finally {
            pending.remove(id)
            if(openedStory!=null && !accepted)scope.launch(Dispatchers.IO) {
                try {send(request("closeStory","story_poster_chat_id" to payload.optLong("story_poster_chat_id"),"story_id" to payload.optInt("story_id")),expectedClient=expectedClient,expectedOwner=reportOwner,expectedEpoch=reportEpoch)}
                catch(_:Exception){ /* Never replay an uncertain open/view report. */ }
            }
        }
    }
}

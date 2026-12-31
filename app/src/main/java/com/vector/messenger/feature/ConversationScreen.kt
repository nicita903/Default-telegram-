package com.vector.messenger.feature

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import com.vector.messenger.design.DesignIcon as Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import com.vector.core.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.*
import com.vector.core.media.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import com.vector.messenger.telegram.contextActions
import com.vector.messenger.telegram.channelPinned
import com.vector.messenger.telegram.channelSearch
import com.vector.messenger.telegram.mapTelegramChat
import com.vector.messenger.telegram.voteInChannelPoll
import kotlinx.coroutines.CancellationException

@Composable
fun ConversationScreen(chatId: Long, viewModel: ChatsViewModel, scrollState: androidx.compose.foundation.lazy.LazyListState? = null,
    openLinkedChat: ((Long) -> Unit)? = null) {
    val session by viewModel.status.collectAsStateWithLifecycle()
    key(session.session) {
        CompositionLocalProvider(LocalExpressions provides if (session.live) viewModel.expressions else null) {
            ConversationContent(chatId, viewModel, scrollState, openLinkedChat)
        }
    }
}

@Composable
private fun ConversationContent(chatId: Long, viewModel: ChatsViewModel, scrollState: androidx.compose.foundation.lazy.LazyListState?,
    openLinkedChat: ((Long) -> Unit)?) {
    val allMessages by viewModel.messages.collectAsStateWithLifecycle()
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val messages = remember(allMessages, chatId) { allMessages.filter { it.chatId == chatId } }
    com.vector.messenger.telegram.SessionUiTimeline(messages.isNotEmpty(), conversation = true)
    val byId = remember(messages) { messages.associateBy { it.id } }
    val searched by viewModel.searchedChat.collectAsStateWithLifecycle()
    val chat = chats.find { it.id == chatId }
        ?: searched?.takeIf { it.first == status.session && it.second.id == chatId }?.second
    if (chat?.protectedContent == true) SecureSettingsWindow()
    val isChannel = status.live && chat?.kind == ChatKind.Channel
    val mediaViewModel = LocalMediaViewModel.current
    val rows = remember(messages, mediaViewModel) { conversationRows(messages, mediaViewModel != null) }
    val rowIds = remember(rows) { rows.map { it.newest.id } }
    val albumAnchors = remember(rows) { rows.albumAnchors() }
    val currentChannel by viewModel.currentChannel.collectAsStateWithLifecycle()
    val channel = currentChannel[chatId]?.takeIf { it.session == status.session }
    val channelCanPublish = channel?.detail?.channel?.canPublish == true
    val canCompose = !status.live || if (isChannel) channelCanPublish else chat?.canSend == true
    val channelClient = viewModel.expressions.takeIf { isChannel }
    val channelOwner = remember(channelClient, status.session) { channelClient?.messageAccount ?: 0L }
    var channelBusy by remember(chatId, status.session) { mutableStateOf(false) }
    var channelAttempted by remember(chatId, status.session) { mutableStateOf(false) }
    var pinnedPost by remember(chatId, status.session) { mutableStateOf<Message?>(null) }
    var threadPost by remember(chatId, status.session) { mutableStateOf<Long?>(null) }
    val library = viewModel.contactLibrary
    val currentChannelGroup by rememberUpdatedState(channel?.detail?.channelGroupId)
    LaunchedEffect(isChannel, chatId, status.session, channelOwner) {
        if (!isChannel || channelOwner == 0L) return@LaunchedEffect
        channelAttempted = false
        viewModel.updateChannel(chatId, status.session)
        channelAttempted = true
        pinnedPost = channelClient?.channelPinned(channelOwner, chatId)
        library?.updates?.collect { update ->
            val refresh = when (update.optString("@type")) {
                "updateChatNotificationSettings" -> update.optLong("chat_id") == chatId
                "updateSupergroup" -> update.optJSONObject("supergroup")?.optLong("id") == currentChannelGroup
                "updateSupergroupFullInfo" -> update.optLong("supergroup_id") == currentChannelGroup
                else -> false
            }
            if (refresh) viewModel.updateChannel(chatId, status.session)
            if (update.optString("@type") in setOf("updateMessageIsPinned", "updateDeleteMessages") &&
                update.optLong("chat_id") == chatId) pinnedPost = channelClient?.channelPinned(channelOwner, chatId)
        }
    }
    var draft by rememberSaveable(chatId, status.session, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    LaunchedEffect(chatId, status.session) {
        val session = status.session
        if (draft.text.isNotBlank()) viewModel.updateDraftPreview(chatId, session, draft.text)
        snapshotFlow { draft.text }.drop(1).collect { viewModel.updateDraftPreview(chatId, session, it) }
    }
    var editId by rememberSaveable(chatId, status.session) { mutableStateOf<Long?>(null) }
    var editDraft by rememberSaveable(chatId, status.session, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var replyTo by rememberSaveable(chatId, status.session) { mutableStateOf<Long?>(null) }
    var documents by rememberSaveable(chatId, status.session, stateSaver = DocumentDraftsSaver) {
        mutableStateOf<List<DocumentDraft>>(emptyList())
    }
    var documentPickerOwner by rememberSaveable(chatId, status.session) { mutableStateOf<Long?>(null) }
    var fileError by remember(status.session) { mutableStateOf<String?>(null) }
    var actionsFor by remember(status.session) { mutableStateOf<Long?>(null) }
    var actionAnchor by remember(chatId,status.session) { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var liftedMessage by remember(chatId,status.session) { mutableStateOf<Long?>(null) }
    var actionSource by remember(chatId,status.session) { mutableStateOf<(() -> androidx.compose.ui.geometry.Rect?)?>(null) }
    var selectText by remember(status.session) { mutableStateOf<String?>(null) }
    var preservedPhoto by remember(chatId,status.session) { mutableStateOf<Long?>(null) }
    val selection=remember(chatId,status.session){MessageSelection()}
    var forwardIds by remember(chatId,status.session){mutableStateOf<List<Long>?>(null)}
    var deleteTargets by remember(chatId,status.session) { mutableStateOf<List<MessageDeleteTarget>?>(null) }
    val messageIds = remember(messages) { messages.map { it.id } }
    val messageIdSet = remember(messageIds) { messageIds.toHashSet() }
    LaunchedEffect(selection, messageIdSet) {
        if (selection.active) selection.retain(messageIdSet)
    }
    LaunchedEffect(selection,chatId,status.session) {snapshotFlow {selection.count}.collect {viewModel.selectionHeader(chatId,status.session,it)}}
    LaunchedEffect(selection,viewModel) {viewModel.selectionExit.collect {if(it==chatId)selection.clear()}}
    DisposableEffect(selection,chatId,status.session) {onDispose {viewModel.selectionHeader(chatId,status.session,0)}}
    BackHandler(selection.active && deleteTargets==null && forwardIds==null && actionsFor==null){selection.clear()}
    val replyBecameLocal = byId[replyTo]?.localCopy == true
    LaunchedEffect(replyTo, replyBecameLocal) { if (replyBecameLocal) replyTo = null }
    val error by viewModel.error.collectAsStateWithLifecycle()
    val submitting by viewModel.submitting.collectAsStateWithLifecycle()
    val busy = chatId in submitting
    val photoError by viewModel.photoError.collectAsStateWithLifecycle()
    var selectedPhotos by rememberSaveable(chatId, status.session) { mutableStateOf(arrayListOf<String>()) }
    var photoCaption by rememberSaveable(chatId, status.session) { mutableStateOf("") }
    var photoRichCaption by rememberSaveable(chatId, status.session, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var pickerDismiss by remember(chatId, status.session) { mutableIntStateOf(0) }
    var photoDraftSource by rememberSaveable(chatId, status.session) { mutableStateOf("") }
    var photoAlbum by rememberSaveable(chatId, status.session) { mutableStateOf(true) }
    var photoUncertain by rememberSaveable(chatId, status.session) { mutableStateOf(false) }
    val attachmentDock = remember(chatId, status.session) { AttachmentDock() }
    var galleryOpen by rememberSaveable(chatId, status.session) { mutableStateOf(false) }
    var formats by rememberSaveable(chatId, status.session) { mutableStateOf(hashMapOf<String, PhotoQuality>()) }
    var choosingFiles by remember(chatId, status.session) { mutableStateOf(false) }
    var photoAccessError by remember(chatId, status.session) { mutableStateOf<String?>(null) }
    val listState = scrollState ?: key(chatId, status.session) { rememberLazyListState() }
    var composerHeight by remember(chatId, status.session) { mutableIntStateOf(0) }
    var composerChromeHeight by remember(chatId, status.session) { mutableIntStateOf(0) }
    val headerInset = LocalConversationHeaderInset.current
    val visibleTop = with(LocalDensity.current) { headerInset.toPx() }
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val attachmentKeyboard = LocalSoftwareKeyboardController.current
    val voiceViewModel = com.vector.messenger.feature.audio.LocalVoiceViewModel.current
    val voiceState by remember(voiceViewModel) {
        voiceViewModel?.state ?: kotlinx.coroutines.flow.MutableStateFlow(com.vector.core.audio.RecordingState())
    }.collectAsStateWithLifecycle()
    val videoNotes = com.vector.messenger.feature.video.LocalVideoNotes.current
    val videoState by (videoNotes?.state ?: remember { kotlinx.coroutines.flow.MutableStateFlow(com.vector.messenger.feature.video.VideoNoteState()) }).collectAsStateWithLifecycle()
    val videoBusy = videoState.chat == chatId && videoState.phase != com.vector.messenger.feature.video.VideoNotePhase.Idle
    val recording = videoBusy || voiceState.chatId == chatId && voiceState.phase != com.vector.core.audio.RecordingPhase.Idle &&
        voiceState.phase != com.vector.core.audio.RecordingPhase.Failed && voiceState.phase != com.vector.core.audio.RecordingPhase.Uncertain
    LaunchedEffect(voiceViewModel, chatId, status.session) {
        voiceViewModel?.accepted?.collect { accepted -> if (accepted.chatId == chatId && replyTo == accepted.replyTo) replyTo = null }
    }
    LaunchedEffect(videoNotes, chatId, status.session) {
        videoNotes?.accepted?.collect { (chat, reply) -> if (chat == chatId && replyTo == reply) replyTo = null }
    }
    val videoMessages by rememberUpdatedState(byId)
    var automaticVideo by remember(chatId, status.session) { mutableStateOf<Long?>(null) }
    LaunchedEffect(listState, chatId, status.session, visibleTop) {
        snapshotFlow {
            val layout = listState.layoutInfo
            if (listState.isScrollInProgress) null else layout.visibleItemsInfo.firstOrNull { item ->
                val visible = conversationVisiblePixels(item.offset, item.size, layout.viewportStartOffset, layout.viewportEndOffset, visibleTop.toInt(), composerHeight)
                item.size > 0 && visible.toFloat() / item.size >= .65f && videoMessages[item.key as? Long]?.media?.kind == MediaKind.VideoNote
            }?.key as? Long
        }.collect { automaticVideo = it }
    }
    var mediaSelection by rememberSaveable(chatId, status.session) { mutableStateOf<Long?>(null) }
    val toolRequest by viewModel.chatTool.collectAsStateWithLifecycle()
    var chatTool by rememberSaveable(chatId, status.session) { mutableStateOf<String?>(null) }
    var chatSearch by rememberSaveable(chatId, status.session) { mutableStateOf("") }
    val mediaItems = remember(messages, chat?.protectedContent) {
        messages.mapNotNull { message -> message.media?.takeIf { !message.restricted }?.let {
            MediaItem(chatId, message.id, it, message.canSave && chat?.protectedContent != true)
        } }
    }
    val mediaByMessage = remember(mediaItems) { mediaItems.associateBy { it.messageId } }
    val scope = rememberCoroutineScope()
    val mediaErrors = mediaViewModel?.error?.collectAsStateWithLifecycle()
    var fileToSave by remember(chatId, status.session) { mutableStateOf<MediaItem?>(null) }
    var fileToInstall by remember(chatId, status.session) { mutableStateOf<MediaItem?>(null) }
    var fileToShare by remember(chatId, status.session) { mutableStateOf<MediaItem?>(null) }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = fileToSave
        fileToSave = null
        val destination = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && selected != null && destination != null &&
            mediaByMessage[selected.messageId]?.takeIf { it.exportAllowed }?.media?.file?.id == selected.media.file.id) {
            mediaViewModel?.saveDocument(context, selected, destination)
        }
    }
    fun openDocument(item: MediaItem) {
        if (DocumentFormat.of(item.media.name, item.media.mime) == DocumentFormat.Apk) fileToInstall = item
        else mediaViewModel?.external(context, item, share = false)
    }
    fun documentTap(item: MediaItem, transfer: DocumentTransfer) {
        val vm = mediaViewModel ?: return
        when (transfer.phase) {
            DownloadPhase.Complete -> if (item.exportAllowed) openDocument(item)
            DownloadPhase.Queued, DownloadPhase.Downloading -> vm.pause(item.media.file.id)
            else -> if (transfer.canDownload) vm.download(item)
        }
    }
    var linkActions by remember(chatId, status.session) { mutableStateOf<LinkActions?>(null) }
    val reactingChats by viewModel.reactingChats.collectAsStateWithLifecycle()
    val autoScroll = rememberConversationScroll(chatId, status.session, listState, viewModel, rowIds, albumAnchors, history,
        suspended = liftedMessage != null || selection.active || actionsFor != null || selectText != null ||
            forwardIds != null || deleteTargets != null || linkActions != null || chatTool != null ||
            threadPost != null || mediaSelection != null || galleryOpen || chatId in reactingChats)
    fun openLink(link: ConversationLink, canExport: Boolean, confirmed: Boolean = false) {
        if (link.confirm && !confirmed) {
            linkActions = LinkActions(link, canExport, confirmation = true)
            return
        }
        linkActions = null
        scope.launch {
            try {
                val client = viewModel.expressions
                val linkedId = if (status.live && openLinkedChat != null && client != null) {
                    try {
                        when {
                            link.userId != null -> client.rpc("createPrivateChat", "user_id" to link.userId, "force" to false).optLong("id")
                            link.username != null -> {
                                val result = client.rpc("searchPublicChat", "username" to link.username)
                                if (viewModel.status.value.session != status.session || result.optLong("id") == 0L) 0L
                                else mapTelegramChat(result) { null }.chat.also(viewModel::rememberSearchedChat).id
                            }
                            else -> 0L
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { 0L }
                } else 0L
                if (viewModel.status.value.session != status.session) return@launch
                if (linkedId != 0L && openLinkedChat != null) openLinkedChat(linkedId)
                else if (link.userId == null) context.launchConversationLink(link)
                else fileError = "This Telegram profile is unavailable."
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { fileError = "No application could open this link." }
        }
    }
    fun removeDocument(document: DocumentDraft) {
        documents = documents.filterNot { it.uri == document.uri }
        viewModel.releasePhotoSelection(listOf(document.uri))
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val owner = documentPickerOwner
        documentPickerOwner = null
        if (uris.isEmpty() || owner == null || viewModel.status.value.session != owner) return@rememberLauncherForActivityResult
        scope.launch {
            choosingFiles = true
            val alreadySelected = documents.mapTo(HashSet()) { it.uri } + selectedPhotos
            val candidates = uris.distinct().filterNot { it.toString() in alreadySelected }
            val selected = withContext(Dispatchers.IO) {
                candidates.take((100 - selectedPhotos.size).coerceAtLeast(0)).mapNotNull { uri ->
                    try { context.contentResolver.readDocumentDraft(uri) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
            }
            choosingFiles = false
            if (viewModel.status.value.session == owner && galleryOpen) {
                selectedPhotos = ArrayList((selectedPhotos + selected.map { it.uri }).distinct())
                documents = (documents + selected).distinctBy { it.uri }
                fileError = if (selected.size == candidates.size) null else "Some files were unavailable or exceeded the 100-item limit."
            } else viewModel.releasePhotoSelection(selected.map { it.uri })
        }
    }
    val colors = DefaultDesign.colors
    val selectionHaptic=LocalHapticFeedback.current
    val selectionAppearance=LocalAppearance.current
    fun enterSelection(id:Long,feedback:Boolean=true):Boolean {
        if(recording || galleryOpen) {fileError="Finish the active recording or attachment workflow before selecting messages.";return false}
        actionsFor=null
        val changed=if(selection.active)selection.add(id) else {selection.start(id);true}
        viewModel.stopTyping(chatId);attachmentKeyboard?.hide()
        if(changed && feedback && selectionAppearance.haptics)selectionHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        return true
    }
    LaunchedEffect(toolRequest) {
        val request = toolRequest?.takeIf { it.chatId == chatId } ?: return@LaunchedEffect
        if (request.name == "searchHit") {
            if (request.session == status.session) request.anchor?.let { id ->
                if (status.live) autoScroll.jumpToRemote(id) else autoScroll.jump(id)
            }
        } else if (request.name == "media") mediaSelection = mediaItems.lastOrNull { it.media.kind != MediaKind.Document }?.messageId
        else if(request.name=="select") {
            val id=(listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? Long)?.takeIf {byId[it]?.isService==false} ?: messages.lastOrNull {!it.isService}?.id
            if(id!=null)enterSelection(id)
        } else chatTool = request.name
        viewModel.consumeChatTool(request)
    }
    LaunchedEffect(status.session, chat?.protectedContent) { selectText = null; actionsFor = null }
    LifecycleStartEffect(chatId, status.session) {
        viewModel.enter(chatId)
        onStopOrDispose { viewModel.leave(chatId) }
    }
    val visibilityIds by rememberUpdatedState(rowIds)
    val visibleAlbums by rememberUpdatedState(remember(rows) {
        rows.filter { it.messages.size > 1 }.associate { it.newest.id to it.messages.map(Message::id) }
    })
    val visibilityIdSet by rememberUpdatedState(messageIdSet)
    val visibilityHistory by rememberUpdatedState(history)
    val visibilityLive by rememberUpdatedState(status.live)
    val conversationLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(listState, chatId, status.session, visibleTop, conversationLifecycle) {
        conversationLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            snapshotFlow {
                val current = visibilityIds
                val page = visibilityHistory
                val layout = listState.layoutInfo
                val ready = !autoScroll.restoring && !page.initializing && (page.chatId == null || page.chatId == chatId) &&
                    layout.matchesMessages(visibilityIds)
                val bottom = composerHeight
                val top = visibleTop.toInt()
                val readableViewport = (layout.viewportEndOffset - layout.viewportStartOffset - top - bottom).coerceAtLeast(1)
                var oldestVisibleIndex = -1
                val ids = if (!ready) emptyList() else buildList {
                    for (item in layout.visibleItemsInfo) {
                        val visible = conversationVisiblePixels(item.offset, item.size, layout.viewportStartOffset, layout.viewportEndOffset, top, bottom)
                        if (visible == 0) continue
                        oldestVisibleIndex = maxOf(oldestVisibleIndex, item.index)
                        val readableHeight = minOf(item.size, readableViewport)
                        val id = item.key as? Long
                        if (id != null && id in visibilityIdSet && readableHeight > 0 && visible.toFloat() / readableHeight >= .65f) add(id)
                    }
                }
                Triple(ids,
                    visibilityLive && shouldPrefetchHistory(oldestVisibleIndex,
                        current.size, ready, page.hasMore, page.loading, page.error != null),
                    ready && visibilityLive && ids.any { it == current.firstOrNull() } && !page.loading && page.error == null && page.hasNewer)
            }.collect { (ids, older, newer) ->
                viewModel.visible(chatId, ids)
                autoScroll.visible(ids.flatMap { visibleAlbums[it] ?: listOf(it) })
                if (older) viewModel.older(chatId) else if (newer) viewModel.newer(chatId)
            }
        }
    }
    fun submitSelectedPhotos(selection: List<String>, onAccepted: () -> Unit) {
        if (!galleryOpen || selection.isEmpty() || busy || photoUncertain) return
        val caption = photoCaption
        val reply = replyTo
        val session = status.session
        viewModel.sendPhotos(chatId, selection, caption, photoAlbum, reply, PhotoQuality.HD,
            photoRichCaption.customEmoji(), formats, documents.map { it.uri }.toSet()) { result ->
            if (viewModel.status.value.session == session) {
                val accepted = selection.take(result.accepted).toSet()
                documents.filter { it.uri in accepted }.forEach(::removeDocument)
                selectedPhotos = ArrayList(selectedPhotos.filterNot { it in accepted })
                photoUncertain = result.result == SendResult.Uncertain
                if (result.accepted > 0) {
                    photoCaption = ""
                    photoRichCaption = TextFieldValue()
                    if (draft.text == photoDraftSource) draft = TextFieldValue()
                    if (replyTo == reply) replyTo = null
                    onAccepted()
                    if (selectedPhotos.isEmpty()) galleryOpen = false
                }
            }
        }
    }
    val originalPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) photoAccessError = "Original access granted. Tap Send to confirm."
        else if (!granted) photoAccessError = "FILE requires original media access to preserve every byte, including metadata. Allow it in app permissions or choose Standard / HD."
    }
    fun sendSelectedPhotos(previewUri: String? = null, onAccepted: () -> Unit = {}) {
        if (!galleryOpen || busy || choosingFiles || photoUncertain) return
        val outgoing = previewUri?.let { listOf(it) } ?: selectedPhotos.toList()
        if (outgoing.isEmpty()) return
        photoAccessError = null
        if (outgoing.any { formats[it] == PhotoQuality.FILE } && androidx.core.content.ContextCompat.checkSelfPermission(context,
                android.Manifest.permission.ACCESS_MEDIA_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            originalPermission.launch(android.Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else submitSelectedPhotos(outgoing, onAccepted)
    }
    LaunchedEffect(recording, editId) { if (recording || editId != null) viewModel.stopTyping(chatId, notify = !recording) }
    val personalization = LocalPersonalization.current
    val appearance = LocalAppearance.current
    val wallpaperKey = if (status.live) personalization?.chatAppearanceKey(chatId) else null
    val entranceMotion = LocalAvatarMotion.current
    val entranceStrength = VectorMotionSpec.strength(appearance)
    // Only read progress during drawing. Keep history restoration and scroll offsets untouched.
    // Keep an interrupted entrance at its last visible phase while navigation fades it out.
    fun entranceProgress(): Float {
        val flight = entranceMotion?.flight ?: return 1f
        if (flight.chat != chatId) return 1f
        return if (flight.returning) flight.openedFraction else flight.progress.value
    }
    val historyAlpha = animateFloatAsState(if (status.live && autoScroll.restoring && history.error == null) 0f else 1f,
        ChatMotion.fade(appearance), label = "Restored conversation")
    // Both keyboards share the measured dock. Exclude it from the wallpaper crop
    // so the image fits the same viewport throughout a keyboard-to-emoji handoff.
    val density = LocalDensity.current
    val lightweightEffects = useLightweightEffects()
    val visibleStatusIds by remember(listState, visibleTop) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.mapNotNullTo(HashSet()) { item ->
                (item.key as? Long)?.takeIf { item.offset + item.size > visibleTop }
            }
        }
    }
    val swipeKeyboard = remember(chatId, status.session) { mutableStateOf<(() -> Unit)?>(null) }
    val keyboardLift = remember(chatId, status.session) { mutableFloatStateOf(0f) }
    val optionProgress = viewModel.optionProgress
    Box(Modifier.fillMaxSize().pullForKeyboard(listState, keyboardLift,
                enabled = swipeKeyboard.value != null && canCompose && !galleryOpen && !busy && !recording && !selection.active &&
                    actionsFor == null && mediaSelection == null && liftedMessage == null && !autoScroll.restoring && !history.initializing && history.atLatest && !history.hasNewer,
                bottom = { composerHeight }, open = { swipeKeyboard.value?.invoke() })) {
        ConversationTimeline(listState, wallpaperKey, { composerHeight }, { composerChromeHeight }, ::entranceProgress,
            extraTop = if (pinnedPost != null) 42.dp else 0.dp, historyAlpha = { historyAlpha.value },
            keyboardLift = { keyboardLift.floatValue }, optionProgress = { optionProgress.floatValue },
            gestures = Modifier.hideKeyboardInHistory(listState, chatId) { attachmentKeyboard?.hide() }.pointerInput(chatId) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    pickerDismiss++
                }
            }) {
            itemsIndexed(rows, key = { _, row -> row.newest.id }, contentType = { _, row ->
                val message = row.newest
                when {
                    row.messages.size > 1 -> "album"
                    message.isService -> "service"
                    message.attachment != null -> "attachment"
                    else -> message.media?.kind ?: "text"
                }
            }) { index, row ->
                val message = row.newest
                val previous = rows.getOrNull(index + 1)?.newest
                if (row.messages.size > 1 && mediaViewModel != null) {
                    val unread = if (history.chatId == chatId && row.messages.any { it.id == history.unreadMessageId })
                        history.initialUnreadCount else 0
                    val groupedAlbum = message.channelPost == null && unread == 0 &&
                        MessageGrouping.position(previous, row.oldest, null) == MessageGroupPosition.LAST
                    ConversationMessageRow(row.oldest, previous, groupedAlbum, unread,
                        if (lightweightEffects) Modifier else Modifier.animateItem(
                            fadeInSpec = if (autoScroll.restoring) null else ChatMotion.fade(appearance),
                            placementSpec = null, fadeOutSpec = ChatMotion.fade(appearance))) {
                        if (!message.outgoing && chat?.kind == ChatKind.Group) {
                            TelegramAvatar(message.senderName ?: chat.title, if (message.senderId != 0L) null else chat.photo,
                                28.dp, if (message.senderId != 0L) message.senderId else chat.id,
                                user = message.senderId != 0L && !message.senderIsChat)
                            Spacer(Modifier.width(8.dp))
                        }
                        Column {
                            if (!message.outgoing && !groupedAlbum && chat?.kind == ChatKind.Group) message.senderName?.let {
                                Text(it, color = colors.accent, style = MaterialTheme.typography.labelSmall)
                            }
                            ChannelAlbum(row, mediaByMessage, mediaViewModel, selection, liftedMessage,
                                onOpen = { mediaSelection = it }, onSelect = { enterSelection(it, feedback = false) },
                                onControl = { id, source ->
                                    actionSource = source
                                    actionAnchor = source()
                                    liftedMessage = id
                                    actionsFor = id
                                }) { post, albumContent ->
                                MessageBubble(post.copy(media = null), byId[post.replyTo], MessageGroupPosition.SINGLE,
                                    onActions = {}, onReply = {
                                        if (canCompose && !selection.active && !busy && !recording) { editId = null; replyTo = post.id }
                                    }, onReaction = { viewModel.react(chatId, post.id, it) },
                                    onCancelUpload = {}, onRetryUpload = {}, onOpenAttachment = {}, onMedia = {},
                                    mediaViewModel = null, mediaItem = null, statusVisible = message.id in visibleStatusIds,
                                    statusTransitions = viewModel.messageStatusTransitions, statusSession = status.session,
                                    pressHandled = true, selectionMode = selection.active,
                                    visualAttachment = albumContent != null, attachmentContent = albumContent,
                                    reactionsEnabled = false,
                                    onLink = if (selection.active) null else { link -> openLink(link, post.canSave && chat?.protectedContent != true) })
                            }
                            if (!selection.active && channelClient != null) row.messages.firstOrNull { it.channelPost?.comments != null }?.let { post ->
                                val count = post.channelPost?.comments ?: 0
                                DefaultAction(channelCommentLabel(count), { threadPost = post.id }, icon = VectorIcons.Chat,
                                    compact = true, modifier = Modifier.align(if (message.outgoing) Alignment.End else Alignment.Start))
                            }
                        }
                    }
                    return@itemsIndexed
                }
                val outgoing = message.outgoing
                val next = rows.getOrNull(index - 1)?.oldest
                val position = remember(message.id, message.senderId, message.senderIsChat, message.outgoing, message.date, message.isService,
                    previous?.id, previous?.date, previous?.senderId, previous?.senderIsChat, previous?.outgoing, previous?.isService,
                    next?.id, next?.date, next?.senderId, next?.senderIsChat, next?.outgoing, next?.isService) {
                    if (message.channelPost != null) {
                        val album = message.mediaAlbumId.takeUnless { it == 0L }
                        MessageGrouping.position(previous?.takeIf { album != null && it.mediaAlbumId == album },
                            message, next?.takeIf { album != null && it.mediaAlbumId == album })
                    } else MessageGrouping.position(previous, message, next)
                }
                val grouped = position == MessageGroupPosition.MIDDLE || position == MessageGroupPosition.LAST
                ConversationMessageRow(message, previous, grouped,
                    if (history.chatId == chatId && history.unreadMessageId == message.id) history.initialUnreadCount else 0,
                    if (lightweightEffects) Modifier else Modifier.animateItem(
                        fadeInSpec = if (autoScroll.restoring) null else ChatMotion.fade(appearance),
                        placementSpec = null, fadeOutSpec = ChatMotion.fade(appearance))) {
                    if (!outgoing && chat?.kind == ChatKind.Group) { TelegramAvatar(message.senderName ?: chat.title, if (message.senderId != 0L) null else chat.photo, 28.dp, if (message.senderId != 0L) message.senderId else chat.id, user = message.senderId != 0L && !message.senderIsChat); Spacer(Modifier.width(8.dp)) }
                    Column {
                    if (!outgoing && !grouped && chat?.kind == ChatKind.Group) message.senderName?.let { Text(it, color = colors.accent, style = MaterialTheme.typography.labelSmall) }
                    val statusVisible by remember(message.id, listState, visibleTop) {
                        derivedStateOf { message.id in visibleStatusIds }
                    }
                    val bubbleCoordinates=remember(message.id) { arrayOfNulls<LayoutCoordinates>(1) }
                    val linkHitTest = remember(message.id) { arrayOfNulls<(androidx.compose.ui.geometry.Offset) -> ConversationLink?>(1) }
                    val canExportLink = message.canSave && chat?.protectedContent != true && !message.localCopy
                    val pressure=rememberMessagePressure(message.id)
                    DisposableEffect(bubbleCoordinates) { onDispose { bubbleCoordinates[0]=null } }
                    val openControl:()->Unit={
                        if(selection.active) {
                            if(selection.add(message.id) && selectionAppearance.haptics)selectionHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } else {
                        actionSource={bubbleCoordinates[0]?.takeIf {it.isAttached}?.boundsInWindow()}
                        actionAnchor=actionSource?.invoke();liftedMessage=message.id;actionsFor=message.id
                        }
                    }
                    Box(Modifier.onGloballyPositioned { bubbleCoordinates[0]=it }.graphicsLayer { alpha=if(liftedMessage==message.id)0f else 1f }
                        .messagePressGestures(message.id,selection,pressure,
                            positionInWindow={point -> bubbleCoordinates[0]?.takeIf {it.isAttached}?.localToWindow(point) ?: point},
                            onControl=openControl,onSelect={enterSelection(message.id,feedback=false)},
                            onHoldAt = { point ->
                                val link = if (selection.active) null else linkHitTest[0]?.invoke(point)
                                if (link != null) linkActions = LinkActions(link, canExportLink) else openControl()
                            })) {
                    Box(Modifier.messagePressureVisual(pressure,DefaultDesign.messageShape(position,outgoing))) {
                    ArchiveMessagePalette(message.localCopy && message.localHighlight) {
                    MessageBubble(message, byId[message.replyTo], position, statusVisible = statusVisible, videoAutoplay = automaticVideo == message.id,
                        statusTransitions = viewModel.messageStatusTransitions, statusSession = status.session, pressHandled=true, selectionMode=selection.active,
                        onActions = openControl, onReply = { if (canCompose && !selection.active && !message.localCopy && !busy && !recording) { editId = null; replyTo = message.id } },
                        onReaction = { viewModel.react(chatId, message.id, it) },
                        onVote = if (channelClient != null && channel?.detail?.channel?.subscribed == true && !selection.active) { choices ->
                            scope.launch {
                                fileError = null
                                try { channelClient.voteInChannelPoll(channelOwner, chatId, message.id, choices) }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { fileError = "Telegram could not confirm the vote." }
                            }
                        } else null,
                        onCancelUpload = { viewModel.cancelPhotoSend(chatId, message.id) },
                        onRetryUpload = { viewModel.retry(chatId, message.id) },
                        mediaViewModel = mediaViewModel, mediaItem = mediaByMessage[message.id],
                        callUser = chat?.userId,
                        onDocument = ::documentTap,
                        onLink = if (message.restricted || message.localCopy) null else { link -> openLink(link, canExportLink) },
                        onLinkHitTest = { linkHitTest[0] = it },
                        onMedia = { mediaSelection = message.id },
                        onOpenAttachment = { attachment ->
                            try { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(attachment.uri.toUri(), attachment.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                            catch (_: ActivityNotFoundException) { fileError = "No application can open this file." }
                            catch (_: SecurityException) { fileError = "This file is no longer accessible. Choose it again." }
                        })
                    }
                    if (message.channelPost?.comments != null && !message.localCopy && !selection.active && channelClient != null) {
                        val count = message.channelPost?.comments ?: 0
                        DefaultAction(channelCommentLabel(count),
                            { threadPost = message.id }, icon = VectorIcons.Chat, compact = true)
                    }
                    if(selection.active)Box(Modifier.matchParentSize().clip(DefaultDesign.messageShape(position,outgoing))) {
                        MessageSelectionHighlight(message.id,selection)
                    }
                    }
                    }
                }
                }
            }
            if (status.live && (history.loading || history.error != null)) item(key = "history_controls") {
                Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                    if (history.loading) Text("Loading messages…", color = colors.secondary, style = MaterialTheme.typography.labelSmall)
                    else DefaultAction("Retry history", { if (history.hasNewer) viewModel.newer(chatId) else viewModel.older(chatId) }, icon = VectorIcons.Refresh, compact = true)
                }
            }
        }
        ConversationLatestButton(autoScroll.away || autoScroll.pending > 0 || !history.atLatest,
            autoScroll.pending, { composerHeight }) { autoScroll.latest() }
        pinnedPost?.let { post ->
            Box(Modifier.align(Alignment.TopCenter).padding(top = headerInset).height(42.dp)
                .fillMaxWidth().padding(horizontal = 12.dp).excludeModuleGestures().testTag("channel_pinned_post")) {
                ComposerControl(MaterialSymbols.Star, "Open pinned post", { autoScroll.jumpToRemote(post.id) },
                    enabled = !selection.active, label = "Pinned post", inset = { 0.dp })
            }
        }
        val reply = byId[replyTo]
        val editingMessage = editId
        ConversationComposerDock({ composerHeight = it }, ::entranceProgress, optionProgress = { optionProgress.floatValue }) {
        SelectionBottomHost(selection.active,toolbar={ready ->
            val count=selection.count
            SelectionToolbar(ready,status.live && viewModel.expressions!=null && count>0 && selection.ids().all {byId[it]?.localCopy==false},
                onForward={forwardIds=selection.ids().sorted()},
                onDelete={deleteTargets=selection.ids().mapNotNull {byId[it]?.let {m -> MessageDeleteTarget(m.id,m.localCopy)}}})
        },composer={ready,coreHeight ->
        if (isChannel && !channelCanPublish) {
            val info = channel?.detail?.channel
            val joined = info?.subscribed == true
            val label = when {
                channelBusy -> "Updating channel…"
                info?.canJoin == true -> "Join channel"
                joined -> if (channel?.detail?.muted == true) "Unmute" else "Mute"
                info == null -> if (channelAttempted) "Retry channel details" else "Loading channel…"
                else -> "Channel preview"
            }
            Column(Modifier.fillMaxWidth().excludeModuleGestures().navigationBarsPadding()
                .onSizeChanged { coreHeight(it.height); composerChromeHeight = it.height }) {
                (fileError ?: channel?.notice)?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = colors.secondary,
                    style = MaterialTheme.typography.labelSmall) }
                Box(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 12.dp)) {
                    ComposerControl(if (joined) MaterialSymbols.Notifications else MaterialSymbols.Add, label, {
                        scope.launch {
                            channelBusy = true
                            try {
                                if (info == null) viewModel.updateChannel(chatId, status.session)
                                else viewModel.channelOperation(chatId, status.session, if (joined) "mute" else "join")
                            } finally { channelBusy = false }
                        }
                    }, enabled = ready && !channelBusy && (joined || info?.canJoin == true || info == null && channelAttempted),
                        label = label, inset = { 0.dp }, modifier = Modifier.testTag("channel_action"))
                }
            }
        } else AdaptiveMessageInput(
            swipeKeyboard = swipeKeyboard,
            attachmentDock = if (galleryOpen) attachmentDock else null,
            attachmentTray = {
                key(chatId, status.session) {
                    val account = remember { viewModel.expressions?.messageAccount ?: 0L }
                    fun clearNotice() {
                        photoAccessError = null
                        fileError = null
                        viewModel.clearPhotoError()
                    }
                    fun closePicker() {
                        galleryOpen = false
                        selectedPhotos = arrayListOf()
                        clearNotice()
                    }
                    Box(Modifier.fillMaxWidth().layout { child, constraints ->
                        val available = (constraints.maxHeight - headerInset.roundToPx()).coerceAtLeast(0)
                        val tray = child.measure(constraints.copy(minHeight = 0, maxHeight = available))
                        layout(tray.width, tray.height) { tray.placeRelative(0, 0) }
                    }) {
                        AttachmentPicker(viewModel, attachmentDock, selectedPhotos, documents, formats,
                            photoRichCaption, photoAlbum, busy || choosingFiles, photoUncertain,
                            photoAccessError ?: photoError ?: fileError ?: error,
                            onSelect = { uri ->
                                clearNotice()
                                when {
                                    uri in selectedPhotos -> {
                                        documents.find { it.uri == uri }?.let(::removeDocument)
                                        selectedPhotos = ArrayList(selectedPhotos.filterNot { it == uri })
                                    }
                                    selectedPhotos.size < 100 -> selectedPhotos = ArrayList(selectedPhotos + uri)
                                    else -> photoAccessError = "Choose up to 100 attachments."
                                }
                            },
                            onFormat = { uri, quality -> formats = HashMap(formats).apply { put(uri, quality) }; clearNotice() },
                            onCaption = { photoRichCaption = it; photoCaption = it.text; clearNotice() },
                            onAlbum = { photoAlbum = it },
                            browse = if (status.live && (chat?.canSendDocuments == true || channelCanPublish)) ({
                                documentPickerOwner = status.session
                                try { documentPicker.launch(arrayOf("*/*")) }
                                catch (_: ActivityNotFoundException) { documentPickerOwner = null; fileError = "No document picker is available." }
                            }) else null,
                            send = { sendSelectedPhotos() },
                            sendPreview = { uri, done -> sendSelectedPhotos(uri, done) },
                            restricted = chat?.protectedContent == true,
                            share = { card ->
                                val reply = replyTo
                                if (!status.live || account == 0L || viewModel.expressions?.messageAccount != account)
                                    photoAccessError = "Reopen this conversation with an active Telegram account."
                                else viewModel.sendSharedCard(chatId, reply, status.session, account, card) {
                                    if (replyTo == reply) replyTo = null
                                    closePicker()
                                }
                            }, dismiss = ::closePicker)
                    }
                }
            },
            active=ready,onCoreHeight=coreHeight,onBackdropHeight={ composerChromeHeight = it },
            chatId = chatId, replyTo = replyTo, value = if (editId != null) editDraft else draft,
            onValueChange = { value ->
                fileError = null
                if (editId != null) editDraft = value
                else {
                    if (!isChannel && draft.text != value.text && !recording && chat?.canSend != false)
                        viewModel.composing(chatId, value.text, enteredText = value.text.length >= draft.text.length)
                    draft = value
                }
            },
            live = status.live, enabled = ready && canCompose,
            busy = busy, recording = recording, editing = editId != null,
            session = status.session,
            dismissPicker = pickerDismiss,
            onSendExpression = { content ->
                if (!busy && !recording && editId == null && status.live) {
                    val reply = replyTo
                    viewModel.sendExpression(chatId, content, reply) { if (replyTo == reply) replyTo = null }
                }
            },
            contextTitle = if (editId != null) "EDITING MESSAGE" else reply?.let {
                "Replying to ${if (it.outgoing) "you" else it.senderName ?: chat?.title.orEmpty()}"
            },
            contextText = if (editId != null) "" else reply?.let { it.text.ifEmpty { it.attachment?.name ?: it.media?.name.orEmpty() } }.orEmpty(),
            onCancelContext = { if (editId != null) { editId = null; editDraft = TextFieldValue() } else replyTo = null },
            attachmentName = documents.firstOrNull()?.name,
            onRemoveAttachment = {},
            attachmentContent = { DocumentDrafts(documents, !busy, ::removeDocument) },
            error = fileError ?: mediaErrors?.value ?: error,
            onAttach = {
                attachmentKeyboard?.hide()
                selectedPhotos = ArrayList(documents.map { it.uri }); galleryOpen = true
                photoCaption = draft.text; photoDraftSource = draft.text
                photoRichCaption = draft
                photoAlbum = true; photoUncertain = false; formats = hashMapOf(); fileError = null
                photoAccessError = null; viewModel.clearPhotoError()
            },
            attachmentsEnabled = canCompose || chat?.canSendPhotos == true || chat?.canSendDocuments == true,
            onSubmit = submit@ {
                viewModel.stopTyping(chatId)
                // A stale check-button callback must never become a new-message send.
                if (editId != editingMessage) return@submit
                val editing = editingMessage
                if (editing != null) {
                    val submittedEdit = editDraft.text
                    val saved = {
                        if (editId == editing && editDraft.text == submittedEdit) { editId = null; editDraft = TextFieldValue() }
                    }
                    if (editDraft.customEmoji().isNotEmpty() || byId[editing]?.customEmoji?.isNotEmpty() == true)
                        viewModel.sendExpression(chatId, ExpressionMessage.Text(submittedEdit, editDraft.customEmoji(), editing), null, saved)
                    else viewModel.edit(chatId, editing, submittedEdit, saved)
                } else {
                    val submittedDraft = draft.text
                    val submittedReply = replyTo
                    val sent = {
                        // Preserve any draft/context entered while TDLib accepts the submission.
                        if (draft.text == submittedDraft) draft = TextFieldValue()
                        if (replyTo == submittedReply) replyTo = null
                    }
                    if (documents.isNotEmpty()) viewModel.sendDocuments(chatId, submittedDraft, submittedReply,
                        documents, draft.customEmoji()) { document, first ->
                        removeDocument(document)
                        if (first) sent()
                    }
                    else if (draft.customEmoji().isNotEmpty()) viewModel.sendExpression(chatId,
                        ExpressionMessage.Text(submittedDraft, draft.customEmoji()), submittedReply, sent)
                    else viewModel.send(chatId, submittedDraft, submittedReply, onSent = sent)
                }
            },
        )
        })
        }
    }

    forwardIds?.let {ids ->
        SelectionForwardDialog(chatId,ids,chats,status.session,viewModel::canForward,viewModel::forward,viewModel::moreChats,onAccepted={selection.clear()},onDismiss={forwardIds=null})
    }
    if (chatTool == "wallpaper" && personalization != null) {
        if (wallpaperKey != null) WallpaperEditor(personalization, wallpaperKey, onDismiss = { chatTool = null })
        else DefaultDialog("Chat background", { chatTool = null }) { SettingsNote("Sign in to customize an individual conversation. Global backgrounds are available in Appearance.") }
    }
    if (chatTool == "info") DefaultDialog("Conversation info", { chatTool = null }) {
        chat?.let { current ->
            TelegramAvatar(current.title, current.photo, 64.dp, current.userId ?: current.id, user = current.userId != null)
            Text(current.title, color = colors.text, style = MaterialTheme.typography.titleLarge)
            Text("${current.kind} · ${if (status.live) "Telegram" else "Demo conversation"}", color = colors.secondary)
            Text("Conversation ID: ${current.id}", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
        }
        DefaultAction("Done", { chatTool = null })
    }
    if (chatTool == "calls") com.vector.messenger.calling.CallHistoryDialog(chatId) { chatTool = null }
    if (chatTool == "search" && channelClient != null) {
        ChannelSearchDialog(chatSearch, { chatSearch = it }, { chatTool = null }, { query, from ->
            channelClient.channelSearch(channelOwner, chatId, query, from)
        }, { found ->
            chatTool = null
            autoScroll.jumpToRemote(found)
        })
    } else if (chatTool == "search") DefaultDialog("Search in chat", { chatTool = null }) {
        DefaultInput(chatSearch, { chatSearch = it }, "Search loaded messages", Modifier.fillMaxWidth())
        Text("Searches currently loaded history.", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
        val matches = remember(messages, chatSearch) { if (chatSearch.isBlank()) emptyList() else messages.filter { it.text.contains(chatSearch.trim(), ignoreCase = true) } }
        LazyColumn(Modifier.heightIn(max = 300.dp)) {
            itemsIndexed(matches, key = { _, item -> item.id }, contentType = { _, _ -> "message_search" }) { _, found ->
                Column(Modifier.fillMaxWidth().clickable {
                    chatTool = null
                    autoScroll.jump(found.id)
                }.padding(vertical = 12.dp)) {
                    Text(found.text, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(found.time, color = colors.secondary, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (chatSearch.isNotBlank() && matches.isEmpty()) Text("No matching loaded messages", color = colors.secondary)
        DefaultAction("Done", { chatTool = null })
    }
    threadPost?.let { post -> if (channelClient != null) ChannelCommentsDialog(
        channelClient, channelOwner, chatId, post, { threadPost = null }, openLinkedChat,
    ) { comment ->
        MessageBubble(comment, null, MessageGroupPosition.SINGLE, onActions = {}, onReply = {}, onReaction = {},
            onCancelUpload = {}, onRetryUpload = {}, onOpenAttachment = {}, preview = true,
            statusVisible = true, statusSession = status.session, statusTransitions = viewModel.messageStatusTransitions,
            onMedia = {}, mediaViewModel = mediaViewModel, mediaItem = comment.media?.let { MediaItem(comment.chatId, comment.id, it, false) })
    } }
    mediaSelection?.let { id -> if (mediaViewModel != null) {
        if (mediaItems.find { it.messageId == id }?.media?.kind == MediaKind.VideoNote)
            com.vector.messenger.feature.video.FloatingVideoNoteViewer(mediaItems, id, mediaViewModel,
                history.hasMore, history.loading, history.error, { viewModel.older(chatId) }, { mediaSelection = null })
        else {
            val albumAnchor = albumAnchors[id]
            val viewerItems = when {
                albumAnchor != null -> mediaItems.filter { albumAnchors[it.messageId] == albumAnchor }
                mediaByMessage[id]?.media?.kind == MediaKind.Photo -> mediaItems.filter { it.media.kind == MediaKind.Photo }
                else -> mediaItems.filter { it.media.kind !in setOf(MediaKind.VideoNote, MediaKind.Document) }
            }
            MediaViewer(viewerItems, id, mediaViewModel,
            loadActions = { item ->
                val message = byId[item.messageId]
                val client = viewModel.expressions
                val permissions = if (status.live && message != null && !message.localCopy && client != null) {
                    try { client.contextActions(item.chatId, item.messageId) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                } else null
                MediaViewerActions(title = message?.senderName ?: chat?.title.orEmpty(),
                    detail = message?.date?.takeIf { it > 0 }?.let { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it * 1000)) } ?: message?.time.orEmpty(),
                    canExport = item.exportAllowed && permissions?.save == true,
                    showInChat = { mediaSelection = null; autoScroll.jump(item.messageId) },
                    forward = if (permissions?.forward == true && message?.restricted != true) ({ mediaSelection = null; forwardIds = listOf(item.messageId) }) else null,
                    delete = if (permissions?.delete == true) ({ mediaSelection = null; deleteTargets = listOf(MessageDeleteTarget(item.messageId, false)) }) else null,
                    copyLink = if (permissions?.link == true && client != null) ({ scope.launch {
                        try {
                            val link = client.scopedMessageRequest(permissions.account, "getMessageLink", "chat_id" to item.chatId, "message_id" to item.messageId,
                                "media_timestamp" to 0, "checklist_task_id" to 0, "poll_option_id" to "", "for_album" to false, "in_message_thread" to false).getString("link")
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(link))
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { android.widget.Toast.makeText(context, "Message link unavailable", android.widget.Toast.LENGTH_SHORT).show() }
                    }; Unit }) else null)
            }) { mediaSelection = null }
        }
    } }
    preservedPhoto?.let { id -> viewModel.antiDelete?.let { store -> com.vector.messenger.feature.antidelete.PreservedPhotoViewer(store,chatId,id) { preservedPhoto=null } } }
    fileToShare?.let { item ->
        if (mediaViewModel != null) MediaShareOverlay(true, item, mediaViewModel, canExport = item.exportAllowed,
            downloaded = rememberDocumentTransfer(item, mediaViewModel).phase == DownloadPhase.Complete,
            external = { mediaViewModel.external(context, item, true) }, dismiss = { fileToShare = null })
    }
    fileToInstall?.let { item ->
        if (mediaViewModel != null) DocumentInstallDialog(item, mediaViewModel, { fileToInstall = null }) {
            mediaByMessage[item.messageId]?.takeIf { it.exportAllowed }?.media?.file?.id == item.media.file.id
        }
    }
    linkActions?.let { actions ->
        ConversationLinkDialog(actions, { linkActions = null },
            open = { openLink(actions.link, actions.canExport, actions.confirmation) },
            copy = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(actions.link.target)); linkActions = null },
            share = {
                linkActions = null
                try {
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, actions.link.target), "Share link"))
                } catch (_: ActivityNotFoundException) { fileError = "No application can share this link." }
            })
    }
    MessageContextMenu(byId[actionsFor],actionAnchor,chats,status.live,viewModel.expressions,(!isChannel || canCompose) && !busy && !recording,
        sourceBounds={if(liftedMessage in byId)actionSource?.invoke() else null},
        onReleased={liftedMessage=null;actionSource=null},
        loadMore=viewModel::moreChats,onDismiss={actionsFor=null},
        forward={from,ids,destination -> viewModel.forward(from,ids,destination,status.session)},
        onReply={selected -> editId=null;replyTo=selected.id},
        onEdit={selected -> editId=selected.id;editDraft=TextFieldValue(annotatedEmoji(selected.text,selected.customEmoji),TextRange(selected.text.length))},
        onSelect={selected -> enterSelection(selected.id)},
        onDelete={selected -> deleteTargets=listOf(MessageDeleteTarget(selected.id,selected.localCopy))},
        onSelectText={selected -> selectText=selected.text},onRetry={selected -> viewModel.retry(chatId,selected.id)},
        onLocalPhoto={selected -> preservedPhoto=selected.id},onDemoReaction={selected,emoji -> viewModel.react(chatId,selected.id,emoji)},
        onDownload=if(mediaViewModel!=null) ({selected -> mediaByMessage[selected.id]?.takeIf { !isChannel || it.exportAllowed }?.let {mediaViewModel.download(it.copy(exportAllowed=true))}}) else null,
        onOpenMedia=if(mediaViewModel!=null) ({selected -> mediaSelection=selected.id}) else null,
        preview={selected ->
            val index=messages.indexOfFirst {it.id==selected.id}
            val position=MessageGrouping.position(messages.getOrNull(index-1),selected,messages.getOrNull(index+1))
            MessageBubble(selected,byId[selected.replyTo],position,onActions={},onReply={},onReaction={},onCancelUpload={},onRetryUpload={},onOpenAttachment={},
                mediaViewModel=mediaViewModel,mediaItem=mediaByMessage[selected.id],onMedia={},statusVisible=false,
                statusTransitions=viewModel.messageStatusTransitions,statusSession=status.session,videoAutoplay=false,preview=true)
        },extraActions={selected ->
            val item = mediaByMessage[selected.id]?.takeIf { it.media.kind == MediaKind.Document }
            if (item != null && mediaViewModel != null && selected.delivery !in setOf(Delivery.Sending, Delivery.Failed)) {
                val transfer = rememberDocumentTransfer(item, mediaViewModel)
                fun finish(action: () -> Unit) {
                    actionsFor = null
                    fileError = null
                    mediaViewModel.clearError()
                    action()
                }
                when (transfer.phase) {
                    DownloadPhase.Complete -> if (item.exportAllowed) {
                        val apk = remember(item.media.name, item.media.mime) {
                            DocumentFormat.of(item.media.name, item.media.mime) == DocumentFormat.Apk
                        }
                        MenuAction(if (apk) "Install" else "Open file", VectorIcons.Views) { finish { openDocument(item) } }
                        if (!apk) MenuAction("Open with", VectorIcons.Views) {
                            finish { mediaViewModel.external(context, item, share = false, chooseApp = true) }
                        }
                        MenuAction("Save file", VectorIcons.Download) {
                            finish {
                                fileToSave = item
                                try {
                                    saveFile.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                        .setType(item.media.mime.ifBlank { "application/octet-stream" })
                                        .putExtra(Intent.EXTRA_TITLE, item.media.name))
                                } catch (_: ActivityNotFoundException) {
                                    fileToSave = null
                                    fileError = "No file picker is available."
                                }
                            }
                        }
                        MenuAction("Share externally", VectorIcons.Share) { finish { mediaViewModel.external(context, item, share = true) } }
                        if (transfer.canDownload) MenuAction("Download again", VectorIcons.Refresh) {
                            finish { mediaViewModel.download(item) }
                        }
                    }
                    DownloadPhase.Queued, DownloadPhase.Downloading ->
                        MenuAction("Cancel download", VectorIcons.Check) { finish { documentTap(item, transfer) } }
                    else -> if (transfer.canDownload) {
                        val label = when (transfer.phase) {
                            DownloadPhase.Paused -> "Resume download"
                            DownloadPhase.Failed -> "Retry download"
                            else -> "Download"
                        }
                        MenuAction(label, VectorIcons.Download) { finish { documentTap(item, transfer) } }
                    }
                }
                if (item.exportAllowed && mediaViewModel.sharing != null) {
                    MenuAction("Share with contacts", VectorIcons.Forward) { finish { fileToShare = item } }
                }
            }
            if(status.live && !selected.localCopy && !selected.restricted) selected.media?.takeIf {it.kind in listOf(MediaKind.Sticker,MediaKind.Animation)}?.let {media ->
                ConversationExpressionActions(chatId,selected.id,media,!busy && !recording && editId==null,showPreview=false) {content ->
                    val reply=replyTo
                    viewModel.sendExpression(chatId,content,reply){if(replyTo==reply)replyTo=null}
                    actionsFor=null
                }
            }
        })
    selectText?.takeIf { chat?.protectedContent != true }?.let { text -> DefaultDialog("Select text", { selectText = null }) {
        SelectionContainer { Text(text, color = colors.text, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) }
        DefaultAction("Done", { selectText = null }, Modifier.fillMaxWidth())
    } }
    deleteTargets?.takeIf { it.isNotEmpty() }?.let { targets -> key(targets) {
        MessageDeletionDialog(chatId,targets,viewModel,onRemoved={ removed ->
            selection.remove(removed)
            if(replyTo in removed) replyTo=null
            if(editId in removed) { editId=null;editDraft=TextFieldValue() }
            if(mediaSelection in removed) mediaSelection=null
            if(preservedPhoto in removed) preservedPhoto=null
        },onDismiss={deleteTargets=null})
    } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageBubble(message: Message, reply: Message?, position: MessageGroupPosition,
    onActions: () -> Unit, onReply: () -> Unit, onReaction: (String) -> Unit, onCancelUpload: () -> Unit, onRetryUpload: () -> Unit, onOpenAttachment: (Attachment) -> Unit,
    mediaViewModel: MediaViewModel?, mediaItem: MediaItem?, onMedia: () -> Unit, statusVisible: Boolean,
    statusTransitions: MessageStatusTransitions, statusSession: Long, videoAutoplay: Boolean = false, preview: Boolean = false, pressHandled: Boolean = false, selectionMode:Boolean=false, callUser: Long? = null,
    onLink: ((ConversationLink) -> Unit)? = null,
    onLinkHitTest: (((androidx.compose.ui.geometry.Offset) -> ConversationLink?)?) -> Unit = {},
    onDocument: ((MediaItem, DocumentTransfer) -> Unit)? = null,
    onVote: ((List<Int>) -> Unit)? = null,
    reactionsEnabled: Boolean = true,
    visualAttachment: Boolean = false,
    attachmentContent: (@Composable ((@Composable () -> Unit)?) -> Unit)? = null,
) {
    val outgoing = message.outgoing
    val videoCircle = message.media?.kind == MediaKind.VideoNote
    val standalone = videoCircle || message.media?.kind in listOf(MediaKind.Sticker, MediaKind.AnimatedEmoji, MediaKind.Animation)
    val visualMedia = visualAttachment || (message.media?.kind in listOf(MediaKind.Photo, MediaKind.Video) && mediaItem != null && mediaViewModel != null)
    val captionAbove = visualMedia && (message.channelPost != null || visualAttachment) && message.captionAboveMedia && message.text.isNotEmpty()
    val overlayStatus = visualMedia && (message.text.isEmpty() || captionAbove)
    val bubbleMaxWidth = if (visualAttachment) MessageBubbleMetrics.mediaMaxWidth else if (visualMedia) fitConversationMedia(message.media?.width ?: 0, message.media?.height ?: 0,
        MessageBubbleMetrics.mediaMaxWidth.value, (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * .55f).coerceIn(160f, 400f)).width.dp else MessageBubbleMetrics.maxWidth
    val colors = DefaultDesign.colors
    var drag by remember { mutableFloatStateOf(0f) }
    val translation = animateFloatAsState(drag, VectorMotionSpec.replyFollow(LocalAppearance.current), label = "Swipe to reply")
    val replyDistance = with(LocalDensity.current) { 48.dp.toPx() }
    val currentReply by rememberUpdatedState(onReply)
    val shape = if (visualAttachment && message.mediaAlbumId != 0L) RoundedCornerShape(18.dp)
        else if (visualMedia) RoundedCornerShape(when (LocalAppearance.current.messageCorners(outgoing)) { 0 -> 6.dp; 3 -> 8.dp; 4 -> 12.dp; else -> 10.dp }) else DefaultDesign.messageShape(position, outgoing)
    val appearance = LocalAppearance.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val pulse = remember(message.id) { Animatable(1f) }
    var feedbackJob by remember(message.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val currentReaction by rememberUpdatedState(onReaction)
    val canDoubleReact = reactionsEnabled && !selectionMode && !preview && !message.localCopy && !message.restricted && !message.isService && message.media == null && message.attachment == null &&
        message.delivery !in listOf(Delivery.Sending, Delivery.Failed)
    Column(
        Modifier.widthIn(max = bubbleMaxWidth).graphicsLayer {
            translationX = translation.value
            scaleX = pulse.value
            scaleY = pulse.value
        },
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy((-4).dp),
    ) {
    Column(Modifier.clip(if (standalone) androidx.compose.ui.graphics.RectangleShape else shape)
        .pointerInput(message.id, replyDistance, message.localCopy, preview, selectionMode) {
            if (message.localCopy || preview || selectionMode) return@pointerInput
            detectHorizontalDragGestures(onDragEnd = { if (drag >= replyDistance) currentReply(); drag = 0f }, onDragCancel = { drag = 0f }) { change, amount ->
                change.consume(); drag = max(0f, drag + amount).coerceAtMost(replyDistance * 1.2f)
            }
        }
            .then(if (standalone) Modifier else Modifier.background(if (message.localCopy && message.localHighlight) androidx.compose.ui.graphics.Color(0xFF3A2025) else messageBackground(outgoing), shape))
                .combinedClickable(indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, enabled = !preview && !selectionMode, hapticFeedbackEnabled = appearance.haptics, onClick = {}, onLongClick = if(pressHandled)null else onActions,
            onDoubleClick = if (canDoubleReact) ({
                if (feedbackJob?.isActive != true) {
                    currentReaction("❤")
                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    feedbackJob = scope.launch {
                        try {
                            pulse.animateTo(VectorMotionSpec.pressScale(.98f, appearance), VectorMotionSpec.lockPeak(appearance))
                            pulse.animateTo(1f, VectorMotionSpec.feedback(appearance))
                        } finally { pulse.snapTo(1f) }
                    }
                }
            }) else null)
        .padding(horizontal = if (standalone || visualMedia) 0.dp else MessageBubbleMetrics.horizontalPadding, vertical = if (standalone || visualMedia) 0.dp else MessageBubbleMetrics.verticalPadding)) {
        MessageBodyPalette(if (message.localCopy && message.localHighlight) androidx.compose.ui.graphics.Color(0xFF3A2025) else if (standalone) colors.base else messageBackground(outgoing).copy(alpha = 1f)) {
        val colors = DefaultDesign.colors
        Column body@{
            if(message.callEvent!=null) {
                CallEventContent(message,if(preview)null else callUser) { MessageTimestamp(message,statusVisible=statusVisible,transitions=statusTransitions,session=statusSession) }
                return@body
            }
            if (message.localCopy) {
                Column(Modifier.padding(horizontal = if (visualMedia) 12.dp else 0.dp, vertical = if (visualMedia) 8.dp else 0.dp)) {
                Text("Deleted remotely · local copy",color=colors.text.copy(alpha=.78f),style=MaterialTheme.typography.labelSmall,modifier=Modifier.padding(bottom=3.dp))
                if (message.localPhoto) Text("Photo preserved locally",color=colors.secondary,style=MaterialTheme.typography.labelSmall)
                message.localMediaUnavailable?.let { Text(it,color=colors.secondary,style=MaterialTheme.typography.labelSmall) }
                }
            }
            if (message.replyTo != null) {
                Row(Modifier.padding(horizontal = if (visualMedia) 12.dp else 0.dp, vertical = if (visualMedia) 8.dp else 0.dp).padding(bottom = 10.dp)) {
                    Box(Modifier.width(2.dp).height(34.dp).background(colors.accent))
                    Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Reply", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                        Text(reply?.text?.ifEmpty { reply.attachment?.name.orEmpty() } ?: "Earlier message", color = colors.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (captionAbove) CustomEmojiText(message.text, message.customEmoji, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                active = statusVisible, color = messageForeground(outgoing), style = messageTypography(outgoing),
                formatted = message.formattedText, onLink = onLink.takeUnless { preview || selectionMode }, onLinkHitTest = onLinkHitTest)
            if (mediaItem?.media?.kind == MediaKind.Document) {
                DocumentMessage(mediaItem, mediaViewModel.takeUnless { preview }, message.delivery,
                    interactive = !preview && !selectionMode && onDocument != null, visible = statusVisible,
                    onTransferAction = { onDocument?.invoke(mediaItem, it) }, onCancelUpload = onCancelUpload,
                    canRetryUpload = message.canRetry, retryAt = message.retryAt, onRetryUpload = onRetryUpload)
            } else if (mediaItem != null && mediaViewModel != null) {
                if (mediaItem.media.kind == MediaKind.VideoNote) Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f, fill = false)) {
                        com.vector.messenger.feature.video.VideoNoteMessage(mediaItem, mediaViewModel, statusVisible, videoAutoplay,
                            message.delivery, message.canRetry, onRetryUpload, onCancelUpload, { onReaction("❤") }, if(pressHandled)null else onActions, onOpen = onMedia, previewOnly = preview)
                    }
                    Box(Modifier.padding(bottom = 6.dp)) {
                        MessageTimestamp(message, statusVisible = statusVisible, transitions = statusTransitions, session = statusSession)
                    }
                }
                else if (mediaItem.media.kind in listOf(MediaKind.Sticker, MediaKind.AnimatedEmoji, MediaKind.Animation)) {
                    val animation = mediaItem.media.kind == MediaKind.Animation
                    val size = if (mediaItem.media.kind == MediaKind.AnimatedEmoji) 96.dp else if (animation) 250.dp else 176.dp
                    val ratio = (mediaItem.media.width.toFloat() / mediaItem.media.height.coerceAtLeast(1)).coerceIn(.6f, 1.8f)
                    ExpressionMedia(mediaItem, mediaViewModel, Modifier.width(size).aspectRatio(ratio).clip(RoundedCornerShape(if (animation) 14.dp else 0.dp))
                        .combinedClickable(enabled = !preview && !selectionMode, hapticFeedbackEnabled = appearance.haptics, onClick = onMedia, onLongClick = if(pressHandled)null else onActions), statusVisible, delivery = message.delivery)
                    if (message.delivery == Delivery.Failed) {
                        Text("Send failed", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                        if (message.canRetry) DefaultAction("Retry", onRetryUpload, enabled = message.retryAt <= System.currentTimeMillis(), compact = true)
                        DefaultAction("Remove failed message", onCancelUpload, compact = true)
                    } else if (message.delivery == Delivery.Sending) DefaultAction("Cancel send", onCancelUpload, compact = true)
                }
                else if (mediaItem.media.kind in listOf(MediaKind.Voice, MediaKind.Audio)) com.vector.messenger.feature.audio.VoiceAttachment(mediaItem, mediaViewModel)
                else MediaAttachmentView(mediaItem, mediaViewModel, onMedia, message.delivery,
                    onCancelUpload, onRetryUpload, message.canRetry, message.retryAt,
                    statusOverlay = if (overlayStatus) ({ MessageTimestamp(message, statusVisible = statusVisible, transitions = statusTransitions, session = statusSession) }) else null)
            }
            attachmentContent?.invoke(if (overlayStatus) ({ MessageTimestamp(message, statusVisible, statusTransitions, statusSession) }) else null)
            message.attachment?.let { attachment -> DefaultAction(attachment.name, { onOpenAttachment(attachment) }, Modifier.padding(bottom = 8.dp), MaterialSymbols.Description) }
            // Measure a caption independently of its delivery stamp and reply preview.
            message.channelPost?.let { post ->
                val labels = listOfNotNull("Pinned".takeIf { post.pinned }, "Forwarded".takeIf { message.forwarded })
                if (labels.isNotEmpty()) Text(labels.joinToString(" · "), Modifier.padding(horizontal = if (visualMedia) 12.dp else 0.dp),
                    color = colors.secondary, style = MaterialTheme.typography.labelSmall)
            }
            message.poll?.let { ChannelPollContent(it, onVote.takeUnless { preview || selectionMode }) }
            if (!videoCircle && !overlayStatus) {
                val caption = if (visualMedia) Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp) else Modifier
                if (message.text.isNotEmpty() && message.poll == null) {
                    MessageTextLayout(caption, full = visualMedia, body = { measured ->
                        CustomEmojiText(message.text, message.customEmoji, active = statusVisible,
                            color = if (message.localCopy && message.localHighlight) colors.text else messageForeground(outgoing),
                            style = messageTypography(outgoing), formatted = message.formattedText,
                            onLink = onLink.takeUnless { preview || selectionMode },
                            onLinkHitTest = onLinkHitTest, measured = measured)
                    }) { MessageTimestamp(message, statusVisible, statusTransitions, statusSession) }
                } else Box(Modifier.align(Alignment.End).then(caption), contentAlignment = Alignment.CenterEnd) {
                    MessageTimestamp(message, statusVisible, statusTransitions, statusSession)
                }
            }
            if (!message.localCopy && !message.restricted) ConversationLinkPreview(message, mediaViewModel, statusVisible && !preview,
                onLink.takeUnless { preview || selectionMode })
        }
        }
    }
    val reactions = message.reactions.ifEmpty {
        message.reaction?.let { listOf(MessageReaction(it, 1, true)) }.orEmpty()
    }
    key(message.id) {
        FloatingReactions(reactions, outgoing,
            enabled = !preview && !selectionMode && !message.localCopy && !message.restricted,
            onReaction = onReaction)
    }
    }
}

/** Only presentation data crosses this boundary. Each provider owns its list keys and actions. */
@Composable
internal fun ConversationTimeline(
    listState: androidx.compose.foundation.lazy.LazyListState,
    wallpaperKey: String?, composerHeight: () -> Int, chromeHeight: () -> Int,
    entranceProgress: () -> Float, extraTop: androidx.compose.ui.unit.Dp = 0.dp,
    historyAlpha: () -> Float = { 1f }, gestures: Modifier = Modifier,
    keyboardLift: () -> Float = { 0f }, optionProgress: () -> Float = { 0f },
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    val density = LocalDensity.current
    val headerInset = LocalConversationHeaderInset.current
    val entranceStrength = VectorMotionSpec.strength(appearance)
    val height by rememberUpdatedState(composerHeight)
    val chatPadding = remember(headerInset, density, extraTop) {
        object : PaddingValues {
            override fun calculateLeftPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = MessageBubbleMetrics.conversationMargin
            override fun calculateRightPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = MessageBubbleMetrics.conversationMargin
            override fun calculateTopPadding() = headerInset + 20.dp + extraTop
            override fun calculateBottomPadding() = with(density) { height().toDp() } + 20.dp
        }
    }
    val ime = WindowInsets.ime
    val navigationBars = WindowInsets.navigationBars
    Box(Modifier.fillMaxSize().conversationComposerBlur(
        totalHeight = { composerHeight().toFloat() },
        blurHeight = {
            val keyboardHeight = (ime.getBottom(density) - navigationBars.getBottom(density)).coerceAtLeast(0)
            (chromeHeight() + keyboardHeight).coerceAtMost(composerHeight()).toFloat()
        },
    )) {
    ChatWallpaperSurface(appearance.wallpaperFor(wallpaperKey), Modifier.matchParentSize().layout { measurable, constraints ->
        val dockHeight = (composerHeight() - chromeHeight()).coerceIn(0, constraints.maxHeight)
        val wallpaper = measurable.measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight - dockHeight))
        layout(constraints.maxWidth, constraints.maxHeight) { wallpaper.place(0, 0) }
    })
        Box(Modifier.fillMaxSize().designCanvas(colors.canvas).then(gestures)) {
        val effects = remember { BackdropEffectCache() }
        val maxBlur = if (!useLightweightEffects() && backdropBlurAvailable()) with(density) { glassBlurRadius().toPx() } else 0f
        LazyColumn(state = listState, reverseLayout = true, modifier = Modifier.fillMaxSize().graphicsLayer {
            val reveal = flightPhase(entranceProgress(), .04f, .86f)
            alpha = historyAlpha() * reveal
            val lift = keyboardLift()
            val shade = optionProgress()
            renderEffect = effects.at(maxBlur * shade, maxBlur)
            translationY = (13f * (1f - reveal) - lift * 64f).dp.toPx() * entranceStrength
        }.conversationMessageDissolve().testTag("message_list"),
            contentPadding = chatPadding, content = content)
        }
    }
}

@Composable
internal fun ConversationMessageRow(
    message: Message, previous: Message?, grouped: Boolean, unread: Int,
    modifier: Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    val outgoing = message.outgoing
    Column(modifier) {
                MessageDateSeparator(message.date, previous?.date)
                if (unread > 0) {
                    Text("${unread} unread messages", Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        color = colors.accent, style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                Row(Modifier.fillMaxWidth().padding(top = if (grouped) (if (appearance.chatDensity == 2) 4.dp else 2.dp) else when (appearance.chatDensity) { 0 -> 5.dp; 2 -> 12.dp; else -> 8.dp }).excludeModuleGestures(), horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Bottom, content = content)
    }
}

@Composable
internal fun BoxScope.ConversationComposerDock(
    onHeight: (Int) -> Unit, entranceProgress: () -> Float, optionProgress: () -> Float = { 0f },
    content: @Composable BoxScope.() -> Unit,
) {
    val entranceStrength = VectorMotionSpec.strength(LocalAppearance.current)
        Box(Modifier.align(Alignment.BottomCenter).onSizeChanged { onHeight(it.height) }.graphicsLayer {
            val reveal = flightPhase(entranceProgress(), .18f, .98f)
            alpha = reveal * (1f - optionProgress() * 2.8f).coerceIn(0f, 1f)
            translationY = 16.dp.toPx() * entranceStrength * (1f - reveal)
        }, content = content)
}

@Composable
internal fun BoxScope.ConversationLatestButton(visible: Boolean, pending: Int, height: () -> Int, latest: () -> Unit) {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
        androidx.compose.animation.AnimatedVisibility(visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter).layout { measurable, constraints ->
                val bottom = (height() + 10.dp.roundToPx()).coerceAtMost(constraints.maxHeight)
                val button = measurable.measure(constraints.copy(minHeight = 0, maxHeight = constraints.maxHeight - bottom))
                layout(button.width, constraints.constrainHeight(button.height + bottom)) { button.place(0, 0) }
            },
            enter = androidx.compose.animation.fadeIn(ChatMotion.fade(appearance)),
            exit = androidx.compose.animation.fadeOut(ChatMotion.fade(appearance))) {
            Box(Modifier.clip(RoundedCornerShape(16.dp)).background(colors.raised.copy(alpha = .94f)).excludeModuleGestures()
                .clickable(role = Role.Button, onClickLabel = "Go to latest messages") { latest() }.padding(horizontal = 14.dp, vertical = 9.dp)) {
                Text(if (pending > 0) "↓ ${pending} new messages" else "↓ Latest messages", color = colors.accent, style = MaterialTheme.typography.labelLarge)
            }
        }
}

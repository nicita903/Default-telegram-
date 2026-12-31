package com.vector.messenger.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import com.vector.messenger.signal.AccountFilter
import com.vector.messenger.signal.signalListings
import com.vector.messenger.signal.signalStoryComposerAvailable
import com.vector.messenger.signal.SignalStoryComposer
import androidx.compose.animation.*
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import com.vector.messenger.design.AvatarFlight
import com.vector.messenger.design.FlightEase
import com.vector.messenger.design.flightPhase
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import com.vector.messenger.design.TickOnChange
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import com.vector.messenger.design.spatialBackdropBlur
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import com.vector.messenger.design.ChatAvatar
import com.vector.messenger.design.DefaultAction
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.DefaultDialog
import com.vector.messenger.design.DefaultHeader
import com.vector.messenger.design.AvatarAnchor
import com.vector.messenger.design.AvatarMotion
import com.vector.messenger.design.AvatarOverlay
import com.vector.messenger.design.LocalAvatarMotion
import com.vector.messenger.design.LocalHeaderAvatar
import com.vector.messenger.design.ConversationHeaderStatus
import com.vector.messenger.design.DefaultIconControl
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.design.LocalConversationHeaderInset
import androidx.compose.ui.platform.LocalLayoutDirection
import com.vector.messenger.feature.*
import com.vector.messenger.feature.profile.*
import com.vector.messenger.design.MaterialSymbols
import com.vector.messenger.design.VectorIcons
import com.vector.messenger.navigation.gesture.*
import kotlinx.coroutines.launch
import com.vector.messenger.feature.search.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DefaultApp(chats: ChatsViewModel, preferences: PreferencesViewModel, search: SearchViewModel, onAccount: () -> Unit = {}, notificationHost: com.vector.messenger.notifications.TelegramNotifications? = null, soundHost: com.vector.messenger.sound.DefaultSounds? = null,
    onAddAccount: () -> Unit = onAccount) {
    val navigation = rememberVectorNavigationController()
    // Keep the controllers above the active content so module and settings stacks survive transitions.
    val controllers = AppModule.entries.associateWith { key(it) { rememberNavController() } }
    // Search opened from another module can reveal Chats without recording a module visit.
    // The first subsequent module Back returns to the unchanged visit-history head.
    var transientChats by rememberSaveable { mutableStateOf(false) }
    var profileOpen by rememberSaveable { mutableStateOf(false) }
    val profileNav = rememberNavController()
    var storyCreation by remember { mutableStateOf<StoryCreation?>(null) }
    val profileModule = LocalProfileModuleViewModel.current
    var discardProfileEdit by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun leaveProfileEditor(leave: () -> Unit) {
        val editor = profileModule
        if (profileOpen && profileNav.currentDestination?.route == Routes.ProfileEdit && editor != null) {
            if (editor.state.value.saving) return
            if (editor.editDirty.value) { discardProfileEdit = leave; return }
        }
        leave()
    }
    fun openProfile() {
        if (profileOpen) return
        if (profileNav.currentDestination != null) profileNav.popBackStack(Routes.Profile, false)
        profileOpen = true
    }
    fun profileBack() = leaveProfileEditor {
        if (storyCreation == StoryCreation.Telegram) storyCreation = null
        if (profileNav.previousBackStackEntry != null) profileNav.popBackStack() else profileOpen = false
    }
    val displayedModule = if (transientChats) AppModule.Chats else navigation.module
    val settingsNav = controllers.getValue(AppModule.Settings)
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var settingsDestination by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by rememberSaveable { mutableStateOf(false) }
    val menuMotion = rememberMenuMotion(menu)
    val menuCoversScreen = menu || menuMotion.visible || menuMotion.moving
    val menuScrollPosition = rememberSaveable { mutableIntStateOf(0) }
    var menuViewport by remember { mutableStateOf(IntSize.Zero) }
    var tileOrigin by remember { mutableStateOf<MenuTileOrigin?>(null) }
    var returnToMenu by rememberSaveable { mutableStateOf(true) }
    fun openSettings(destination: String, fromMenu: Boolean = true) = leaveProfileEditor {
        returnToMenu = fromMenu
        if (!fromMenu) tileOrigin = null
        settingsDestination = destination
        profileOpen = false
        menu = false
        settingsOpen = true
    }
    fun settingsBack() {
        val previous = settingsNav.previousBackStackEntry?.destination?.route
        if (previous == null || previous == Routes.Settings || !settingsNav.popBackStack()) {
            settingsDestination = null
            settingsOpen = false
            menu = returnToMenu
        }
    }
    val nav = if (settingsOpen) settingsNav else if (profileOpen) profileNav else controllers.getValue(displayedModule)
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val settingsSection = entry?.arguments?.getString("section").orEmpty()
    val conversation = route == Routes.Conversation
    val ownCard = profileOpen && !settingsOpen && (route == null || route == Routes.Profile)
    val settingsSearching = settingsOpen && route == SettingsRoutes.Search
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchScopeName by rememberSaveable { mutableStateOf(SearchScope.Chats.name) }
    val searchScope = SearchScope.entries.firstOrNull { it.name == searchScopeName } ?: SearchScope.Chats
    val searchVisible = !settingsOpen && !profileOpen && searchOpen && !conversation
    val searchMotion = rememberMenuMotion(searchVisible, verticalSearch = true)
    val searchPull = remember(searchMotion) {
        PullSearchState(searchMotion::preview, { velocity -> searchMotion.finishDrag(velocity) },
            searchMotion::cancelDrag, searchMotion::armSearch, { searchMotion.progress })
    }
    val searchOwnsInput = searchVisible
    val searchCoversScreen = searchVisible || searchMotion.visible || searchMotion.moving
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val view = LocalView.current
    fun closeSearch() { keyboard?.hide(); focusManager.clearFocus(); searchOpen = false }
    LaunchedEffect(settingsOpen, route, settingsSection) {
        if (settingsOpen && route == SettingsRoutes.Category && settingsSection == "music") {
            closeSearch()
            transientChats = false
            navigation.select(AppModule.Music)
            settingsOpen = false
        }
    }
    val appearance = LocalAppearance.current
    var storyHub by remember { mutableStateOf(false) }
    val uiPreferences = LocalContext.current.getSharedPreferences("default_navigation", 0)
    var provider by remember(uiPreferences) {
        mutableStateOf(AccountFilter.entries.firstOrNull { it.name == uiPreferences.getString("chat_provider", null) }
            ?: AccountFilter.All)
    }
    val hasSignal = signalListings() != null
    val canComposeSignal = signalStoryComposerAvailable()

    fun openSearch(fromPull: Boolean = false) {
        if (!fromPull) searchPull.sharedIcon = false
        if (!searchOpen) search.query(SearchScope.Chats, "")
        searchMotion.armSearch()
        searchScopeName = SearchScope.Chats.name
        searchOpen = true
    }
    val searchBackTick = com.vector.messenger.design.rememberLightTick()
    fun searchBack() {
        searchBackTick()
        if (searchScope != SearchScope.Chats) searchScopeName = SearchScope.Chats.name
        else closeSearch()
    }
    val gestureConfig = VectorGestureConfig(distance = appearance.distance.dp, holdMillis = appearance.hold.toLong())
    val allChats by chats.chats.collectAsStateWithLifecycle()
    com.vector.messenger.telegram.SessionUiTimeline(allChats.isNotEmpty() && displayedModule == AppModule.Chats && !conversation)
    val chatStatus by chats.status.collectAsStateWithLifecycle()
    val activeStories = defaultStoryEntries(allChats, chatStatus.session)
    val telegramAccount = profileModule?.account?.collectAsStateWithLifecycle()?.value
    val canPublishTelegram = telegramAccount?.let { it.authenticated && it.profile != null } == true
    val canPublish = canPublishTelegram || canComposeSignal

    fun openTelegramStory() {
        if (!canPublishTelegram || profileNav.currentDestination?.route == Routes.NewPost && profileOpen) return
        storyCreation = StoryCreation.Telegram
        closeSearch()
        openProfile()
    }

    fun newStory() {
        if (storyCreation != null || profileOpen && profileNav.currentDestination?.route == Routes.NewPost) return
        closeSearch()
        when {
            canPublishTelegram && canComposeSignal -> storyCreation = StoryCreation.ChooseAccount
            canComposeSignal -> storyCreation = StoryCreation.Signal
            canPublishTelegram -> openTelegramStory()
        }
    }


    val messageSelection by chats.selectionHeader.collectAsStateWithLifecycle()
    var directoryProfile by rememberSaveable(chatStatus.session) { mutableStateOf<Long?>(null) }
    var contactProfileChat by rememberSaveable(chatStatus.session) { mutableStateOf<Long?>(null) }
    var nameOrigin by remember(chatStatus.session) { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    TickOnChange(profileOpen || directoryProfile != null || contactProfileChat != null, chatStatus.session)
    val searched by chats.searchedChat.collectAsStateWithLifecycle()
    val contact = allChats.find { it.id == entry?.arguments?.getLong("chatId") }
        ?: searched?.takeIf { it.first == chatStatus.session && it.second.id == entry?.arguments?.getLong("chatId") }?.second
    val channelState by chats.currentChannel.collectAsStateWithLifecycle()
    val channelCount = contact?.let { channelState[it.id] }?.takeIf { it.session == chatStatus.session }
        ?.detail?.channel?.subscriberCount
    val subtitleSource = remember(entry?.id, contact?.userId, contact?.kind, chatStatus.session, chatStatus.live, channelCount) {
        if (conversation && chatStatus.live && contact?.kind == com.vector.core.ChatKind.Channel)
            kotlinx.coroutines.flow.flowOf(com.vector.core.ConversationSubtitle(com.vector.messenger.feature.channelSubscribers(channelCount) ?: "Channel"))
        else if (conversation && chatStatus.live && contact != null) chats.subtitle(contact.id, contact.userId, contact.kind)
        else kotlinx.coroutines.flow.flowOf(com.vector.core.ConversationSubtitle(if (chatStatus.live) "Telegram" else "Sample conversation"))
    }
    LaunchedEffect(entry?.id, contact?.userId, chatStatus.session) { if (conversation && chatStatus.live) chats.observePresence(contact?.userId) }
    val gesture = remember { VectorGestureController() }
    val blurStrength = VectorMotionSpec.strength(appearance)
    val menuBlur = animateFloatAsState(if (gesture.activated) .36f else 0f,
        VectorMotionSpec.transition(appearance), label = "Menu blur")
    val exclusions = remember { GestureExclusions() }
    val touchExploration = rememberTouchExplorationEnabled()
    val floatingInterface = com.vector.messenger.design.floatingInterfaceOpen()
    var soundedMenu by rememberSaveable { mutableStateOf(menu) }
    var soundedModule by rememberSaveable { mutableStateOf(displayedModule.name) }
    LaunchedEffect(menu) { if (menu && !soundedMenu) soundHost?.menu(); soundedMenu = menu }
    LaunchedEffect(displayedModule) { if (soundedModule != displayedModule.name) soundHost?.module(); soundedModule = displayedModule.name }
    fun startConversation(id: Long) {
        closeSearch()
        if (navigation.module != AppModule.Chats) transientChats = true
        chats.open(id)
        controllers.getValue(AppModule.Chats).navigate(Routes.conversation(id)) { launchSingleTop = true }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(storyCreation, profileOpen, canPublishTelegram) {
        if (storyCreation == StoryCreation.Telegram && (!profileOpen || !canPublishTelegram)) {
            storyCreation = null
            if (!canPublishTelegram) snackbar.showSnackbar("Connect your Telegram account to publish a story.")
        }
    }
    val notificationDestination by (notificationHost?.destinationState ?: kotlinx.coroutines.flow.MutableStateFlow(null)).collectAsStateWithLifecycle()
    val notificationAccount by (notificationHost?.accountId ?: remember { kotlinx.coroutines.flow.MutableStateFlow(0L) }).collectAsStateWithLifecycle()
    SideEffect {
        soundHost?.conversation(if (chatStatus.live && conversation && !profileOpen && !menu && !searchOwnsInput) entry?.arguments?.getLong("chatId") else null, chatStatus.session)
        notificationHost?.activeConversation = if (chatStatus.live && notificationAccount != 0L && conversation && !profileOpen && !menu && !searchOwnsInput)
            entry?.arguments?.getLong("chatId")?.let { com.vector.core.ConversationIdentity("telegram", notificationAccount.toString(), it.toString()) } else null
    }
    DisposableEffect(notificationHost) { onDispose { notificationHost?.activeConversation = null } }
    LaunchedEffect(notificationDestination, chatStatus.live) {
        val target = notificationDestination ?: return@LaunchedEffect
        if (!chatStatus.live) return@LaunchedEffect
        if (notificationHost?.resolveDestination(target) == true) {
            closeSearch(); directoryProfile = null; contactProfileChat = null; profileOpen = false; settingsOpen = false; transientChats = false; menu = false
            navigation.select(AppModule.Chats)
            val chatNav = controllers.getValue(AppModule.Chats)
            if (chatNav.currentBackStackEntry?.arguments?.getLong("chatId") != target.chat || chatNav.currentBackStackEntry?.destination?.route != Routes.Conversation) {
                chatNav.popBackStack(AppModule.Chats.name, false)
                chats.open(target.chat)
                chatNav.navigate(Routes.conversation(target.chat)) { launchSingleTop = true }
            }
        } else snackbar.showSnackbar("This notification belongs to an unavailable Telegram session. Open Account to sign in.")
        notificationHost?.destinationHandled(target)
    }
    val scope = rememberCoroutineScope()
    val holder = rememberSaveableStateHolder()
    val modulePolicy: () -> GestureCancelReason = {
        moduleGestureEligibility(
            enabled = preferences.appearance.value.modules,
            searchActive = settingsSearching || searchOwnsInput || (searchOpen && (transientChats || navigation.module == AppModule.Chats) &&
                controllers.getValue(AppModule.Chats).currentBackStackEntry?.destination?.route != Routes.Conversation),
            modalOpen = menu || floatingInterface,
            touchExploration = touchExploration,
        )
    }
    val gestureScope = "$displayedModule:${entry?.id}:$route:$searchOwnsInput:${appearance.modules}:$touchExploration:$menu:$floatingInterface"
    fun previousModule() {
        if (transientChats) transientChats = false
        else if (!navigation.previous()) scope.launch { snackbar.showSnackbar("No previous module", duration = SnackbarDuration.Short) }
    }
    val release: (VectorGestureDirection) -> Unit = { direction ->
        // Read live policy too: a state change can precede the next composition/input restart.
        if (direction == VectorGestureDirection.Right && modulePolicy() == GestureCancelReason.None) {
            settingsOpen = false
            menu = true
        }
    }
    Box(Modifier.fillMaxSize().background(DefaultDesign.colors.base).onSizeChanged { size ->
        if (menuViewport != size) tileOrigin = null
        menuViewport = size
    }) {
    com.vector.messenger.design.MusicPalette(enabled = !profileOpen && !settingsOpen && displayedModule == AppModule.Music) {
    val avatarMotion = remember(chatStatus.session) { AvatarMotion() }
    val headerAvatar = remember(chatStatus.session, contact?.id) { AvatarAnchor() }
    fun popScreen() {
        val returning = if (conversation && contact != null && nav.previousBackStackEntry?.destination?.route == AppModule.Chats.name &&
            VectorMotionSpec.strength(appearance) > 0f) {
            avatarMotion.flight?.takeIf { it.chat == contact.id && !it.returning }?.reverse()
                ?: headerAvatar.frame()?.let { AvatarFlight(contact.id, it, returning = true) }
        } else null
        if (nav.popBackStack()) avatarMotion.flight = returning
    }
    CompositionLocalProvider(LocalGestureExclusions provides exclusions, LocalAvatarMotion provides avatarMotion,
        LocalHeaderAvatar provides headerAvatar, LocalProviderFilter provides provider) {
        val openGesture = if ((searchCoversScreen && !searchPull.tracking) || menu || (!menuMotion.dragging && menuMotion.visible)) Modifier else
            Modifier.vectorModuleGestures(gesture, modulePolicy, release, config = gestureConfig, haptics = appearance.haptics,
                enabled = !searchOwnsInput && !settingsSearching, scopeKey = gestureScope, contentEnabled = !conversation,
                onPreview = { delta ->
                    if (!menuMotion.dragging) menuMotion.startDrag()
                    menuMotion.drag(delta)
                }, onPreviewEnd = menuMotion::cancelDrag)
        Box(Modifier.fillMaxSize().then(openGesture)) {
            Scaffold(
                modifier = Modifier.menuBackdrop(menuMotion, searchMotion) { searchPull.sharedIcon }
                    .spatialBackdropBlur {
                        val searchProgress = if (searchPull.sharedIcon)
                            ((searchMotion.progress - SearchArmedProgress) / (1f - SearchArmedProgress)).coerceAtLeast(0f)
                        else searchMotion.progress
                        val menuProgress = VectorMotionSpec.menuSpatialPhase(menuMotion.progress)
                        val searchTravel = VectorMotionSpec.menuSpatialPhase(searchProgress)
                        // The backdrop is outside the viewport once either spatial transition finishes.
                        if (menuProgress >= 1f || searchTravel >= 1f) 0f
                        else {
                            val lensBlur = if (searchPull.sharedIcon) .36f * lensReveal(searchMotion.progress) else 0f
                            blurStrength * maxOf(menuBlur.value, lensBlur, menuProgress, searchTravel)
                        }
                    }
                    .testTag("module_foreground")
                    .then(if (menuCoversScreen || searchVisible) Modifier.clearAndSetSemantics {} else Modifier)
                    .then(if (menu || (!menuMotion.dragging && menuMotion.visible) ||
                        (searchCoversScreen && !searchPull.tracking)) Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    } else Modifier),
                containerColor = MaterialTheme.colorScheme.background,
                // In chat the composer owns the IME and emoji space together.
                contentWindowInsets = if (conversation && !searchOwnsInput)
                    WindowInsets.systemBars.union(WindowInsets.displayCutout) else WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    val internalBack = settingsOpen || profileOpen || nav.previousBackStackEntry != null
                    Column(if (ownCard) Modifier.statusBarsPadding() else Modifier) {
                        var titleBounds by remember(contact?.id) { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
                        val headerEffects = androidx.compose.runtime.remember { com.vector.messenger.design.BackdropEffectCache() }
                        val headerBlur = if (conversation && com.vector.messenger.design.backdropBlurAvailable())
                            com.vector.messenger.design.glassBlurRadius() else 0.dp
                        if (!ownCard) DefaultHeader(
                            modifier = Modifier.graphicsLayer {
                                val radius = headerBlur.toPx()
                                renderEffect = headerEffects.at(radius * chats.optionProgress.floatValue, radius)
                                val flight = avatarMotion.flight
                                if (flight != null && conversation != flight.returning) {
                                    alpha = flightPhase(flight.progress.value, 0f, .64f)
                                } else alpha = 1f
                            },
                            conversationNameModifier = Modifier.graphicsLayer {
                                alpha = if (avatarMotion.profileMoving) 0f else 1f
                            }.onGloballyPositioned { titleBounds = it.nameScreenBounds() },
                            title = if (profileOpen && route == Routes.ProfileEdit) "EDIT PROFILE"
                                else if (profileOpen && route == Routes.NewPost) "NEW POST"
                                else if (profileOpen && route == Routes.Post) "POST"
                                else if (profileOpen) ""
                                else if (conversation) contact?.title ?: "Conversation"
                                else if (settingsSearching) "Search settings"
                                else if (settingsOpen && route == SettingsRoutes.Category) SettingsRoutes.title(settingsSection, entry?.arguments?.getString("focus").orEmpty())
                                else if (displayedModule == AppModule.Chats) "DEFAULT" else displayedModule.label,
                            subtitle = if (profileOpen || settingsOpen) "" else if (conversation) { if (chatStatus.live) "Telegram" else "Sample conversation" }
                                else if (displayedModule == AppModule.Chats) {
                                    if (!chatStatus.live) "Demo chats · not synchronized" else when (chatStatus.connection) {
                                        com.vector.core.profile.ProfileConnection.Ready -> "Telegram"
                                        com.vector.core.profile.ProfileConnection.WaitingForNetwork -> "Waiting for network"
                                        else -> "Connecting to Telegram…"
                                    }
                                } else "",
                            compactConversation = conversation,
                            compactModuleSpacing = !settingsOpen && !profileOpen && displayedModule == AppModule.Chats,
                            selectionCount = messageSelection?.takeIf {conversation && !profileOpen && it.session==chatStatus.session && it.chatId==entry?.arguments?.getLong("chatId")}?.count ?: 0,
                            onExitSelection = {entry?.arguments?.getLong("chatId")?.let(chats::exitMessageSelection)},
                            subtitleContent = when {
                                conversation -> ({ key(entry?.id, chatStatus.session) { ConversationHeaderStatus(subtitleSource) } })
                                hasSignal && !internalBack && !settingsOpen && !profileOpen &&
                                    displayedModule == AppModule.Chats && !searchCoversScreen -> ({
                                    ProviderCarousel(provider) { selected ->
                                        provider = selected
                                        uiPreferences.edit().putString("chat_provider", selected.name).apply()
                                    }
                                })
                                else -> null
                            },
                            avatarName = if (conversation) contact?.title else null,
                            avatarPhoto = if (conversation) contact?.photo else null,
                            avatarId = if (conversation) contact?.let { it.userId ?: it.id } ?: 0 else 0,
                            avatarUser = conversation && contact?.userId != null,
                            onContact = if (conversation && chatStatus.live && contact != null) ({ avatarMotion.flight = null; nameOrigin = titleBounds; contactProfileChat = contact.id }) else null,
                            // Root controls stay on the edges; nested screens retain their Back action.
                            leading = {
                                if (internalBack || searchVisible || conversation) {
                                    DefaultIconControl(MaterialSymbols.ArrowBack,
                                        if (settingsOpen) "Back from settings" else if (profileOpen) "Back from profile" else if (searchVisible) "Close search" else if (conversation && displayedModule == AppModule.Contacts) "Back to contacts" else if (conversation) "Back to chats" else "Back within module",
                                        { if (settingsOpen) settingsBack() else if (searchVisible) searchBack() else if (profileOpen) profileBack() else popScreen() },
                                        Modifier.excludeModuleGestures(), quiet = true)
                                } else {
                                    DefaultIconControl(MaterialSymbols.Menu, "Open navigation", { menu = true },
                                        Modifier.excludeModuleGestures(), quiet = true, iconContent = { MenuGestureIcon(gesture, it) })
                                }
                            },
                            trailing = {
                                val chatsRoot = !internalBack && !conversation && displayedModule == AppModule.Chats
                                if (chatsRoot && !searchCoversScreen &&
                                    !settingsOpen && !profileOpen) {
                                    if (activeStories.isNotEmpty() || canPublish)
                                        DefaultStoriesButton(activeStories.isNotEmpty()) {
                                            if (activeStories.isNotEmpty()) storyHub = true else newStory()
                                        }
                                }
                                if (profileOpen) {
                                    val editor = profileModule
                                    if (route == Routes.NewPost && editor != null) {
                                        val posting by editor.state.collectAsStateWithLifecycle()
                                        DefaultAction(if (posting.posting) "Saving…" else "Post", editor::publish,
                                            Modifier.excludeModuleGestures(), compact = true, enabled = canPublishTelegram && !posting.posting)
                                    }
                                    if (route == Routes.ProfileEdit && editor != null) {
                                        val editing by editor.state.collectAsStateWithLifecycle()
                                        val dirty by editor.editDirty.collectAsStateWithLifecycle()
                                        DefaultIconControl(VectorIcons.Check, "Save profile", editor::saveProfile,
                                            Modifier.excludeModuleGestures(), enabled = dirty && editing.details != null &&
                                                !editing.saving && !editing.loading, quiet = true)
                                    }
                                }
                                else if (conversation && contact != null) {
                                    if (chatStatus.live && contact.kind == com.vector.core.ChatKind.Contact)
                                        contact.userId?.takeIf { it > 0 }?.let { com.vector.messenger.calling.VoiceCallButton(it) }
                                    com.vector.messenger.feature.ConversationOptions(
                                        contact, chats, onProfile = { avatarMotion.flight = null; nameOrigin = titleBounds; contactProfileChat = contact.id },
                                        ghostMenu = { working ->
                                            val userId = contact.userId
                                            if (chatStatus.live && contact.kind == com.vector.core.ChatKind.Contact &&
                                                userId != null && userId > 0L) {
                                                val privacy by preferences.ghostState.collectAsStateWithLifecycle()
                                                if (privacy.authenticated && privacy.accountId?.accountKey != userId.toString()) {
                                                    GhostConversationControls(privacy, preferences, working, userId)
                                                }
                                            }
                                        },
                                    )
                                }
                                else if (settingsOpen && !settingsSearching) DefaultIconControl(MaterialSymbols.Search, "Search settings", {
                                    nav.navigate(SettingsRoutes.Search) { launchSingleTop = true }
                                }, Modifier.excludeModuleGestures(), quiet = true)
                                else if (!settingsOpen && internalBack && !conversation) DefaultIconControl(MaterialSymbols.Menu, "Open navigation", { menu = true },
                                    Modifier.excludeModuleGestures(), quiet = true, iconContent = { MenuGestureIcon(gesture, it) })
                            },
                            titleModifier = Modifier.moduleGestureSurface(gesture, ModuleGestureSurface.Header).testTag("header_gesture_surface"),
                        )

                        com.vector.messenger.feature.audio.FloatingAudioPlayer { chatId ->
                            leaveProfileEditor {
                                closeSearch()
                                menu = false
                                profileOpen = false
                                settingsOpen = false
                                startConversation(chatId)
                            }
                        }
                    }
                },
            ) { padding ->
                val overlayHeader = conversation && !searchOwnsInput
                val direction = LocalLayoutDirection.current
                // Each destination owns its top inset so the outgoing list stays still under the chat.
                val chatHost = !settingsOpen && !profileOpen && (displayedModule == AppModule.Chats || displayedModule == AppModule.Contacts)
                val listTop = padding.calculateTopPadding()
                val bodyPadding = if (overlayHeader || chatHost) PaddingValues(
                    start = padding.calculateStartPadding(direction), end = padding.calculateEndPadding(direction),
                    bottom = padding.calculateBottomPadding(), top = 0.dp,
                ) else padding
                CompositionLocalProvider(LocalConversationHeaderInset provides if (overlayHeader) padding.calculateTopPadding() else 0.dp) {
                Box(Modifier.fillMaxSize().padding(bodyPadding).consumeWindowInsets(padding)
                    .moduleGestureSurface(gesture, ModuleGestureSurface.Content).testTag("module_gesture_surface")) {
                    if (settingsOpen) {
                        holder.SaveableStateProvider(AppModule.Settings.name) {
                            VectorNavigationHost(AppModule.Settings, settingsNav, chats, preferences, soundHost, onSearch = {})
                            LaunchedEffect(settingsDestination) {
                                val target = settingsDestination ?: return@LaunchedEffect
                                // The selected page is the root. System Back must never pop to the graph's bootstrap entry.
                                settingsNav.navigate(target) { popUpTo(settingsNav.graph.id) }
                                settingsDestination = null
                            }
                        }
                    } else AnimatedContent(
                        targetState = profileOpen to displayedModule,
                        transitionSpec = {
                            if (menuCoversScreen) EnterTransition.None togetherWith ExitTransition.None
                            else VectorMotionSpec.moduleTransition(navigation.backwards, appearance).using(null)
                        }, label = "Module transition",
                    ) { destination ->
                        val module = destination.second
                        holder.SaveableStateProvider(if (destination.first) "AccountProfile" else module.name) {
                            Box(Modifier.fillMaxSize()) {
                                // Keep the same Chats entry/list alive underneath Search.
                                Box(Modifier.fillMaxSize().then(if (module == AppModule.Chats && searchOwnsInput) Modifier.clearAndSetSemantics {} else Modifier)) {
                                    if (destination.first && profileModule != null) ProfileNavigationHost(
                                        nav = profileNav,
                                        vm = profileModule,
                                        storyRequested = storyCreation == StoryCreation.Telegram && profileOpen &&
                                            canPublishTelegram && !searchCoversScreen,
                                        onStoryHandled = { if (storyCreation == StoryCreation.Telegram) storyCreation = null },
                                        onNewStory = if (canPublish) ::newStory else null,
                                        onBack = { profileBack() },
                                    )
                                    else VectorNavigationHost(module, controllers.getValue(module), chats, preferences,
                                        soundHost, listInset = if (chatHost && !overlayHeader) listTop else null, searchPull = searchPull, onDirectory = if (chatStatus.live) ({ id -> directoryProfile = id }) else null,
                                        onSearch = { openSearch(searchPull.tracking) })
                                }
                            }
                        }
                    }
                }
            }
            }
            AvatarOverlay(avatarMotion, headerAvatar, if (conversation) contact?.id else null)
            // System Back pops an internal screen first, then visit history. At the first root Android exits.
            BackHandler(enabled = !menu && (settingsOpen || profileOpen || searchVisible || transientChats || nav.previousBackStackEntry != null || navigation.history.canGoBack)) {
                if (settingsOpen) {
                    if (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true) { keyboard?.hide(); focusManager.clearFocus() }
                    else settingsBack()
                } else if (profileOpen) {
                    if (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true) { keyboard?.hide(); focusManager.clearFocus() }
                    else profileBack()
                } else if (searchVisible) {
                    // Query the current platform state in the callback, not a Boolean captured
                    // before the IME's asynchronous hide animation/insets delivery.
                    if (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
                        keyboard?.hide(); focusManager.clearFocus()
                    } else searchBack()
                } else if (nav.previousBackStackEntry != null) popScreen() else previousModule()
            }
            discardProfileEdit?.let { leave ->
                DefaultDialog("Discard profile edits?", { discardProfileEdit = null }) {
                    DefaultAction("Keep editing", { discardProfileEdit = null })
                    DefaultAction("Discard changes", {
                        discardProfileEdit = null
                        profileModule?.beginEdit(reset = true)
                        leave()
                    }, destructive = true)
                }
            }
            (directoryProfile ?: contactProfileChat)?.let { id ->
                val fromDirectory = directoryProfile != null
                fun dismissProfile() { directoryProfile = null; contactProfileChat = null; nameOrigin = null }
                fun message() {
                    dismissProfile()
                    if (fromDirectory) {
                        chats.open(id)
                        controllers.getValue(AppModule.Contacts).navigate(Routes.conversation(id)) { launchSingleTop = true }
                    }
                }
                key(id, fromDirectory) {
                    ContactProfileScreen(id, onClose = ::dismissProfile, onMessage = ::message,
                        directory = fromDirectory, conversation = contact?.takeIf { it.id == id } ?: allChats.find { it.id == id },
                        nameOrigin = if (fromDirectory) null else nameOrigin, chatModel = chats,
                        onSearch = { message(); chats.showChatTool(id, "search") },
                        onDiscussion = { discussion -> dismissProfile(); startConversation(discussion) })
                }
            }
            com.vector.messenger.calling.VoiceCallHost()
        }
    }
    }
        if (storyHub) DefaultStoriesHub(activeStories, { storyHub = false },
            if (canPublish) ({ storyHub = false; newStory() }) else null)
        if (!searchCoversScreen && storyCreation == StoryCreation.ChooseAccount) {
            DefaultStoryAccountPicker(canPublishTelegram, canComposeSignal,
                onClose = { storyCreation = null },
                onTelegram = { if (storyCreation == StoryCreation.ChooseAccount) openTelegramStory() },
                onSignal = { if (storyCreation == StoryCreation.ChooseAccount) storyCreation = StoryCreation.Signal })
        }
        if (!searchCoversScreen && storyCreation == StoryCreation.Signal)
            SignalStoryComposer { if (storyCreation == StoryCreation.Signal) storyCreation = null }
        SearchOverlay(searchVisible, searchVisible && !menu && !floatingInterface,
            search, searchScope, { searchScopeName = it.name }, ::closeSearch,
            onOpen = ::startConversation,
            onMessage = { chat, id ->
                chats.rememberSearchedChat(chat)
                chats.showSearchHit(chat.id, id)
                startConversation(chat.id)
            },
            onCreated = { chat, notice ->
                chats.rememberSearchedChat(chat)
                startConversation(chat.id)
                if (notice != null) scope.launch { snackbar.showSnackbar(notice) }
            },
            modifier = Modifier.zIndex(-1f), spatial = searchMotion, pull = searchPull,
            onNewStory = if (canPublish) ::newStory else null,
            onMusic = {
                closeSearch()
                transientChats = false
                navigation.select(AppModule.Music)
            })
        if (searchVisible || (searchMotion.visible && (searchPull.sharedIcon || searchMotion.searchActivated))) {
            SearchField(search, searchScope, searchVisible && !menu && !floatingInterface, searchMotion, searchPull,
                Modifier.zIndex(1f).fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 8.dp))
        }
        VectorModuleMenu(
            menu, navigation.module, onDismiss = { menu = false },
            onSelect = { module ->
                menu = false
                tileOrigin = null
                leaveProfileEditor {
                    profileOpen = false
                    settingsOpen = false
                    transientChats = false
                    navigation.select(module)
                }
            },
            onAccount = { menu = false; onAccount() },
            onAddAccount = { menu = false; onAddAccount() },
            onProfile = { menu = false; openProfile() },
            onSearch = {
                menu = false
                leaveProfileEditor {
                    profileOpen = false
                    openSearch()
                }
            },
            scrollPosition = menuScrollPosition,
            motion = menuMotion,
            modifier = Modifier.zIndex(-1f),
            onTileBounds = { section, bounds ->
                tileOrigin = bounds?.let { MenuTileOrigin(section, it, menuViewport) }
            },
            onSettings = { openSettings(SettingsRoutes.category(it)) },
        )
        tileOrigin?.let { MenuTileTransition(it, settingsOpen, menuViewport) }
        BackHandler(enabled = menu) { menu = false }
    }
}

@Composable
private fun VectorNavigationHost(
    module: AppModule,
    nav: androidx.navigation.NavHostController,
    chats: ChatsViewModel,
    preferences: PreferencesViewModel,
    sounds: com.vector.messenger.sound.DefaultSounds?,
    listInset: androidx.compose.ui.unit.Dp? = null,
    searchPull: PullSearchState? = null,
    onDirectory: ((Long) -> Unit)? = null,
    onSearch: () -> Unit,
) {
    val appearance = LocalAppearance.current
    val inset by rememberUpdatedState(listInset)
    val timing by rememberUpdatedState(VectorMotionSpec.duration(365, appearance))
    val exitTiming by rememberUpdatedState(VectorMotionSpec.duration(290, appearance))
    val fadeTiming by rememberUpdatedState(VectorMotionSpec.duration(235, appearance))
    val amount by rememberUpdatedState(VectorMotionSpec.strength(appearance))
    NavHost(navController = nav, startDestination = module.name,
        enterTransition = { VectorMotionSpec.screenEnter(appearance) }, exitTransition = { VectorMotionSpec.screenExit(appearance) },
        popEnterTransition = { VectorMotionSpec.screenEnter(appearance, backwards = true) },
        popExitTransition = { VectorMotionSpec.screenExit(appearance, backwards = true) }) {
        when (module) {
            AppModule.Chats, AppModule.Contacts -> {
                composable(module.name,
                    exitTransition = { fadeOut(tween(fadeTiming, easing = FlightEase)) },
                    popEnterTransition = { fadeIn(tween(exitTiming, easing = FlightEase)) }
                ) {
                    var lastTop by remember { mutableStateOf(0.dp) }
                    val top = inset ?: lastTop
                    SideEffect { lastTop = top }
                    Box(Modifier.fillMaxSize().padding(top = top)) {
                        val open: (Long) -> Unit = { id -> chats.open(id); nav.navigate(Routes.conversation(id)) { launchSingleTop = true } }
                        if (module == AppModule.Chats) ChatsScreen(chats, onSelect = open, onSearch = onSearch, spatialPull = searchPull)
                        else {
                            val allChats by chats.chats.collectAsStateWithLifecycle()
                            ContactsScreen(allChats.filter { it.isContact }, unified = true, onSelect = onDirectory ?: open)
                        }
                    }
                }
                composable(Routes.Conversation,
                    arguments = listOf(navArgument("chatId") { type = NavType.LongType }),
                    enterTransition = { conversationEnter(timing, fadeTiming, amount) },
                    popExitTransition = { conversationExit(exitTiming, amount) },
                    popEnterTransition = { VectorMotionSpec.screenEnter(appearance, backwards = true) }
                ) { entry ->
                    ConversationScreen(entry.arguments!!.getLong("chatId"), chats, openLinkedChat = { id ->
                        chats.open(id)
                        nav.navigate(Routes.conversation(id)) { launchSingleTop = true }
                    })
                }
            }
            AppModule.Music -> {
                composable(module.name) { MusicScreen(onSection = { nav.navigate("library/$it") { launchSingleTop = true } }) }
                composable(Routes.MusicSection, arguments = listOf(navArgument("section") { type = NavType.StringType })) { entry ->
                    MusicSectionScreen(entry.arguments!!.getString("section") ?: "Tracks")
                }
            }
            AppModule.Downloads -> composable(module.name) { DownloadsScreen() }
            AppModule.Settings -> {
                val navigateSettings: (String) -> Unit = { target ->
                    val entry = nav.currentBackStackEntry
                    val current = when (entry?.destination?.route) {
                        SettingsRoutes.Category -> SettingsRoutes.category(
                            entry.arguments?.getString("section").orEmpty(),
                            entry.arguments?.getString("focus").orEmpty(),
                        )
                        else -> entry?.destination?.route
                    }
                    if (target != current) nav.navigate(target)
                }
                composable(module.name) { }
                composable(SettingsRoutes.Search) { SettingsScreen(preferences, navigateSettings, page = "search", soundEngine = sounds) }
                composable(SettingsRoutes.Category, arguments = listOf(navArgument("section") { type = NavType.StringType }, navArgument("focus") { type = NavType.StringType; defaultValue = "" })) { entry ->
                    val section = entry.arguments?.getString("section").orEmpty()
                    if (section != "music") SettingsScreen(preferences, navigateSettings,
                        page = section, focus = entry.arguments?.getString("focus").orEmpty(), soundEngine = sounds)
                }
            }

        }
    }
}

@Composable
private fun ProfileNavigationHost(
    nav: androidx.navigation.NavHostController,
    vm: ProfileModuleViewModel,
    storyRequested: Boolean,
    onStoryHandled: () -> Unit,
    onNewStory: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val appearance = LocalAppearance.current
    NavHost(navController = nav, startDestination = Routes.Profile,
        enterTransition = { VectorMotionSpec.screenEnter(appearance) }, exitTransition = { VectorMotionSpec.screenExit(appearance) },
        popEnterTransition = { VectorMotionSpec.screenEnter(appearance, backwards = true) }, popExitTransition = { VectorMotionSpec.screenExit(appearance, backwards = true) }) {
        composable(Routes.Profile) {
            ProfileModuleHome(vm, onBack = onBack,
                onEdit = { nav.navigate(Routes.ProfileEdit) { launchSingleTop = true } },
                onNew = onNewStory,
                onPost = { nav.navigate("profile/post/$it") { launchSingleTop = true } })
        }
        composable(Routes.ProfileEdit) { EditProfileScreen(vm) { nav.popBackStack() } }
        composable(Routes.NewPost) { NewPostScreen(vm) { nav.popBackStack() } }
        composable(Routes.Post, arguments = listOf(navArgument("postId") { type = NavType.StringType })) { entry ->
            val id = entry.arguments?.getString("postId")?.toIntOrNull()
            if (id != null) TelegramPostScreen(vm, id) { nav.popBackStack() } else DefaultAction("Back", onBack)
        }
    }

    val destination by nav.currentBackStackEntryAsState()
    val handled by rememberUpdatedState(onStoryHandled)
    LaunchedEffect(storyRequested, destination) {
        if (!storyRequested) return@LaunchedEffect
        val home = destination ?: return@LaunchedEffect
        if (home.destination.route == Routes.NewPost) {
            handled()
        } else if (home.destination.route == Routes.Profile) {
            home.lifecycle.withResumed {
                if (nav.currentBackStackEntry === home) {
                    nav.navigate(Routes.NewPost) { launchSingleTop = true }
                    handled()
                }
            }
        }
    }
}

private enum class StoryCreation { ChooseAccount, Telegram, Signal }

internal fun conversationEnter(timing: Int, fadeTiming: Int, amount: Float) =
    fadeIn(tween(fadeTiming, easing = FlightEase)) +
        scaleIn(tween(timing, easing = FlightEase), initialScale = 1f - .018f * amount,
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.18f, .08f))

internal fun conversationExit(exitTiming: Int, amount: Float) =
    fadeOut(tween(exitTiming, easing = FlightEase)) +
        scaleOut(tween(exitTiming, easing = FlightEase), targetScale = 1f - .018f * amount,
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.18f, .08f))

package com.vector.messenger.feature

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.vector.core.*
import com.vector.core.media.*
import com.vector.messenger.design.*
import com.vector.messenger.telegram.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Full-screen Message Control reuses the shared backdrop and lifts only the selected bubble. */
@Composable
internal fun MessageContextMenu(message: Message?, anchor: Rect?, chats: List<Chat>, live: Boolean,
    client: TdlibExpressionClient?, canCompose: Boolean, loadMore: () -> Unit,
    sourceBounds: () -> Rect?, onReleased: () -> Unit,
    onDismiss: () -> Unit, onReply: (Message) -> Unit, onEdit: (Message) -> Unit,
    forward: suspend (Long,List<Long>,Long) -> SendResult,
    onSelect: (Message) -> Unit, onDelete: (Message) -> Unit, onSelectText: (Message) -> Unit,
    onRetry: (Message) -> Unit, onLocalPhoto: (Message) -> Unit, onDemoReaction: (Message,String) -> Unit,
    onDownload: ((Message) -> Unit)?, onOpenMedia: ((Message) -> Unit)?,
    preview: @Composable (Message) -> Unit, extraActions: @Composable (Message) -> Unit) {
    var retained by remember { mutableStateOf(message) }
    var retainedAnchor by remember { mutableStateOf(anchor) }
    SideEffect { if (message != null) { retained=message; retainedAnchor=anchor } }
    val visibility = remember { MutableTransitionState(false) }.apply { targetState=message!=null }
    val appearance=LocalAppearance.current
    val transition=updateTransition(visibility,label="Message Control")
    val progress by transition.animateFloat(transitionSpec={ tween(VectorMotionSpec.duration(220,appearance),easing=LinearOutSlowInEasing) },label="Message Control visibility") { if(it) 1f else 0f }
    val released by rememberUpdatedState(onReleased)
    LaunchedEffect(visibility.currentState,visibility.targetState,visibility.isIdle) {
        if(visibility.isIdle && !visibility.currentState && !visibility.targetState)released()
    }
    if (!visibility.currentState && !visibility.targetState) return
    // Retention exists only for the exit animation. Never use the previous message to
    // initialize the next menu: its keyed loader would otherwise populate disposed state.
    val selected=message ?: retained ?: return
    val activeAnchor=if(message!=null)anchor else retainedAnchor
    var returnToSource by remember(selected.chatId,selected.id) {mutableStateOf(false)}
    val currentSource=sourceBounds()
    val original=activeAnchor
    val sourceValid=currentSource!=null && original!=null &&
        kotlin.math.abs(currentSource.left-original.left)<2f && kotlin.math.abs(currentSource.top-original.top)<2f &&
        kotlin.math.abs(currentSource.width-original.width)<2f && kotlin.math.abs(currentSource.height-original.height)<2f
    val closeMenu: () -> Unit = { returnToSource=sourceValid;onDismiss() }
    val colors=DefaultDesign.colors
    var page by remember(selected.chatId,selected.id) { mutableStateOf("main") }
    var actions by remember(selected.chatId,selected.id) { mutableStateOf<ContextActions?>(null) }
    var reactions by remember(selected.chatId,selected.id) { mutableStateOf(ContextReactions(emptyList(),false)) }
    var loading by remember(selected.chatId,selected.id) { mutableStateOf(live && !selected.localCopy) }
    var working by remember(selected.chatId,selected.id) { mutableStateOf(false) }
    var error by remember(selected.chatId,selected.id) { mutableStateOf<String?>(null) }
    var query by remember(selected.chatId,selected.id) { mutableStateOf("") }
    var report by remember(selected.chatId,selected.id) {mutableStateOf<ContextReport?>(null)}
    var comment by remember(selected.chatId,selected.id) {mutableStateOf("")}
    var retry by remember(selected.chatId,selected.id) {mutableIntStateOf(0)}
    val scope=rememberCoroutineScope()
    val clipboard=LocalClipboardManager.current
    LaunchedEffect(message?.chatId,message?.id,message?.localCopy,live,client,retry) {
        val target=message ?: return@LaunchedEffect
        if (target.localCopy || !live) {loading=false;return@LaunchedEffect}
        loading=true;actions=null;reactions=ContextReactions(emptyList(),false);error=null
        try {
            if(client==null)throw IllegalStateException("Message actions unavailable")
            val loaded=client.contextActions(target.chatId,target.id)
            actions=loaded
            if (!target.isService && target.delivery !in listOf(Delivery.Sending,Delivery.Failed))
                reactions=client.contextReactions(loaded.account,target.chatId,target.id)
        } catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){error="Some actions are unavailable. Check your connection or reopen the menu."}
        finally {loading=false}
    }
    fun act(block:suspend () -> Unit) {
        if(working || message==null)return
        working=true;error=null
        scope.launch {
            try {block();closeMenu()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){error="Telegram could not complete this action. Check the message, permissions and connection before retrying."}
            finally {working=false}
        }
    }
    fun react(reaction:ContextReaction) {
        if(!live) {onDemoReaction(selected,reaction.emoji);closeMenu()}
        else {val owner=actions?.account ?: return;act { client?.contextReact(owner,selected.chatId,selected.id,reaction) ?: throw IllegalStateException() }}
    }
    fun sendReport(option:String="",text:String="") {
        val owner=actions?.account ?: return
        if(working || message==null)return
        working=true;error=null
        scope.launch {
            try {
                val next=client?.contextReport(owner,selected.chatId,selected.id,option,text) ?: throw IllegalStateException()
                if(next.done)closeMenu() else {report=next;page="report"}
            } catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){error="Telegram did not confirm a completed report. Please try again later."}
            finally {working=false}
        }
    }
    val available=if(selected.localCopy) emptyList() else if (!live) listOf("😀","❤","👍","🔥","👎").map {ContextReaction(it)} else reactions.choices
    MessageLiftSurface(selected, activeAnchor, progress, visibility.targetState || returnToSource && sourceValid,
        working, closeMenu, preview) {
                    if(page=="main") {
                        if(live && !selected.localCopy && actions==null) {
                            Text(if(loading)"Loading message actions…" else "Message actions could not be loaded.",Modifier.padding(16.dp),color=colors.secondary,style=MaterialTheme.typography.bodyMedium)
                            if(!loading)MenuAction("Retry",VectorIcons.Refresh){retry++}
                        } else {
                        if(available.isNotEmpty() || reactions.custom && !selected.localCopy) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.SpaceBetween) {
                                available.take(5).forEachIndexed { index, reaction -> key(reaction.key) {
                                    val chosen=selected.reactions.any {it.chosen && it.emoji.replace("\uFE0F","")==reaction.emoji.replace("\uFE0F","")}
                                    ReactionControl(reaction,chosen,!working, progress, index){react(reaction)}
                                } }
                                ReactionControl(ContextReaction("+"),false,!working, progress, 5){page="reactions"}
                            }
                            MenuSeparator()
                        }
                        if(!selected.localCopy && canCompose && (actions?.reply==true || !live)) MenuAction("Reply",VectorIcons.Reply){onReply(selected);closeMenu()}
                        if(selected.text.isNotBlank() && (selected.localCopy || actions?.copy==true || !live && selected.canSave))
                            MenuAction("Copy",VectorIcons.Copy){clipboard.setText(AnnotatedString(selected.text));closeMenu()}
                        if(actions?.forward==true && !selected.localCopy) MenuAction("Forward",VectorIcons.Forward){page="forward"}
                        MenuAction("Select",VectorIcons.Select){onSelect(selected);closeMenu()}
                        if(!selected.localCopy && canCompose && (actions?.edit==true || !live && selected.outgoing) && selected.text.isNotBlank() && selected.media==null && selected.attachment==null)
                            MenuAction("Edit",MaterialSymbols.Edit){onEdit(selected);closeMenu()}
                        if(selected.localPhoto) MenuAction("View preserved photo",VectorIcons.Views){onLocalPhoto(selected);closeMenu()}
                        if(selected.delivery==Delivery.Failed && selected.canRetry && selected.retryAt<=System.currentTimeMillis()) MenuAction("Retry message",VectorIcons.Refresh){onRetry(selected);closeMenu()}
                        MenuAction("More",VectorIcons.More){page="more"}
                        if(loading) Text("Checking available actions…",Modifier.padding(horizontal=16.dp,vertical=6.dp),color=colors.secondary,style=MaterialTheme.typography.labelSmall)
                        if(selected.localCopy || actions?.delete==true) {
                            MenuSeparator()
                            MenuAction(if(selected.localCopy) "Delete local copy" else "Delete",MaterialSymbols.Delete,true){onDelete(selected);closeMenu()}
                        }
                        }
                    } else {
                        MenuAction(when(page){"forward"->"Forward to…";"reactions"->"Reactions";"emoji"->"Choose reaction";"report","reportConfirm"->"Report message";else->"More actions"},VectorIcons.Reply){page="main"}
                        MenuSeparator()
                        when(page) {
                            "reactions" -> {
                                LazyVerticalGrid(GridCells.Fixed(6),Modifier.heightIn(max=240.dp).height(192.dp)) {
                                    items(available,key={it.key}) { reaction -> ReactionControl(reaction,false,!working){react(reaction)} }
                                }
                                MenuAction("Emoji picker",VectorIcons.Emoji){page="emoji"}
                            }
                            "emoji" -> Box(Modifier.height(270.dp)) { ConversationEmojiContent(selected.chatId,{ emoji,id ->
                                val reaction=available.firstOrNull {if(id!=0L)it.customId==id else it.customId==0L && it.emoji.replace("\uFE0F","")==emoji.replace("\uFE0F","")}
                                    ?: if(id!=0L && reactions.custom) ContextReaction(emoji,id) else null
                                if(reaction!=null)react(reaction) else error="This reaction is not available for this message."
                            },compact=true) }
                            "forward" -> {
                                BasicTextField(query,{query=it},Modifier.fillMaxWidth().heightIn(min=DefaultDesign.minimumTarget).padding(horizontal=16.dp,vertical=12.dp),
                                    singleLine=true,textStyle=MaterialTheme.typography.bodyMedium.copy(color=colors.text),
                                    decorationBox={field -> if(query.isEmpty())Text("Search conversations",color=colors.secondary,style=MaterialTheme.typography.bodyMedium);field()})
                                val destinations=chats.filter {it.canSend && it.title.contains(query,true)}
                                LazyColumn(Modifier.height(220.dp)) {
                                    items(destinations,key={it.id}) {chat -> MenuAction(chat.title,VectorIcons.Chat,enabled=!working){
                                        val owner=actions?.account ?: return@MenuAction
                                        if(!working && message!=null){working=true;error=null;scope.launch {
                                            try {val result=if(client?.messageAccount!=owner)SendResult.Rejected(com.vector.core.provider.ProviderError.AccountUnavailable)
                                                else forward(selected.chatId,listOf(selected.id),chat.id)
                                                if(result==SendResult.Sent)closeMenu()else error=forwardingError(result)}
                                            catch(cancelled:CancellationException){throw cancelled}
                                            catch(_:Exception){error="Forwarding was not confirmed. Check the destination before retrying."}
                                            finally {working=false}
                                        }}
                                    } }
                                    if(destinations.isEmpty())item {Text("No matching loaded conversations",Modifier.padding(16.dp),color=colors.secondary,style=MaterialTheme.typography.bodySmall)}
                                }
                                MenuAction("Load more conversations",VectorIcons.Refresh,enabled=!working,action=loadMore)
                            }
                            "reportConfirm" -> {
                                Text("Send a report about this message to Telegram?",Modifier.padding(16.dp),color=colors.secondary,style=MaterialTheme.typography.bodyMedium)
                                MenuAction("Choose report reason",VectorIcons.Report,enabled=!working){sendReport()}
                            }
                            "report" -> {
                                report?.let { step ->
                                    Text(step.title,Modifier.padding(horizontal=16.dp,vertical=8.dp),color=colors.secondary,style=MaterialTheme.typography.bodySmall)
                                    step.options.forEach { (id,label) -> MenuAction(label,VectorIcons.Report,enabled=!working){sendReport(id)} }
                                    step.textOption?.let {option ->
                                        BasicTextField(comment,{comment=it.take(512)},Modifier.fillMaxWidth().heightIn(min=80.dp).padding(16.dp),
                                            textStyle=MaterialTheme.typography.bodyMedium.copy(color=colors.text),
                                            decorationBox={field -> if(comment.isEmpty())Text(if(step.optional)"Comment (optional)" else "Describe the problem",color=colors.secondary);field()})
                                        MenuAction("Submit report",VectorIcons.Report,enabled=!working && (step.optional || comment.isNotBlank())){sendReport(option,comment)}
                                    }
                                }
                            }
                            else -> {
                                if(selected.text.isNotBlank() && (selected.localCopy || actions?.copy==true || !live && selected.canSave)) MenuAction("Select text",VectorIcons.Select){onSelectText(selected);closeMenu()}
                                if(actions?.pin==true && !selected.localCopy) MenuAction(if(actions!!.pinned)"Unpin message" else "Pin message",VectorIcons.Pin,enabled=!working){
                                    val current=actions ?: return@MenuAction
                                    act {client?.contextPin(current.account,selected.chatId,selected.id,current.pinned) ?: throw IllegalStateException()}
                                }
                                if(selected.media?.kind?.let { it != com.vector.core.media.MediaKind.Document } == true && actions?.save==true && !selected.localCopy) {
                                    if(onDownload!=null)MenuAction("Save to Downloads",VectorIcons.Download){onDownload(selected);closeMenu()}
                                    if(onOpenMedia!=null)MenuAction("Open media",VectorIcons.Views){onOpenMedia(selected);closeMenu()}
                                }
                                if(actions?.report==true && !selected.localCopy)MenuAction("Report",VectorIcons.Report){page="reportConfirm"}
                                extraActions(selected)
                                MenuAction("Close",VectorIcons.Check,enabled=!working,action=closeMenu)
                            }
                        }
                    }
                    if(working)Text("Applying…",Modifier.padding(horizontal=16.dp,vertical=6.dp),color=colors.secondary,style=MaterialTheme.typography.labelSmall)
                    error?.let {Text(it,Modifier.padding(horizontal=16.dp,vertical=8.dp),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
    }
}

@Composable
internal fun MessageLiftSurface(
    selected: Message, activeAnchor: Rect?, progress: Float, followSource: Boolean, working: Boolean,
    closeMenu: () -> Unit, preview: @Composable (Message) -> Unit, panel: @Composable ColumnScope.() -> Unit,
) {
    val appearance = LocalAppearance.current
    val original = activeAnchor
    DefaultFloatingOverlay(onDismiss={if(!working)closeMenu()},transitionProgress=progress) {
        var viewport by remember { mutableStateOf(Rect.Zero) }
        var travel by remember(selected.chatId,selected.id) {mutableStateOf(Offset.Zero)}
        val lastTranslation=remember(selected.chatId,selected.id) {FloatArray(2)}
        val interaction=remember {MutableInteractionSource()}
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().onGloballyPositioned { viewport=it.boundsInWindow() }) {
            Box(Modifier.matchParentSize().clickable(interactionSource=interaction,indication=null) {if(!working)closeMenu()}
                .pointerInput(working) {
                    if(!working) {
                        var distance=0f
                        detectVerticalDragGestures(onDragStart={distance=0f},onDragCancel={distance=0f},onDragEnd={if(distance>56.dp.toPx())closeMenu()}) {change,amount ->
                            distance=(distance+amount).coerceAtLeast(0f);change.consume()
                        }
                    }
                })
            Layout(content={
                Box(Modifier.verticalScroll(rememberScrollState()).graphicsLayer {
                    val moving=original!=null && followSource
                    if(moving) {lastTranslation[0]=travel.x*(1f-progress);lastTranslation[1]=travel.y*(1f-progress)}
                    alpha=if(moving)1f else progress
                    translationX=lastTranslation[0];translationY=lastTranslation[1]
                }) {
                    preview(selected)
                    // This hit shield prevents media playback, reaction and reply gestures in the lifted copy.
                    Box(Modifier.matchParentSize().clickable(interactionSource=remember {MutableInteractionSource()},indication=null) {})
                }
                Column(Modifier.graphicsLayer {
                    val reveal=((progress-.15f)/.85f).coerceIn(0f,1f)
                    alpha=reveal
                    translationY=8.dp.toPx()*VectorMotionSpec.strength(appearance)*(1f-reveal)
                }.clickable(interactionSource=remember {MutableInteractionSource()},indication=null) {if(!working)closeMenu()}
                    .verticalScroll(rememberScrollState()).padding(vertical=4.dp).semantics {paneTitle="Message Control"}) {
                    panel()
                }
            },modifier=Modifier.fillMaxSize()) {measurables,constraints ->
                val margin=20.dp.roundToPx();val gap=12.dp.roundToPx()
                val availableWidth=(constraints.maxWidth-2*margin).coerceAtLeast(1)
                val width=minOf(600.dp.roundToPx(),availableWidth)
                val top=minOf(28.dp.roundToPx(),constraints.maxHeight/10)
                val previewWidth=minOf((activeAnchor?.width?.toInt() ?: 310.dp.roundToPx()).coerceAtLeast(1),availableWidth)
                val previewHeight=minOf(320.dp.roundToPx(),(constraints.maxHeight*.36f).toInt()).coerceAtLeast(1)
                val bubble=measurables[0].measure(Constraints(maxWidth=previewWidth,maxHeight=previewHeight))
                val panel=measurables[1].measure(Constraints(minWidth=width,maxWidth=width,maxHeight=(constraints.maxHeight-top-bubble.height-gap-12.dp.roundToPx()).coerceAtLeast(1)))
                val panelX=(constraints.maxWidth-width)/2
                val bubbleX=if(selected.outgoing)panelX+width-bubble.width else panelX
                travel=activeAnchor?.let {Offset(it.left-viewport.left-bubbleX,it.top-viewport.top-top)} ?: Offset.Zero
                layout(constraints.maxWidth,constraints.maxHeight){bubble.placeRelative(bubbleX,top);panel.placeRelative(panelX,top+bubble.height+gap)}
            }
            if(working)Box(Modifier.matchParentSize().clickable(interactionSource=remember {MutableInteractionSource()},indication=null) {})
        }
    }
}

@Composable
private fun MenuSeparator() {Box(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=3.dp).height(1.dp).background(DefaultDesign.colors.line.copy(alpha=.65f)))}

@Composable
internal fun MenuAction(label:String,icon:ImageVector,destructive:Boolean=false,enabled:Boolean=true,action:()->Unit) {
    val interaction=remember {MutableInteractionSource()};val pressed by interaction.collectIsPressedAsState()
    val tint = when {
        !enabled -> DefaultDesign.colors.secondary
        destructive -> MaterialTheme.colorScheme.error
        else -> DefaultDesign.colors.text
    }
    Row(Modifier.fillMaxWidth().heightIn(min=DefaultDesign.minimumTarget).background(if(pressed)DefaultDesign.colors.raised.copy(alpha=.65f) else Color.Transparent)
        .clickable(interactionSource=interaction,indication=null,enabled=enabled,role=Role.Button,onClick=action).padding(horizontal=16.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        DesignIcon(icon, null, Modifier.size(DefaultDesign.iconSize), tint = if (!enabled || destructive) tint else SettingsIcons.tint(icon))
        Text(label,color=tint,style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

@Composable
private fun ReactionControl(
    reaction: ContextReaction, chosen: Boolean, enabled: Boolean,
    progress: Float = 1f, index: Int = 0, onClick: () -> Unit,
) {
    val interaction=remember {MutableInteractionSource()};val pressed by interaction.collectIsPressedAsState()
    val appearance=LocalAppearance.current
    val scale by animateFloatAsState(if(pressed)VectorMotionSpec.pressScale(.88f,appearance) else 1f,VectorMotionSpec.press(pressed,appearance),label="Reaction press")
    val strength = VectorMotionSpec.strength(appearance)
    val reveal = ((progress - index * .055f) / .72f).coerceIn(0f, 1f)
    Box(Modifier.size(48.dp).graphicsLayer {
            scaleX = scale * (1f - .18f * (1f - reveal) * strength)
            scaleY = scaleX
            translationY = 6.dp.toPx() * (1f - reveal) * strength
            alpha = reveal
        }
        .clickable(interactionSource=interaction,indication=null,enabled=enabled,role=Role.Button,onClick=onClick)
        .semantics {contentDescription=if(reaction.emoji=="+")"More reactions" else if(chosen)"Remove ${reaction.emoji} reaction" else "React ${reaction.emoji}";selected=chosen},contentAlignment=Alignment.Center) {
        if (chosen) Box(Modifier.size(40.dp).background(DefaultDesign.colors.accent.copy(alpha = .22f),
            androidx.compose.foundation.shape.CircleShape))
        CustomEmojiText(reaction.emoji,if(reaction.customId!=0L)listOf(CustomEmoji(0,reaction.emoji.length,reaction.customId)) else emptyList(),
            color=if(chosen)DefaultDesign.colors.accent else DefaultDesign.colors.text,style=MaterialTheme.typography.bodyLarge.copy(fontSize=23.sp))
    }
}

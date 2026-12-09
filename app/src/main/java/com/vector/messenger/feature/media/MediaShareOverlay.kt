package com.vector.messenger.feature.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.media.MediaItem
import com.vector.messenger.design.*
import com.vector.messenger.feature.*
import com.vector.messenger.telegram.*
import kotlinx.coroutines.*

val LocalShareChats = staticCompositionLocalOf<ChatsViewModel?> { null }

@Composable internal fun MediaShareOverlay(visible: Boolean, item: MediaItem, vm: MediaViewModel, canExport: Boolean,
    downloaded: Boolean, external: () -> Unit, dismiss: () -> Unit) {
    RecipientShareOverlay(visible, "Share media", item.chatId to item.messageId, vm.sharing,
        authorize = { service, session -> service.canForward(session, item) },
        send = { service, session, recipient -> service.forward(session, item, recipient) },
        canExport = canExport, readyToExport = downloaded, external = external,
        requestExport = { vm.download(item) }, dismiss = dismiss)
}

@Composable internal fun RecipientShareOverlay(visible: Boolean, title: String, source: Any, service: MediaSharing?,
    authorize: suspend (MediaSharing, MediaShareSession) -> Boolean,
    send: suspend (MediaSharing, MediaShareSession, MediaRecipient) -> Unit,
    canExport: Boolean, readyToExport: Boolean, external: () -> Unit, requestExport: () -> Unit = {}, dismiss: () -> Unit) {
    val chats=LocalShareChats.current
    val currentAuthorize by rememberUpdatedState(authorize)
    val currentSend by rememberUpdatedState(send)
    val loaded by (chats?.chats ?: remember {kotlinx.coroutines.flow.MutableStateFlow(emptyList<com.vector.core.Chat>())}).collectAsStateWithLifecycle()
    val session=remember(source,visible,service) {service?.session()}
    var query by remember(source) {mutableStateOf("")};var remote by remember(source) {mutableStateOf(emptyList<MediaRecipient>())}
    var saved by remember(source) {mutableStateOf<MediaRecipient?>(null)}
    val selected=remember(source){mutableStateMapOf<String,MediaRecipient>()}
    val accepted=remember(source){mutableStateMapOf<String,Boolean>()};val uncertain=remember(source){mutableStateMapOf<String,Boolean>()}
    var allowed by remember(source){mutableStateOf(false)};var loading by remember(source){mutableStateOf(false)}
    var working by remember {mutableStateOf(false)};var error by remember(source){mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(visible,source,service) {
        if(visible && service!=null && session!=null){loading=true;allowed=false;query="";selected.clear();accepted.clear();uncertain.clear();error=null
            try {allowed=currentAuthorize(service,session);if(allowed)saved=service.saved(session)}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){error="Internal sharing is unavailable for this message or session."}
            finally {loading=false}
        }
    }
    LaunchedEffect(query,visible,allowed) {
        if(!visible || !allowed || service==null || session==null)return@LaunchedEffect
        remote=emptyList();if(query.isNotBlank()){delay(250)
            try {remote=service.search(session,query)}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){error="Could not search Telegram. Loaded conversations are still available."}
        }
    }
    val rows=(listOfNotNull(saved)+loaded.filter {it.canSend}.map {MediaRecipient(it.userId?.let {u->"u:$u"} ?: "c:${it.id}",it.title,it.id,it.userId)}+remote)
        .distinctBy {it.key}.filter {it.title.contains(query,true)}
    DefaultActionOverlay(visible,title,{if(!working)dismiss()}) {
        if(allowed){
            DefaultInput(query,{query=it},"Search contacts and conversations",Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxWidth().height(260.dp)) {
                items(rows,key={it.key}) {recipient ->
                    val done=accepted[recipient.key]==true;val pending=uncertain[recipient.key]==true
                    MenuAction((if(done)"Sent · " else if(pending)"Check chat · " else "")+recipient.title,
                        if(recipient.key in selected || done)VectorIcons.Check else VectorIcons.Chat,enabled=!working && !done && !pending) {
                        if(recipient.key in selected)selected.remove(recipient.key) else selected[recipient.key]=recipient
                    }
                }
            }
            MenuAction("Load more conversations",VectorIcons.Refresh,enabled=!working) {chats?.moreChats()}
            MenuAction("Send to ${selected.keys.count {accepted[it]!=true && uncertain[it]!=true}} recipients",VectorIcons.Send,
                enabled=!working && selected.keys.any {accepted[it]!=true && uncertain[it]!=true}) {
                val targets=selected.values.filter {accepted[it.key]!=true && uncertain[it.key]!=true}.toList()
                working=true;error=null
                scope.launch {
                    try {for(target in targets){
                        try {currentSend(requireNotNull(service),requireNotNull(session),target);accepted[target.key]=true}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(_:Exception){uncertain[target.key]=true;error="Sending to ${target.title} was not confirmed. Check that chat before retrying; no automatic retry was made.";break}
                    };if(targets.isNotEmpty() && targets.all {accepted[it.key]==true})dismiss()}
                    finally {working=false}
                }
            }
        }else if (service != null) Text(if(loading)"Checking sharing permissions…" else "Internal sharing is unavailable.",color=DefaultDesign.colors.secondary)
        if(canExport)MenuAction(if(readyToExport)"Share externally through Android" else "Download for external sharing",if(readyToExport)VectorIcons.Share else VectorIcons.Download,enabled=!working) {
            if(readyToExport)external() else requestExport()
        }
        if(working)Text("Sending…",color=DefaultDesign.colors.secondary)
        error?.let {Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
    }
}

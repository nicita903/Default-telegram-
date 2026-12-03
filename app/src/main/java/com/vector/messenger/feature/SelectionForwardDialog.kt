package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vector.core.Chat
import com.vector.messenger.design.*
import com.vector.messenger.telegram.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Same destination selection and forwarding API as Message Control, with a single ordered batch. */
@Composable
internal fun SelectionForwardDialog(chatId:Long,ids:List<Long>,chats:List<Chat>,client:TdlibExpressionClient,
    loadMore:()->Unit,onAccepted:()->Unit,onDismiss:()->Unit) {
    val account=remember {client.messageAccount}
    var allowed by remember {mutableStateOf(false)}
    var working by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf<String?>(null)}
    var query by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    LaunchedEffect(ids) {
        try {allowed=client.contextCanForward(account,chatId,ids);if(!allowed)error="This selection contains messages Telegram cannot forward. Nothing was sent."}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){error="Unable to check forwarding permissions. Reopen this action to retry."}
    }
    DefaultDialog("Forward ${ids.size} messages",{if(!working)onDismiss()}) {
        Column(Modifier.fillMaxWidth()) {
            if(allowed) {
                DefaultInput(query,{query=it},"Search conversations",Modifier.fillMaxWidth())
                val destinations=chats.filter {it.canSend && it.title.contains(query,true)}
                LazyColumn(Modifier.heightIn(max=260.dp).height(240.dp)) {
                    items(destinations,key={it.id}) {chat -> DefaultAction(chat.title,{
                        if(!working){working=true;error=null;scope.launch {
                            try {client.contextForwardSelection(account,chatId,ids,chat.id);onAccepted();onDismiss()}
                            catch(cancelled:CancellationException){throw cancelled}
                            catch(failure:Exception){error=(failure as? ExpressionFailure)?.message ?: "Forwarding was not confirmed. Check the destination before retrying."}
                            finally {working=false}
                        }}
                    },Modifier.fillMaxWidth(),icon=VectorIcons.Chat,enabled=!working,compact=true)}
                }
                DefaultAction("Load more conversations",loadMore,Modifier.fillMaxWidth(),enabled=!working,compact=true)
            } else if(error==null)Text("Checking the entire selection…",color=DefaultDesign.colors.secondary)
            if(working)Text("Forwarding…",color=DefaultDesign.colors.secondary)
            error?.let {Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
            DefaultAction("Cancel",onDismiss,Modifier.fillMaxWidth(),enabled=!working,compact=true)
        }
    }
}

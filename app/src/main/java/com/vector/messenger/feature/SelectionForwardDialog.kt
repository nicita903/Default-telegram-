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
import com.vector.core.SendResult
import com.vector.core.provider.description
import com.vector.messenger.design.*
import com.vector.messenger.telegram.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Same destination selection and forwarding API as Message Control, with a single ordered batch. */
@Composable
internal fun SelectionForwardDialog(chatId:Long,ids:List<Long>,chats:List<Chat>, session:Long,
    check:suspend (Long,List<Long>,Long)->Boolean, forward:suspend (Long,List<Long>,Long,Long)->SendResult,
    loadMore:()->Unit,onAccepted:()->Unit,onDismiss:()->Unit) {
    var allowed by remember {mutableStateOf(false)}
    var working by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf<String?>(null)}
    var query by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    LaunchedEffect(ids) {
        try {allowed=check(chatId,ids,session);if(!allowed)error="This selection contains messages Telegram cannot forward. Nothing was sent."}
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
                            try {val result=forward(chatId,ids,chat.id,session);if(result==SendResult.Sent){onAccepted();onDismiss()}else error=forwardingError(result)}
                            catch(cancelled:CancellationException){throw cancelled}
                            catch(_:Exception){error="Forwarding was not confirmed. Check the destination before retrying."}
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
internal fun forwardingError(result:SendResult):String = when(result) {
    SendResult.Uncertain -> "Forwarding was not fully confirmed. Check the destination before retrying; messages may already have been accepted."
    SendResult.Forbidden -> "Telegram does not permit forwarding this selection to that conversation."
    is SendResult.Rejected -> result.error.description()
    else -> "Forwarding was not accepted. The account, selection or permissions may have changed."
}

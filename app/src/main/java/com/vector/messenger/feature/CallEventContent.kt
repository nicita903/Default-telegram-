package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.vector.core.Message
import com.vector.messenger.design.*
import com.vector.messenger.calling.*

@Composable internal fun CallEventContent(message: Message, peer: Long?, timestamp: @Composable () -> Unit) {
    val call = message.callEvent ?: return
    val unsuccessful = call.outcome in listOf("Missed","Unanswered","Declined","Disconnected")
    val tint = if (!unsuccessful) DefaultDesign.colors.accent
        else if (DefaultDesign.colors.isWhite) MaterialTheme.colorScheme.error else Color(0xFFD28489)
    @Composable fun Body(click: (() -> Unit)?, enabled: Boolean, description: String) {
    Column(Modifier.widthIn(min=170.dp,max=260.dp).then(if(click!=null)Modifier.clickable(enabled=enabled,onClick=click).semantics {contentDescription=description} else Modifier),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            DesignIcon(if(call.video)VectorIcons.VideoCamera else CallIcons.Phone,null,Modifier.size(24.dp),tint=tint)
            Column(Modifier.weight(1f,fill=false)) {
                Text(if(call.video)"Video call" else "Voice call",color=DefaultDesign.colors.text,style=MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    DesignIcon(if(message.outgoing)VectorIcons.Forward else VectorIcons.Reply,if(message.outgoing)"Outgoing" else "Incoming",Modifier.size(13.dp),tint=tint)
                    Text(if(call.outcome.isNotBlank())call.outcome else if(message.outgoing)"Outgoing" else "Incoming",color=tint,style=MaterialTheme.typography.labelSmall)
                }
                if(call.seconds>0)Text("${call.seconds/60}:${(call.seconds%60).toString().padStart(2,'0')}",color=DefaultDesign.colors.secondary,style=MaterialTheme.typography.labelSmall)
            }
            // The existing voice action owns mic permission, active-call reuse and native setup.
            // Video callbacks are omitted because the current calling engine exposes voice only.
            if(click!=null)DesignIcon(CallIcons.Phone,null,Modifier.size(20.dp),tint=DefaultDesign.colors.secondary)
        }
        Box(Modifier.align(Alignment.End)) { timestamp() }
    }
    }
    if(peer!=null && !call.video && LocalVoiceCalls.current!=null)VoiceCallAction(peer) {click,enabled,description ->Body(click,enabled,description)}
    else Body(null,false,"")
}

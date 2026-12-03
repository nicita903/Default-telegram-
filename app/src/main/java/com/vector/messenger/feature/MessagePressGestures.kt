package com.vector.messenger.feature

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.runtime.*

private data class MessagePressEnd(val released:Boolean,val duration:Long=0)
private suspend fun AwaitPointerEventScope.watchMessagePress(id:PointerId,start:Offset,time:Long,slop:Float,claim:Boolean):MessagePressEnd {
    while(true) {
        val event=awaitPointerEvent(PointerEventPass.Initial)
        if(event.changes.size!=1)return MessagePressEnd(false)
        val change=event.changes.firstOrNull {it.id==id} ?: return MessagePressEnd(false)
        if((change.position-start).getDistance()>slop || change.isConsumed)return MessagePressEnd(false)
        if(claim)change.consume()
        if(!change.pressed)return MessagePressEnd(true,change.uptimeMillis-time)
    }
}

/** Ordinary holds dispatch on release so a longer hold can select without first opening Message Control. */
@Composable
internal fun Modifier.messagePressGestures(key:Any,enabled:Boolean,onControl:()->Unit,onSelect:()->Unit):Modifier {
    val control by rememberUpdatedState(onControl)
    val select by rememberUpdatedState(onSelect)
    val currentEnabled by rememberUpdatedState(enabled)
    return semantics {
        if(enabled) {
        onLongClick("Select message"){select();true}
        customActions=listOf(CustomAccessibilityAction("Message Control"){control();true})
        }
    }
        .pointerInput(key) {
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                if(!currentEnabled)return@awaitEachGesture
                val normal=viewConfiguration.longPressTimeoutMillis
                val first=withTimeoutOrNull(normal){watchMessagePress(down.id,down.position,down.uptimeMillis,viewConfiguration.touchSlop,false)}
                if(first!=null || !currentEnabled)return@awaitEachGesture
                val held=withTimeoutOrNull(normal){watchMessagePress(down.id,down.position,down.uptimeMillis,viewConfiguration.touchSlop,true)}
                if(!currentEnabled)return@awaitEachGesture
                if(held!=null) {if(held.released && held.duration>=normal)control();return@awaitEachGesture}
                select()
                // Keep this detector alive across the mode change until release. Removing it
                // here would let an inline media button receive the held finger's up event.
                do {val event=awaitPointerEvent(PointerEventPass.Initial);event.changes.forEach {it.consume()}} while(event.changes.any {it.pressed})
            }
        }
}

package com.vector.messenger.feature

import android.os.SystemClock
import android.os.Build
import android.view.HapticFeedbackConstants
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
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.CancellationException

private data class MessagePressEnd(val released:Boolean,val duration:Long=0)
private suspend fun AwaitPointerEventScope.watchMessagePress(id:PointerId,start:Offset,time:Long,slop:Float,normal:Long):MessagePressEnd {
    while(true) {
        val event=awaitPointerEvent(PointerEventPass.Initial)
        if(event.changes.size!=1)return MessagePressEnd(false)
        val change=event.changes.firstOrNull {it.id==id} ?: return MessagePressEnd(false)
        if((change.position-start).getDistance()>slop || change.isConsumed)return MessagePressEnd(false)
        // Claim only a qualifying release. Until selection activates, scrolling/reply/media
        // gestures still receive movement and can cancel the hold in the Final pass.
        if(!change.pressed && change.uptimeMillis-time>=normal)change.consume()
        if(!change.pressed)return MessagePressEnd(true,change.uptimeMillis-time)
        val final=awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull {it.id==id} ?: return MessagePressEnd(false)
        if(final.isConsumed && final.position!=final.previousPosition)return MessagePressEnd(false)
    }
}

/** Ordinary holds dispatch on release so a longer hold can select without first opening Message Control. */
@Composable
internal fun Modifier.messagePressGestures(key:Any,enabled:Boolean,pressure:MessagePressureHold,onControl:()->Unit,onSelect:()->Boolean):Modifier {
    val control by rememberUpdatedState(onControl)
    val select by rememberUpdatedState(onSelect)
    val currentEnabled by rememberUpdatedState(enabled)
    val view=LocalView.current
    val haptics by rememberUpdatedState(LocalAppearance.current.haptics)
    fun menuTick(){if(haptics)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)}
    fun selectionTick(){if(haptics)view.performHapticFeedback(if(Build.VERSION.SDK_INT>=30)HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)}
    return semantics {
        if(enabled) {
        onLongClick("Select message"){val accepted=select();if(accepted)selectionTick();accepted}
        customActions=listOf(CustomAccessibilityAction("Message Control"){menuTick();control();true})
        }
    }
        .pointerInput(key,view) {
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                if(!currentEnabled)return@awaitEachGesture
                // Default 450/900ms, with longer Android accessibility hold settings respected.
                val normal=if(viewConfiguration.longPressTimeoutMillis<=500L)450L else viewConfiguration.longPressTimeoutMillis
                val extended=normal*2
                var selected=false
                var menuAcknowledged=false
                fun acknowledgeMenu(){if(!menuAcknowledged){menuAcknowledged=true;pressure.menuReady();menuTick()}}
                pressure.begin(down.uptimeMillis,normal)
                try {
                    val remaining=(normal-(SystemClock.uptimeMillis()-down.uptimeMillis)).coerceAtLeast(1L)
                    val first=withTimeoutOrNull(remaining){watchMessagePress(down.id,down.position,down.uptimeMillis,viewConfiguration.touchSlop,normal)}
                    if(!currentEnabled)return@awaitEachGesture
                    if(first!=null) {
                        if(first.released && first.duration>=extended) {
                            acknowledgeMenu();selected=select();if(selected){pressure.settle();selectionTick()}
                        } else if(first.released && first.duration>=normal) {
                            acknowledgeMenu();pressure.reset();control()
                        }
                        return@awaitEachGesture
                    }
                    acknowledgeMenu()
                    val rest=(extended-(SystemClock.uptimeMillis()-down.uptimeMillis)).coerceAtLeast(1L)
                    val held=withTimeoutOrNull(rest){watchMessagePress(down.id,down.position,down.uptimeMillis,viewConfiguration.touchSlop,normal)}
                    if(!currentEnabled)return@awaitEachGesture
                    if(held!=null && (!held.released || held.duration<extended)) {
                        if(held.released && held.duration>=normal){pressure.reset();control()}
                        return@awaitEachGesture
                    }
                    selected=select()
                    if(selected){pressure.settle();selectionTick()} else pressure.reset()
                    // Remain in the hit path until release, even after the mode change.
                    if(held==null)do {val event=awaitPointerEvent(PointerEventPass.Initial);event.changes.forEach {it.consume()}} while(event.changes.any {it.pressed})
                } catch(cancelled:CancellationException){pressure.reset();throw cancelled}
                finally {if(!selected)pressure.reset()}
            }
        }
}

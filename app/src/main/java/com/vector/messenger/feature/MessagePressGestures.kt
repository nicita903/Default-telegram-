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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.CancellationException

private data class MessagePressEnd(val released:Boolean,val duration:Long=0)
private suspend fun AwaitPointerEventScope.watchMessagePress(id:PointerId,start:Offset,time:Long,slop:Float,normal:Long,
    positionInWindow:(Offset)->Offset):MessagePressEnd {
    var previous=start
    while(true) {
        val event=awaitPointerEvent(PointerEventPass.Initial)
        if(event.changes.size!=1)return MessagePressEnd(false)
        val change=event.changes.firstOrNull {it.id==id} ?: return MessagePressEnd(false)
        val position=positionInWindow(change.position)
        val moved=(position-previous).getDistance()>.5f
        if((position-start).getDistance()>slop || change.isConsumed && moved)return MessagePressEnd(false)
        // Claim only a qualifying release. Until selection activates, scrolling/reply/media
        // gestures still receive movement and can cancel the hold in the Final pass.
        if(!change.pressed && change.uptimeMillis-time>=normal)change.consume()
        if(!change.pressed)return MessagePressEnd(true,change.uptimeMillis-time)
        val final=awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull {it.id==id} ?: return MessagePressEnd(false)
        // A clickable child consuming DOWN is not a competing drag. Also don't mistake
        // layout/IME movement beneath a stationary finger for physical pointer movement.
        if(final.isConsumed && moved)return MessagePressEnd(false)
        previous=position
    }
}

/** Ordinary holds dispatch on release so a longer hold can select without first opening Message Control. */
@Composable
internal fun Modifier.messagePressGestures(key:Long,selection:MessageSelection,pressure:MessagePressureHold,
    positionInWindow:(Offset)->Offset,onControl:()->Unit,onSelect:()->Boolean,onHoldAt:((Offset)->Unit)?=null):Modifier {
    val control by rememberUpdatedState(onControl)
    val holdAt by rememberUpdatedState(onHoldAt)
    val select by rememberUpdatedState(onSelect)
    val windowPosition by rememberUpdatedState(positionInWindow)
    val view=LocalView.current
    val haptics by rememberUpdatedState(LocalAppearance.current.haptics)
    fun menuTick(){if(haptics)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)}
    fun selectionTick(){if(haptics)view.performHapticFeedback(if(Build.VERSION.SDK_INT>=30)HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)}
    val semantics=if(selection.active)Modifier.clearAndSetSemantics {
        role=Role.Checkbox;selected=selection.contains(key)
        onClick("Toggle message selection"){if(selection.toggle(key))menuTick();true}
        onLongClick("Select message"){if(selection.add(key))menuTick();true}
    } else Modifier.semantics {
        onLongClick("Select message"){
            if(selection.active){if(selection.add(key))menuTick();true}
            else {val accepted=select();if(accepted)selectionTick();accepted}
        }
        customActions=listOf(CustomAccessibilityAction("Message Control"){
            if(selection.active){if(selection.add(key))menuTick()} else {menuTick();control()};true
        })
    }
    return then(semantics)
        .pointerInput(key,view) {
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                val origin=windowPosition(down.position)
                if(selection.active) {
                    pressure.reset()
                    // Own the down/up pair before embedded media controls; leave movement
                    // unconsumed so LazyColumn can still take vertical scrolling.
                    down.consume()
                    val end=withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        watchMessagePress(down.id,origin,down.uptimeMillis,viewConfiguration.touchSlop,0L,windowPosition)
                    }
                    if(end!=null) {
                        if(end.released && selection.toggle(key))menuTick()
                    } else {
                        if(selection.add(key))menuTick() // Holding an already selected row never deselects it.
                        do {val event=awaitPointerEvent(PointerEventPass.Initial);event.changes.forEach {it.consume()}} while(event.changes.any {it.pressed})
                    }
                    return@awaitEachGesture
                }
                // Default 450/900ms, with longer Android accessibility hold settings respected.
                val normal=if(viewConfiguration.longPressTimeoutMillis<=500L)450L else viewConfiguration.longPressTimeoutMillis
                val extended=normal*2
                var selected=false
                var menuAcknowledged=false
                fun acknowledgeMenu(){if(!menuAcknowledged){menuAcknowledged=true;pressure.menuReady();menuTick()}}
                pressure.begin(down.uptimeMillis,normal)
                try {
                    val remaining=(normal-(SystemClock.uptimeMillis()-down.uptimeMillis)).coerceAtLeast(1L)
                    val first=withTimeoutOrNull(remaining){watchMessagePress(down.id,origin,down.uptimeMillis,viewConfiguration.touchSlop,normal,windowPosition)}
                    if(selection.active)return@awaitEachGesture
                    if(first!=null) {
                        if(first.released && first.duration>=extended) {
                            acknowledgeMenu();selected=select();if(selected){pressure.settle();selectionTick()}
                        } else if(first.released && first.duration>=normal) {
                            acknowledgeMenu();pressure.reset();holdAt?.invoke(origin) ?: control()
                        }
                        return@awaitEachGesture
                    }
                    acknowledgeMenu()
                    val rest=(extended-(SystemClock.uptimeMillis()-down.uptimeMillis)).coerceAtLeast(1L)
                    val held=withTimeoutOrNull(rest){watchMessagePress(down.id,origin,down.uptimeMillis,viewConfiguration.touchSlop,normal,windowPosition)}
                    if(selection.active)return@awaitEachGesture
                    if(held!=null && (!held.released || held.duration<extended)) {
                        if(held.released && held.duration>=normal){pressure.reset();holdAt?.invoke(origin) ?: control()}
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

package com.vector.messenger.feature

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.*
import com.vector.messenger.design.*

/** Each row observes its own flag; changing the count doesn't invalidate all message rows. */
@Stable
internal class MessageSelection {
    private val selected=linkedSetOf<Long>()
    private val flags=hashMapOf<Long,MutableState<Boolean>>()
    var active by mutableStateOf(false); private set
    var count by mutableIntStateOf(0); private set
    fun contains(id:Long)=flags.getOrPut(id){mutableStateOf(false)}.value
    fun ids()=selected.toList()
    fun add(id:Long):Boolean {
        if(id in selected || selected.size>=100)return false
        selected.add(id);flags.getOrPut(id){mutableStateOf(false)}.value=true;count=selected.size;active=true
        return true
    }
    fun toggle(id:Long):Boolean {if(id in selected){remove(setOf(id));return true};return add(id)}
    fun start(id:Long){clear();toggle(id)}
    fun remove(ids:Set<Long>){ids.forEach {if(selected.remove(it))flags[it]?.value=false};count=selected.size;active=selected.isNotEmpty()}
    fun retain(ids:Set<Long>){remove(selected.filterNot {it in ids}.toSet());flags.keys.retainAll(ids+selected)}
    fun clear(){remove(selected.toSet())}
}

@Composable
internal fun SelectionBottomHost(selecting:Boolean,toolbar:@Composable (Boolean)->Unit,
    composer:@Composable (Boolean,(Int)->Unit)->Unit) {
    val settings=LocalAppearance.current
    val transition=updateTransition(selecting,label="Conversation bottom mode")
    val composerAlpha=transition.animateFloat(transitionSpec={
        tween(VectorMotionSpec.duration(if(targetState)130 else 160,settings),delayMillis=VectorMotionSpec.duration(if(targetState)0 else 70,settings),easing=if(targetState)FastOutLinearInEasing else LinearOutSlowInEasing)
    },label="Composer visibility"){if(it)0f else 1f}
    val toolbarAlpha=transition.animateFloat(transitionSpec={
        tween(VectorMotionSpec.duration(if(targetState)170 else 130,settings),delayMillis=VectorMotionSpec.duration(if(targetState)80 else 0,settings),easing=if(targetState)LinearOutSlowInEasing else FastOutLinearInEasing)
    },label="Selection toolbar visibility"){if(it)1f else 0f}
    val toolbarReady by remember(selecting){derivedStateOf {selecting && toolbarAlpha.value>=.85f}}
    val composerReady=!selecting && !transition.currentState && !transition.isRunning
    var coreHeight by remember {mutableIntStateOf(0)}
    Layout(content={
        Box(Modifier.graphicsLayer {alpha=composerAlpha.value;translationY=48.dp.toPx()*VectorMotionSpec.strength(settings)*(1f-composerAlpha.value)}
            .then(if(composerReady)Modifier else Modifier.clearAndSetSemantics {})) {
            // This branch is never removed: editor, cursor, reply/attachment and recording owners survive.
            composer(composerReady){coreHeight=it}
            if(!composerReady)Box(Modifier.matchParentSize().clickable(indication=null,interactionSource=remember {androidx.compose.foundation.interaction.MutableInteractionSource()}) {})
        }
        if(transition.currentState || transition.targetState)Box(Modifier.graphicsLayer {alpha=toolbarAlpha.value;translationY=40.dp.toPx()*VectorMotionSpec.strength(settings)*(1f-toolbarAlpha.value)}){toolbar(toolbarReady)}
    },modifier=Modifier.fillMaxWidth().clipToBounds()) {measurables,constraints ->
        val editor=measurables[0].measure(constraints.copy(minHeight=0))
        val actions=measurables.getOrNull(1)?.measure(constraints.copy(minHeight=0))
        val height=if(transition.currentState || transition.targetState)maxOf(coreHeight+12.dp.roundToPx(),actions?.height ?: 0) else editor.height
        layout(constraints.maxWidth,constraints.constrainHeight(height)) {
            editor.placeRelative(0,height-editor.height)
            actions?.placeRelative(0,height-actions.height)
        }
    }
}

@Composable
internal fun SelectionToolbar(enabled:Boolean,forward:Boolean,onForward:()->Unit,onDelete:()->Unit) {
    val colors=DefaultDesign.colors
    CompositionLocalProvider(LocalFloatingContent provides true) {
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=6.dp).clip(RoundedCornerShape(24.dp))
        .background(if(LocalAppearance.current.amoledBlack)colors.panel else colors.panel.copy(alpha=.88f)),verticalAlignment=Alignment.CenterVertically) {
        if(forward)DefaultAction("Forward",onForward,Modifier.weight(1f),icon=VectorIcons.Forward,enabled=enabled,compact=false)
        DefaultAction("Delete",onDelete,Modifier.weight(1f),icon=Icons.Default.Delete,destructive=true,enabled=enabled,compact=false)
    }
    }
}

@Composable
internal fun MessageSelectionHighlight(id:Long,selection:MessageSelection) {
    val checked=selection.contains(id)
    val settings=LocalAppearance.current
    val alpha=animateFloatAsState(if(checked).15f else 0f,tween(VectorMotionSpec.duration(140,settings)),label="Message selection")
    Box(Modifier.fillMaxSize()
        .drawSelectionTint(DefaultDesign.colors.accent,alpha)
        .then(Modifier.semanticsSelection(checked))) {
        if(checked)DesignIcon(VectorIcons.Check,"Selected",Modifier.align(Alignment.TopEnd).padding(4.dp).size(14.dp),tint=DefaultDesign.colors.accent)
    }
}

private fun Modifier.drawSelectionTint(color:androidx.compose.ui.graphics.Color,alpha:State<Float>)=this.then(Modifier.drawBehind {drawRect(color.copy(alpha=alpha.value))})
private fun Modifier.semanticsSelection(value:Boolean)=this.semantics {this.selected=value}

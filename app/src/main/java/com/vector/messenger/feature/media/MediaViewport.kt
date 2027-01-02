package com.vector.messenger.feature.media

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.vector.core.media.*
import com.vector.messenger.feature.*
import com.vector.messenger.design.*
import kotlinx.coroutines.*

@Stable internal class MediaViewportState {
    var zoom by mutableFloatStateOf(1f);var pan by mutableStateOf(Offset.Zero);var viewport by mutableStateOf(IntSize.Zero)
}
internal data class MediaViewport(val state: MediaViewportState,val gestures: Modifier) {
    val transform get() = Modifier.graphicsLayer {
        // Fitted media never acquires navigation drag translation, rotation or residual scale.
        scaleX=if(state.zoom<=1.001f)1f else state.zoom;scaleY=scaleX
        translationX=if(state.zoom<=1.001f)0f else state.pan.x;translationY=if(state.zoom<=1.001f)0f else state.pan.y
    }
}
@Composable internal fun rememberMediaViewport(key: Any,width: Int,height: Int,onTap:()->Unit,onClose:()->Unit,onNavigate:(Int)->Unit): MediaViewport {
    val page = LocalGalleryDrag.current
    val state=remember(key){MediaViewportState()};val scope=rememberCoroutineScope();val a=LocalAppearance.current
    val tap by rememberUpdatedState(onTap);val close by rememberUpdatedState(onClose);val navigate by rememberUpdatedState(onNavigate)
    val dimensions by rememberUpdatedState((width.coerceAtLeast(1)).toFloat() to (height.coerceAtLeast(1)).toFloat())
    val settings by rememberUpdatedState(a)
    val config=LocalViewConfiguration.current;val density=LocalDensity.current.density
    var zoomJob by remember(key){mutableStateOf<Job?>(null)};var tapJob by remember(key){mutableStateOf<Job?>(null)}
    fun bounded(p: Offset,z: Float):Offset {val v=state.viewport;val b=boundedMediaPan(dimensions.first,dimensions.second,v.width.toFloat(),v.height.toFloat(),z,p.x,p.y);return Offset(b.x,b.y)}
    LaunchedEffect(key,width,height,state.viewport) {state.pan=bounded(state.pan,state.zoom);if(state.zoom<=1.001f){state.zoom=1f;state.pan=Offset.Zero}}
    DisposableEffect(key){onDispose {zoomJob?.cancel();tapJob?.cancel()}}
    val gestures=Modifier.onSizeChanged {state.viewport=it}.pointerInput(key) {
        var firstTap=0L;var firstPosition=Offset.Zero
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            zoomJob?.cancel()
            val possibleDouble=firstTap>0 && down.uptimeMillis-firstTap<=config.doubleTapTimeoutMillis && (down.position-firstPosition).getDistance()<40*density
            if(possibleDouble)tapJob?.cancel()
            var moved=false;var multi=false;var cancelled=false;var delta=Offset.Zero
            try {
                while(true){
                    val event=awaitPointerEvent(PointerEventPass.Initial)
                    if(event.changes.count {it.pressed}>1){multi=true;tapJob?.cancel();firstTap=0}
                    val c=event.changes.firstOrNull {it.id==down.id}
                    if(event.changes.none {it.pressed}){
                        if(!moved && !multi && !cancelled && c!=null){
                            c.consume()
                            if(possibleDouble){
                                firstTap=0;tapJob?.cancel()
                                val v=state.viewport;val natural=dimensions
                                val fit=minOf(v.width/natural.first,v.height/natural.second).coerceAtLeast(.001f)
                                val maximum=maxOf(4f,1f/fit).coerceAtMost(64f)
                                val start=state.zoom;val startPan=state.pan;val target=if(start>1.001f)1f else minOf(3f,maximum)
                                val center=Offset(v.width/2f,v.height/2f)
                                val endPan=if(target==1f)Offset.Zero else bounded((center-down.position)*(target-1f),target)
                                zoomJob=scope.launch {
                                    animate(0f,1f,animationSpec=tween(VectorMotionSpec.duration(200,settings),easing=FastOutSlowInEasing)){f,_ ->
                                        state.zoom=start+(target-start)*f;state.pan=bounded(startPan+(endPan-startPan)*f,state.zoom)
                                    }
                                    if(target==1f){state.zoom=1f;state.pan=Offset.Zero}
                                }
                            }else{firstTap=c.uptimeMillis;firstPosition=down.position;tapJob=scope.launch {delay(config.doubleTapTimeoutMillis);tap();firstTap=0}}
                        }else when(viewerRelease(delta.x,delta.y,state.zoom,multi,cancelled,density)){
                            ViewerAction.Next->navigate(1);ViewerAction.Previous->navigate(-1);ViewerAction.Dismiss->close();else->Unit
                        }
                        break
                    }
                    if(c==null && !multi){cancelled=true;break}
                    if(multi || state.zoom>1.001f){
                        page?.move(0f)
                        tapJob?.cancel();firstTap=0
                        val v=state.viewport;val fit=minOf(v.width/dimensions.first,v.height/dimensions.second).coerceAtLeast(.001f)
                        if(c!=null)delta=c.position-down.position
                        if(!multi && !moved && delta.getDistance()<=config.touchSlop)continue
                        val next=(state.zoom*event.calculateZoom()).coerceIn(1f,maxOf(4f,1f/fit).coerceAtMost(64f))
                        val center=Offset(v.width/2f,v.height/2f)
                        val centroid=event.calculateCentroid(useCurrent=false).takeIf {it.x.isFinite() && it.y.isFinite()} ?: center
                        state.pan=if(next<=1.001f)Offset.Zero else bounded((state.pan-(centroid-center))*(next/state.zoom)+(centroid-center)+event.calculatePan(),next)
                        state.zoom=if(next<=1.001f)1f else next;moved=true;event.changes.forEach {it.consume()}
                    }else if(c!=null){
                        delta += c.position - c.previousPosition
                        if(delta.getDistance()>config.touchSlop){moved=true;tapJob?.cancel();firstTap=0;c.consume()}
                        if (moved && kotlin.math.abs(delta.x) > kotlin.math.abs(delta.y)) page?.move(delta.x)
                        else page?.move(0f)
                    }
                }
            }finally{page?.release();if(state.zoom<=1.001f){state.zoom=1f;state.pan=Offset.Zero}}
        }
    }
    return MediaViewport(state,gestures)
}

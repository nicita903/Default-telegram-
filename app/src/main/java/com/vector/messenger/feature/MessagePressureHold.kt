package com.vector.messenger.feature

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.VectorMotionSpec
import kotlin.math.PI
import kotlin.math.sin

/** One finite clock per active press. Frame state is read only by drawing/layer blocks. */
@Stable
internal class MessagePressureHold {
    var running by mutableStateOf(false); private set
    private var clock by mutableLongStateOf(0L)
    private var start=0L
    private var normal=450L
    private var readyAt=-1L
    private var settling=false
    private var release=0L
    private var releaseScale=1f
    private var releaseTint=0f
    var motion=1f
    private fun smooth(value:Float):Float {val t=value.coerceIn(0f,1f);return 1f-(1f-t)*(1f-t)*(1f-t)}
    private val elapsed get()=(clock-start).coerceAtLeast(0L)
    private val progress get()=((elapsed-normal).toFloat()/normal).coerceIn(0f,1f)
    private val settleProgress get()=smooth((clock-release)/120f)
    val scale:Float get() {
        if(!running)return 1f
        if(settling)return releaseScale+(1f-releaseScale)*settleProgress
        val base=if(elapsed<normal)1f-.015f*smooth(elapsed/120f) else .985f-.010f*smooth(progress)
        val pulseTime=clock-readyAt
        val pulse=if(readyAt>=0L && pulseTime in 0..90) .006f*sin(PI*pulseTime/90.0).toFloat() else 0f
        return 1f-((1f-base)+pulse)*motion
    }
    val x:Float get()=if(!running || settling || elapsed<normal || motion==0f)0f else
        sin((elapsed-normal)*.001*2*PI*12).toFloat()*(.10f+.50f*progress*progress)*motion
    val y:Float get()=if(!running || settling || elapsed<normal || motion==0f)0f else
        sin((elapsed-normal)*.001*2*PI*9).toFloat()*.20f*progress*progress*motion
    val tint:Float get()=if(!running)0f else if(settling)releaseTint*(1f-settleProgress) else .055f*smooth(progress)
    val darken:Float get()=if(!running)0f else if(settling).025f*(1f-settleProgress) else .025f*smooth(elapsed/120f)
    fun begin(time:Long,normalMs:Long){start=time;normal=normalMs;readyAt=-1L;settling=false;clock=SystemClock.uptimeMillis();running=true}
    fun menuReady(){if(running && !settling && readyAt<0L){clock=SystemClock.uptimeMillis();readyAt=clock}}
    fun settle(){
        if(!running)return
        clock=SystemClock.uptimeMillis();releaseScale=scale;releaseTint=tint;release=clock;settling=true
    }
    fun reset(){running=false;settling=false;readyAt=-1L;clock=0L}
    fun frame(time:Long){if(running){clock=time;if(settling && time-release>=120L)reset()}}
}

@Composable
internal fun rememberMessagePressure(id:Long):MessagePressureHold {
    val pressure=remember(id){MessagePressureHold()}
    val strength=VectorMotionSpec.strength(LocalAppearance.current)
    SideEffect {pressure.motion=strength}
    if(pressure.running)LaunchedEffect(pressure) {while(pressure.running)withFrameNanos {pressure.frame(SystemClock.uptimeMillis())}}
    DisposableEffect(pressure){onDispose {pressure.reset()}}
    return pressure
}

@Composable
internal fun Modifier.messagePressureVisual(pressure:MessagePressureHold,shape:Shape):Modifier {
    if(!pressure.running)return this
    val unit=LocalDensity.current.density
    val accent=DefaultDesign.colors.accent
    return graphicsLayer {
        scaleX=pressure.scale;scaleY=scaleX;translationX=pressure.x*unit;translationY=pressure.y*unit
    }.drawWithCache {
        val outline=shape.createOutline(size,layoutDirection,this)
        onDrawWithContent {
            drawContent()
            if(pressure.darken>0f)drawOutline(outline,Color.Black.copy(alpha=pressure.darken))
            if(pressure.tint>0f)drawOutline(outline,accent.copy(alpha=pressure.tint))
        }
    }
}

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

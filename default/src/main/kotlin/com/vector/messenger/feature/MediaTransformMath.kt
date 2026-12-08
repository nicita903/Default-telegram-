package com.vector.messenger.feature

data class MediaPan(val x: Float, val y: Float)
fun boundedMediaPan(width: Float,height: Float,viewportWidth: Float,viewportHeight: Float,zoom: Float,x: Float,y: Float): MediaPan {
    if(zoom<=1.001f || viewportWidth<=0 || viewportHeight<=0)return MediaPan(0f,0f)
    val fit=minOf(viewportWidth/width.coerceAtLeast(1f),viewportHeight/height.coerceAtLeast(1f))
    val maxX=((width*fit*zoom-viewportWidth)/2).coerceAtLeast(0f)
    val maxY=((height*fit*zoom-viewportHeight)/2).coerceAtLeast(0f)
    return MediaPan(x.coerceIn(-maxX,maxX),y.coerceIn(-maxY,maxY))
}

package com.vector.messenger.feature.video

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.MaterialSymbols
import androidx.compose.material3.Icon

@Composable
internal fun VideoNotePlayGlyph(paused: Boolean = true) {
    Icon(
        if (paused) MaterialSymbols.PlayArrow else MaterialSymbols.Pause,
        contentDescription = null,
        modifier = Modifier.size(42.dp).background(Color.Black.copy(alpha = .34f), CircleShape).padding(13.dp),
        tint = if (paused) Color.White.copy(alpha = .94f) else Color.White,
    )
}

@Composable
internal fun VideoNoteDuration(seconds: Int, modifier: Modifier = Modifier) {
    Row(modifier.background(Color.Black.copy(alpha = .7f), CircleShape).padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(MaterialSymbols.Videocam, null, Modifier.size(12.dp), tint = Color.White)
        Text(videoNoteTime(seconds * 1000L), color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}
internal fun videoNoteTime(millis: Long) = "%d:%02d".format(java.util.Locale.ROOT, millis.coerceAtLeast(0) / 60000, millis.coerceAtLeast(0) / 1000 % 60)

internal object VideoNoteIcons {
    val Muted get() = MaterialSymbols.VolumeOff
    val Audible get() = MaterialSymbols.VolumeUp
}

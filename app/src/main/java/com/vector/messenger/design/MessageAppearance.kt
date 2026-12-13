package com.vector.messenger.design

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.messageOpacity
import com.vector.messenger.feature.messageSize

object MessageBubbleMetrics {
    val conversationMargin = 6.dp
    val mediaMaxWidth = 360.dp
    val maxWidth = 310.dp
    val horizontalPadding = 12.dp
    val verticalPadding = 8.dp
}

@Composable fun messageBackground(outgoing: Boolean): Color {
    val a = LocalAppearance.current
    val c = DefaultDesign.colors
    val background = if (outgoing) a.outgoingBubble?.let { Color(it) } ?: c.outgoing
        else a.incomingBubble?.let { Color(it) } ?: if (c.isWhite) c.incoming else c.panel
    return background.copy(alpha = a.messageOpacity(outgoing)?.div(100f) ?: if (outgoing || c.isWhite && a.incomingBubble == null) 1f else .78f)
}
@Composable fun messageForeground(outgoing: Boolean): Color {
    val a = LocalAppearance.current
    return accentForSurface((if (outgoing) a.outgoingText else a.incomingText)?.let { Color(it) } ?: DefaultDesign.colors.text, messageBackground(outgoing).copy(alpha = 1f))
}
@Composable fun messageTypography(outgoing: Boolean? = null): TextStyle {
    val a = LocalAppearance.current
    val base = MaterialTheme.typography.bodyLarge
    val size = (if (outgoing == null) a.messageSp else a.messageSize(outgoing))?.sp
        ?: base.fontSize * when (a.messageTextSize) { 0 -> .9f; 2 -> 1.125f; else -> 1f }
    return base.copy(fontSize = size, lineHeight = size * (23f / 16f))
}

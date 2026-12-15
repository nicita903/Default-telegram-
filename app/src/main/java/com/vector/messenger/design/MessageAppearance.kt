package com.vector.messenger.design

import com.vector.messenger.feature.AppearanceSettings
import androidx.compose.ui.text.font.FontWeight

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
internal class MessageStyles(val input: TextStyle, val incoming: TextStyle, val outgoing: TextStyle)

internal fun messageStyles(a: AppearanceSettings): MessageStyles {
    val face = a.messageFont
    val fallback = when (a.messageTextSize) { 0 -> 14.4f; 2 -> 18f; else -> 16f }
    fun style(sp: Int?): TextStyle {
        val size = (sp?.toFloat() ?: fallback) * face.opticalScale
        return TextStyle(fontFamily = face.family, fontSize = size.sp, fontWeight = FontWeight(a.messageWeight),
            lineHeight = (size * face.leading * a.lineSpacing / 100f).sp)
    }
    return MessageStyles(style(a.messageSp), style(a.messageSize(false)), style(a.messageSize(true)))
}

internal val LocalMessageStyles = androidx.compose.runtime.compositionLocalOf { messageStyles(AppearanceSettings()) }

@Composable fun messageTypography(outgoing: Boolean? = null): TextStyle {
    val styles = LocalMessageStyles.current
    return when (outgoing) { true -> styles.outgoing; false -> styles.incoming; null -> styles.input }
}

package com.vector.messenger.signal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.vector.core.Delivery
import com.vector.core.Message
import com.vector.messenger.design.*
import com.vector.messenger.feature.*

@Preview(name = "Dark", widthDp = 760, heightDp = 590)
@Composable
internal fun DarkConversationComparison() = Comparison(AppTheme.Dark)

@Preview(name = "White", widthDp = 760, heightDp = 590)
@Composable
internal fun WhiteConversationComparison() = Comparison(AppTheme.White)

@Composable
private fun Comparison(theme: AppTheme) {
    CompositionLocalProvider(LocalAppearance provides AppearanceSettings(theme = theme)) {
        DefaultTheme {
            Row(Modifier.fillMaxSize()) {
                for (signal in listOf(false, true)) Box(Modifier.weight(1f)) {
                    ComparisonPane(signal)
                }
            }
        }
    }
}

// Local preview data only. Neither account nor provider is initialized.
@Composable
private fun ComparisonPane(signal: Boolean) {
    val status = remember { MessageStatusTransitions(if (signal) "Sent to Signal" else "Sent to Telegram") }
    val messages = listOf(
        Message(4, 0, "See you there!", "10:04", Delivery.Received),
        Message(3, 0, "I'll bring the drawings.", "10:03", Delivery.Read),
        Message(2, 0, "Yes, at the café.", "10:02", Delivery.Read),
        Message(1, 0, "Still meeting at twelve?", "10:01", Delivery.Received)
    )
    Scaffold(topBar = {
        DefaultHeader("Alex", if (signal) "Signal" else "Telegram", avatarName = "Alex", compactConversation = true,
            conversationAvatar = if (signal) ({ ChatAvatar("Alex", 34.dp) }) else null,
            leading = { DefaultIconControl(MaterialSymbols.ArrowBack, "Back", {}, quiet = true) },
            trailing = { DefaultIconControl(MaterialSymbols.MoreVert, "Options", {}, quiet = true) })
    }) { padding ->
        CompositionLocalProvider(LocalConversationHeaderInset provides padding.calculateTopPadding()) {
            Box(Modifier.fillMaxSize().consumeWindowInsets(padding)) {
                var height by remember { mutableIntStateOf(0) }
                ConversationTimeline(rememberLazyListState(), null, { height }, { height }, { 1f }) {
                    items(messages.size) { i ->
                        val msg = messages[i]
                        val previous = messages.getOrNull(i + 1)
                        val position = MessageGrouping.position(previous, msg, messages.getOrNull(i - 1))
                        ConversationMessageRow(msg, previous, position == MessageGroupPosition.LAST, if (i == 0) 1 else 0, Modifier) {
                            MessageBubble(msg, null, position, {}, {}, {}, {}, {}, {}, null, null, {}, true, status, 0)
                        }
                    }
                }
                ConversationComposerDock({ height = it }, { 1f }) {
                    AdaptiveMessageInput(0, null, TextFieldValue("On my way"), {}, true, true, false, false, false,
                        null, "", {}, null, {}, null, {}, {}, textOnly = signal, allowFiles = true)
                }
            }
        }
    }
}

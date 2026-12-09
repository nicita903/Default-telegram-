package com.vector.messenger.feature.media

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.net.toUri
import com.vector.core.media.MediaItem
import com.vector.messenger.design.*

@Composable
internal fun DocumentInstallDialog(item: MediaItem, viewModel: MediaViewModel, dismiss: () -> Unit,
    canExport: () -> Boolean = { item.exportAllowed }) {
    val context = LocalContext.current
    val allowed = context.packageManager.canRequestPackageInstalls()
    DefaultDialog("Install APK?", dismiss) {
        Text(item.media.name, maxLines = 2, overflow = TextOverflow.Ellipsis, color = DefaultDesign.colors.text)
        Text(if (allowed) "Only install apps from sources you trust. Android will ask you to confirm the installation."
            else "Android requires permission to install apps from Default. Only enable it for apps you trust, then return and tap Install again.",
            color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodyMedium)
        DefaultAction(if (allowed) "Open Android installer" else "Open Android settings", {
            dismiss()
            if (canExport()) {
                if (allowed) viewModel.external(context, item, share = false, install = true)
                else try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                } catch (_: ActivityNotFoundException) {
                    android.widget.Toast.makeText(context, "Android installation settings are unavailable.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        })
        DefaultAction("Cancel", dismiss)
    }
}

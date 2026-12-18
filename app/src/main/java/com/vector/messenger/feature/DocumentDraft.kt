package com.vector.messenger.feature

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vector.core.Attachment
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.DocumentBadge
import com.vector.messenger.feature.media.DocumentFormat
import com.vector.messenger.feature.media.fileSize

internal data class DocumentDraft(val uri: String, val name: String, val mime: String, val size: Long) {
    fun attachment() = Attachment(name, uri, mime)
    val format get() = DocumentFormat.of(name, mime)
}

internal val DocumentDraftsSaver = listSaver<List<DocumentDraft>, Any>(
    save = { drafts -> drafts.flatMap { listOf(it.uri, it.name, it.mime, it.size) } },
    restore = { values -> values.chunked(4).map { DocumentDraft(it[0] as String, it[1] as String, it[2] as String, it[3] as Long) } },
)

internal fun ContentResolver.readDocumentDraft(uri: Uri): DocumentDraft = readDocumentDraft(uri, true)

internal fun ContentResolver.readDocumentDraft(uri: Uri, persist: Boolean): DocumentDraft {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val metadata = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (!it.moveToFirst()) null else {
            val nameColumn = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeColumn = it.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameColumn >= 0) it.getString(nameColumn) else null
            val size = if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn) else 0
            name to size
        }
    }
    val mime = getType(uri) ?: "application/octet-stream"
    if (persist) try { takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: SecurityException) { }
    return DocumentDraft(uri.toString(), metadata?.first?.takeIf(String::isNotBlank) ?: "Document",
        mime, metadata?.second ?: 0L)
}

@Composable
internal fun DocumentDrafts(documents: List<DocumentDraft>, enabled: Boolean, remove: (DocumentDraft) -> Unit) {
    val colors = DefaultDesign.colors
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 146.dp).padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items(documents, key = { it.uri }, contentType = { "document" }) { document ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DocumentBadge(remember(document) { document.format }, small = true)
                Column(Modifier.weight(1f)) {
                    Text(document.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = colors.text, style = MaterialTheme.typography.bodyMedium)
                    Text(fileSize(document.size), color = colors.secondary, style = MaterialTheme.typography.labelSmall)
                }
                DefaultIconControl(MaterialSymbols.Close, "Remove ${document.name}", { remove(document) },
                    enabled = enabled, quiet = true)
            }
        }
    }
}

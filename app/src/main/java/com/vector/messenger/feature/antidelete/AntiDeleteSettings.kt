package com.vector.messenger.feature.antidelete

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.*
import com.vector.messenger.feature.*
import kotlinx.coroutines.*
import java.nio.ByteBuffer

@Composable
internal fun AntiDeleteSettings(store: AntiDeleteStore) {
    val state by store.state.collectAsStateWithLifecycle()
    var confirmEnable by remember { mutableStateOf(false) }
    var confirmDisable by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(store) { store.refresh() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=8.dp)) {
        SettingsHeading("Local message retention")
        Text("Only incoming messages received while enabled and available to Default can be retained. Telegram still deletes the originals. The deleting actor may be unknown.",color=DefaultDesign.colors.secondary,style=MaterialTheme.typography.bodySmall)
        if (!state.authenticated) Text("Sign in to configure Anti-Delete for this account.",color=DefaultDesign.colors.secondary)
        else if (!state.ready) {
            Text(if(state.error==null)"Loading secure local archive…" else "Secure archive could not be opened.",color=DefaultDesign.colors.secondary)
            if(state.error!=null)DefaultAction("Retry opening archive",store::refresh)
        }
        else {
            PreferenceToggle("Enable Anti-Delete",state.options.enabled) { if(it) confirmEnable=true else confirmDisable=true }
            PreferenceToggle("Highlight deleted messages",state.options.highlight) { store.configure { p -> p.copy(highlight=it) } }
            val periods=listOf(1,7,30,90)
            SettingsValueSlider("Automatically clear after","${state.options.days} days",periods.indexOf(state.options.days).coerceAtLeast(0),periods.size) { i -> store.configure { it.copy(days=periods[i]) } }
            val sizes=listOf(10,20,50,100)
            SettingsValueSlider("Archive storage limit","${state.options.limitMb} MB",sizes.indexOf(state.options.limitMb).coerceAtLeast(0),sizes.size) { i -> store.configure { it.copy(limitMb=sizes[i]) } }
            PreferenceToggle("Keep small downloaded photos",state.options.photos) { store.configure { p -> p.copy(photos=it) } }
            Text("Available photo sizes up to 2 MB are copied only if already downloaded. Videos, GIFs, stickers and other files retain text/captions and metadata only; missing media is labeled unavailable. The oldest snapshots are evicted at the limit.",color=DefaultDesign.colors.secondary,style=MaterialTheme.typography.bodySmall)
            SettingsHeading("Preserved data")
            Text("${state.copies} deleted copies · ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current,state.bytes)}",color=DefaultDesign.colors.secondary,style=MaterialTheme.typography.bodySmall)
            CompactSettingsRow("Clear preserved messages",icon=Icons.Default.Delete) { confirmClear=true }
            Text("Disabling stops capture and clears this account's snapshots and preserved copies. Expired content is hidden immediately on loading; background cleanup may be delayed by Android. Protected, expiring, view-once and Secret Chat content is excluded.",color=DefaultDesign.colors.secondary,style=MaterialTheme.typography.bodySmall)
        }
        state.error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    }
    if(confirmEnable) DefaultDialog("Enable local retention?",{confirmEnable=false}) {
        Text("Default will keep encrypted local copies of eligible incoming messages, even after remote deletion. This changes normal deletion expectations. Nothing is recovered retroactively or uploaded elsewhere.",color=DefaultDesign.colors.secondary)
        DefaultAction("Enable Anti-Delete",{confirmEnable=false;store.configure { it.copy(enabled=true) }})
        DefaultAction("Cancel",{confirmEnable=false})
    }
    if(confirmDisable) DefaultDialog("Disable and clear Anti-Delete?",{confirmDisable=false}) {
        Text("This permanently removes this account's local snapshots and preserved media. Telegram messages are unaffected.",color=DefaultDesign.colors.secondary)
        DefaultAction("Disable and clear",{confirmDisable=false;store.configure {it.copy(enabled=false)}})
        DefaultAction("Cancel",{confirmDisable=false})
    }
    if(confirmClear) DefaultDialog("Clear Anti-Delete data?",{confirmClear=false}) {
        Text("Permanently remove this account's captured snapshots and preserved photos from Default's local archive. Telegram messages and TDLib session data are unaffected.",color=DefaultDesign.colors.secondary)
        DefaultAction("Clear local archive",{confirmClear=false;store.clear()})
        DefaultAction("Cancel",{confirmClear=false})
    }
}

@Composable
internal fun PreservedPhotoViewer(store: AntiDeleteStore, chat: Long, message: Long, dismiss: () -> Unit) {
    val image by produceState<android.graphics.Bitmap?>(null,store,chat,message) {
        value=withContext(Dispatchers.IO) {
            val bytes=try { store.photo(chat,message) } catch(cancelled:CancellationException){throw cancelled} catch(_:Exception){null} ?: return@withContext null
            try { ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder,info,_ ->
                val scale=minOf(1.0,1024.0/maxOf(info.size.width,info.size.height))
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1))
            } } catch(cancelled:CancellationException){throw cancelled} catch(_:Exception){null} catch(_:OutOfMemoryError){null} finally {bytes.fill(0)}
        }
    }
    DefaultFloatingOverlay(dismiss) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text("Deleted remotely · local photo",color=DefaultDesign.colors.text,style=MaterialTheme.typography.titleMedium)
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                image?.let { Image(it.asImageBitmap(),"Preserved local photo",Modifier.fillMaxSize(),contentScale=ContentScale.Fit) }
                    ?: Text("Preserved photo is loading or unavailable.",color=DefaultDesign.colors.secondary)
            }
            DefaultAction("Close",dismiss)
        }
    }
}

package com.vector.messenger.feature.media

import android.content.*
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.*
import com.vector.core.media.*
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

val LocalMediaViewModel = staticCompositionLocalOf<MediaViewModel?> { null }
data class MediaPresentation(val session: Long = 0, val file: MediaFile? = null, val thumbnail: MediaFile? = null)
internal data class DocumentTransfer(val phase: DownloadPhase, val bytes: Long, val percent: Int,
    val uploaded: Int, val uploading: Boolean, val canDownload: Boolean)

internal fun documentTransfer(file: MediaFile, phase: DownloadPhase? = null) = DocumentTransfer(
    phase ?: when {
        file.complete -> DownloadPhase.Complete
        file.active -> DownloadPhase.Downloading
        else -> DownloadPhase.Available
    }, file.size, (file.progress * 100).toInt(),
    if (file.size > 0) (file.uploaded.toDouble() / file.size * 100).toInt().coerceIn(0, 100) else 0,
    file.uploading, file.canDownload)

@HiltViewModel
class MediaViewModel internal constructor(private val repository: MediaRepository,
    private val automaticAllowed: suspend (MediaItem) -> Boolean = { false }, val sharing: com.vector.messenger.telegram.MediaSharing? = null,
    private val telegram: com.vector.messenger.telegram.TdlibClientManager? = null) : ViewModel() {
    @Inject constructor(repository: MediaRepository, telegramSettings: com.vector.messenger.feature.TelegramSettingsRepository,
        @dagger.hilt.android.qualifiers.ApplicationContext appContext: Context, sharing: com.vector.messenger.telegram.MediaSharing,
        telegram: com.vector.messenger.telegram.TdlibClientManager) : this(repository, { telegramSettings.allowAutomatic(it, appContext) }, sharing, telegram)
    val state = repository.state
    private val errorState = MutableStateFlow<String?>(null)
    val error = errorState.asStateFlow()
    private val savedState = MutableStateFlow<Set<Int>>(emptySet())
    val saved = savedState.asStateFlow()
    private val savingState = MutableStateFlow<Set<Int>>(emptySet())
    val saving = savingState.asStateFlow()
    init {
        viewModelScope.launch { state.map { it.session }.distinctUntilChanged().collect {
            TelegramContentProvider.clear(); MediaImages.clear(); errorState.value = null; savedState.value = emptySet(); savingState.value = emptySet()
        } }
    }
    fun loadMore() = repository.loadMore()
    fun observe(item: MediaItem): Flow<MediaPresentation> = flow {
        val release = repository.retainFiles(listOfNotNull(item.media.file.id, item.media.thumbnail?.id))
        try { emitAll(state.map {
            MediaPresentation(it.session, it.files[item.media.file.id], item.media.thumbnail?.let { thumbnail -> it.files[thumbnail.id] })
        }.distinctUntilChanged()) } finally { release() }
    }
    fun download(item: MediaItem) { errorState.value = null; repository.request(item) }
    internal suspend fun reportOpened(item: MediaItem) {
        if (state.value.authenticated) telegram?.reportContentOpened(item.chatId, item.messageId)
    }
    internal fun observeDocument(item: MediaItem): Flow<DocumentTransfer> = flow {
        val id = item.media.file.id
        val release = repository.retainFiles(listOf(id))
        try {
            emitAll(state.map { snapshot ->
                val entry = snapshot.downloads.firstOrNull { it.file.id == id }
                documentTransfer(snapshot.files[id] ?: entry?.file ?: item.media.file, entry?.phase)
            }.distinctUntilChanged())
        } finally { release() }
    }
    internal fun clearError() { errorState.value = null }
    fun preview(item: MediaItem) = repository.request(item, managed = false, priority = 1)
    suspend fun automatic(item: MediaItem) {
        if (item.media.kind == MediaKind.Document) return
        if (repository.state.value.downloads.any { it.item.media.file.id == item.media.file.id && it.phase in listOf(DownloadPhase.Paused, DownloadPhase.Failed) }) return
        val session = repository.state.value.session
        if (automaticAllowed(item) && repository.state.value.session == session) repository.request(item, managed = false, priority = 1)
    }
    fun pause(id: Int) = repository.pause(id)
    fun remove(id: Int) = repository.remove(id)
    private val savingMessages = mutableSetOf<Triple<Long, Long, Long>>()
    internal fun saveToSelf(context: Context, item: MediaItem) {
        val app = context.applicationContext
        val service = sharing ?: return
        val account = service.session()
        val key = Triple(state.value.session, item.chatId, item.messageId)
        if (!savingMessages.add(key)) return
        errorState.value = null
        viewModelScope.launch {
            try {
                check(service.canForward(account, item))
                service.forward(account, item, service.saved(account))
                if (state.value.session == key.first) android.widget.Toast.makeText(app, "Sent to Saved Messages", android.widget.Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (state.value.session == key.first) errorState.value = "Save unconfirmed. Check Saved Messages before retrying."
            } finally { savingMessages.remove(key) }
        }
    }
    fun saveGallery(context: Context, item: MediaItem) {
        val id = item.media.file.id
        if (id in savingState.value || id in savedState.value || item.media.kind !in listOf(MediaKind.Photo, MediaKind.Video)) return
        val session = state.value.session
        savingState.value += id; errorState.value = null
        viewModelScope.launch {
            try {
                val file = repository.exportFile(item) ?: error("Export unavailable")
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    check(state.value.session == session && state.value.authenticated)
                    val resolver = context.contentResolver
                    val video = item.media.kind == MediaKind.Video
                    val values = ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, item.media.name.substringAfterLast('/').ifBlank { if (video) "Default_video.mp4" else "Default_photo.jpg" })
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, item.media.mime)
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/Default" else "Pictures/Default")
                        put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val collection = if (video) android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI else android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val uri = resolver.insert(collection, values) ?: error("Gallery unavailable")
                    try {
                        resolver.openOutputStream(uri)?.use { out -> java.io.File(requireNotNull(file.path)).inputStream().use { it.copyTo(out) } } ?: error("Cannot write gallery")
                        check(state.value.session == session && state.value.authenticated)
                        values.clear(); values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0); resolver.update(uri, values, null, null)
                    } catch (failure: Throwable) { resolver.delete(uri, null, null); throw failure }
                }
                if (state.value.session == session) savedState.value += id
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (state.value.session == session) errorState.value = "Unable to save. Check the download and this message's export permissions." }
            finally { if (state.value.session == session) savingState.value -= id }
        }
    }
    fun external(context: Context, item: MediaItem, share: Boolean, chooseApp: Boolean = false, install: Boolean = false) {
        errorState.value = null
        val apk = item.media.kind == MediaKind.Document && DocumentFormat.of(item.media.name, item.media.mime) == DocumentFormat.Apk
        if (install && (!apk || share || !context.packageManager.canRequestPackageInstalls()) || apk && !install && !share) {
            errorState.value = "Use Install on the APK to confirm with Android."
            return
        }
        viewModelScope.launch {
            try {
                val file = repository.exportFile(item) ?: run { errorState.value = "File unavailable or sharing restricted. Download again if needed."; return@launch }
                val path = file.path ?: return@launch
                val mime = if (install) "application/vnd.android.package-archive" else item.media.mime.ifBlank { "application/octet-stream" }
                val uri = TelegramContentProvider.uri(context, path, item.media.name, mime)
                val intent = if (share) Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                    else Intent(if (install) Intent.ACTION_INSTALL_PACKAGE else Intent.ACTION_VIEW).setDataAndType(uri, mime)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                intent.clipData = ClipData.newRawUri("Telegram attachment", uri)
                context.startActivity(when {
                    share -> Intent.createChooser(intent, "Share file")
                    chooseApp -> Intent.createChooser(intent, "Open with")
                    else -> intent
                })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: ActivityNotFoundException) { errorState.value = "No application can open this file." }
            catch (_: Exception) { errorState.value = "Unable to open this file. Check its download and permissions." }
        }
    }

    internal fun saveDocument(context: Context, item: MediaItem, destination: android.net.Uri) {
        if (destination.scheme != "content") return
        errorState.value = null
        val session = state.value.session
        viewModelScope.launch {
            try {
                val file = repository.exportFile(item) ?: error("File unavailable")
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    try {
                        resolver.openOutputStream(destination, "w")?.use { output ->
                            java.io.File(requireNotNull(file.path)).inputStream().use { input ->
                                copyDocumentBytes(input, output) { check(state.value.session == session && state.value.authenticated) }
                            }
                        } ?: error("Destination unavailable")
                    } catch (failure: Exception) {
                        runCatching { android.provider.DocumentsContract.deleteDocument(resolver, destination) }
                        throw failure
                    }
                }
                if (state.value.session == session) android.widget.Toast.makeText(context, "File saved", android.widget.Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (state.value.session == session) errorState.value = "Unable to save this file. Check the download and destination."
            }
        }
    }
}

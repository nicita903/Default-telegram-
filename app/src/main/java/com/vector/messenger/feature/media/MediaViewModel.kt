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

@HiltViewModel
class MediaViewModel internal constructor(private val repository: MediaRepository,
    private val automaticAllowed: suspend (MediaItem) -> Boolean = { false }, val sharing: com.vector.messenger.telegram.MediaSharing? = null) : ViewModel() {
    @Inject constructor(repository: MediaRepository, telegramSettings: com.vector.messenger.feature.TelegramSettingsRepository,
        @dagger.hilt.android.qualifiers.ApplicationContext appContext: Context, sharing: com.vector.messenger.telegram.MediaSharing) : this(repository, { telegramSettings.allowAutomatic(it, appContext) }, sharing)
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
    fun preview(item: MediaItem) = repository.request(item, managed = false, priority = 1)
    suspend fun automatic(item: MediaItem) {
        if (repository.state.value.downloads.any { it.item.media.file.id == item.media.file.id && it.phase in listOf(DownloadPhase.Paused, DownloadPhase.Failed) }) return
        val session = repository.state.value.session
        if (automaticAllowed(item) && repository.state.value.session == session) repository.request(item, managed = false, priority = 1)
    }
    fun pause(id: Int) = repository.pause(id)
    fun remove(id: Int) = repository.remove(id)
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
    fun external(context: Context, item: MediaItem, share: Boolean) {
        errorState.value = null
        viewModelScope.launch {
            try {
                val file = repository.exportFile(item) ?: run { errorState.value = "File unavailable or sharing restricted. Download again if needed."; return@launch }
                val path = file.path ?: return@launch
                val uri = TelegramContentProvider.uri(context, path, item.media.name, item.media.mime)
                val intent = if (share) Intent(Intent.ACTION_SEND).setType(item.media.mime).putExtra(Intent.EXTRA_STREAM, uri)
                    else Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.media.mime)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                intent.clipData = ClipData.newRawUri("Telegram attachment", uri)
                context.startActivity(if (share) Intent.createChooser(intent, "Share file") else intent)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: ActivityNotFoundException) { errorState.value = "No application can open this file." }
            catch (_: Exception) { errorState.value = "Unable to open this file. Check its download and permissions." }
        }
    }
}

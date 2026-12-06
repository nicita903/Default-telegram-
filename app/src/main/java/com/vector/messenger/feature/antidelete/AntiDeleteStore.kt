package com.vector.messenger.feature.antidelete

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.work.*
import com.vector.core.Message
import com.vector.core.Delivery
import com.vector.core.profile.ProfileRepository
import com.vector.messenger.telegram.*
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.KeyStore
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal data class AntiDeleteOptions(val enabled: Boolean = false, val highlight: Boolean = true, val days: Int = 7,
    val limitMb: Int = 20, val photos: Boolean = true)
internal data class AntiDeleteState(val authenticated: Boolean = false, val ready: Boolean = false,
    val options: AntiDeleteOptions = AntiDeleteOptions(), val copies: Int = 0, val bytes: Long = 0, val error: String? = null)
internal data class ArchiveChange(val account: Long, val chat: Long? = null)

/** Indexed metadata, with message JSON and optional small photos encrypted using Keystore AES-GCM.
 * Account/chat identifiers are HMAC indexes; original message IDs are ordering metadata only. */
internal class AntiDeleteDisk(context: Context) : AutoCloseable {
    companion object { private val keyGuard = Any() }
    private val prefs = context.getSharedPreferences("anti_delete_v1", Context.MODE_PRIVATE)
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(alias: String, hmac: Boolean = false): SecretKey { synchronized(keyGuard) {
        (keys.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(if (hmac) KeyProperties.KEY_ALGORITHM_HMAC_SHA256 else KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            val builder = KeyGenParameterSpec.Builder(alias, if (hmac) KeyProperties.PURPOSE_SIGN else KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            if (hmac) builder.setDigests(KeyProperties.DIGEST_SHA256) else builder.setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            init(builder.build())
        }.generateKey()
    }
    }
    private val encryption by lazy { key("Default.antiDelete.aes.v1") }
    private val indexing by lazy { key("Default.antiDelete.index.v1", true) }
    fun tag(value: String): String = Mac.getInstance("HmacSHA256").run {
        init(indexing); doFinal(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    fun options(account: Long): AntiDeleteOptions = options(tag("account:$account"))
    private fun options(tag: String) = AntiDeleteOptions(prefs.getBoolean("$tag:enabled", false), prefs.getBoolean("$tag:highlight", true),
        prefs.getInt("$tag:days", 7).coerceIn(1, 90), prefs.getInt("$tag:limit", 20).coerceIn(10, 100), prefs.getBoolean("$tag:photos", true))
    fun save(account: Long, value: AntiDeleteOptions) {
        val a = tag("account:$account")
        check(prefs.edit().putBoolean("has_data", true).putBoolean("$a:enabled", value.enabled).putBoolean("$a:highlight", value.highlight)
            .putInt("$a:days", value.days).putInt("$a:limit", value.limitMb).putBoolean("$a:photos", value.photos).commit())
        db.execSQL("UPDATE snapshots SET expires=created+? WHERE account=?", arrayOf<Any>(TimeUnit.DAYS.toMillis(value.days.toLong()), a))
    }
    val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(File(context.noBackupFilesDir, "anti_delete_v1.db"), null).apply {
        try {
        // These PRAGMAs return rows on Android; execSQL rejects them before schema creation.
        rawQuery("PRAGMA secure_delete=ON",null).use {check(it.moveToFirst() && it.getInt(0)==1)}
        rawQuery("PRAGMA journal_mode=DELETE",null).use {check(it.moveToFirst() && it.getString(0).equals("delete",true))}
        execSQL("CREATE TABLE IF NOT EXISTS snapshots(account TEXT NOT NULL, chat TEXT NOT NULL, mid INTEGER NOT NULL, created INTEGER NOT NULL, expires INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, local_delete INTEGER NOT NULL DEFAULT 0, file_id INTEGER NOT NULL DEFAULT 0, bytes INTEGER NOT NULL, payload BLOB NOT NULL, photo BLOB, PRIMARY KEY(account,chat,mid))")
        execSQL("CREATE INDEX IF NOT EXISTS archive_range ON snapshots(account,chat,deleted,mid)")
        execSQL("CREATE INDEX IF NOT EXISTS archive_files ON snapshots(account,file_id,deleted)")
        execSQL("CREATE INDEX IF NOT EXISTS archive_expiry ON snapshots(expires)")
        execSQL("CREATE INDEX IF NOT EXISTS archive_eviction ON snapshots(account,deleted,created)")
        execSQL("CREATE TABLE IF NOT EXISTS usage(account TEXT PRIMARY KEY, bytes INTEGER NOT NULL, records INTEGER NOT NULL)")
        execSQL("CREATE TRIGGER IF NOT EXISTS archive_insert AFTER INSERT ON snapshots BEGIN INSERT OR IGNORE INTO usage VALUES(new.account,0,0); UPDATE usage SET bytes=bytes+new.bytes,records=records+1 WHERE account=new.account; END")
        execSQL("CREATE TRIGGER IF NOT EXISTS archive_delete AFTER DELETE ON snapshots BEGIN UPDATE usage SET bytes=bytes-old.bytes,records=records-1 WHERE account=old.account; END")
        execSQL("CREATE TRIGGER IF NOT EXISTS archive_update AFTER UPDATE OF bytes ON snapshots BEGIN UPDATE usage SET bytes=bytes+new.bytes-old.bytes WHERE account=new.account; END")
        } catch(failure:Exception){close();throw failure}
    }
    fun seal(bytes: ByteArray, aad: String): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, encryption); updateAAD(aad.toByteArray()); byteArrayOf(iv.size.toByte()) + iv + doFinal(bytes)
    }
    fun open(bytes: ByteArray, aad: String): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        val n = bytes[0].toInt() and 255; require(n in 12..16 && bytes.size > n + 16)
        init(Cipher.DECRYPT_MODE, encryption, GCMParameterSpec(128, bytes.copyOfRange(1, n + 1)))
        updateAAD(aad.toByteArray()); doFinal(bytes, n + 1, bytes.size - n - 1)
    }
    fun aad(a: String, c: String, id: Long, media: Boolean = false) = "$a:$c:$id:${if (media) "photo" else "message"}"
    fun prune(): Boolean = db.delete("snapshots", "expires<=?", arrayOf(System.currentTimeMillis().toString())) > 0
    fun quota(a: String, limit: Int): Boolean {
        var bytes = 0L; var count = 0
        db.rawQuery("SELECT bytes,records FROM usage WHERE account=?", arrayOf(a)).use { if (it.moveToFirst()) { bytes = it.getLong(0); count = it.getInt(1) } }
        if (bytes <= limit * 1024L * 1024 && count <= 10000) return false
        val rows = mutableListOf<Pair<String, Long>>()
        db.rawQuery("SELECT chat,mid,bytes FROM snapshots WHERE account=? ORDER BY deleted,created", arrayOf(a)).use {
            while (it.moveToNext() && (bytes > limit * 1024L * 1024 || count > 10000)) {
                rows += it.getString(0) to it.getLong(1); bytes -= it.getLong(2); count--
            }
        }
        rows.forEach { db.delete("snapshots", "account=? AND chat=? AND mid=?", arrayOf(a, it.first, it.second.toString())) }
        return rows.isNotEmpty()
    }
    override fun close() { db.close() }
}

@Singleton
class AntiDeleteStore @Inject constructor(@ApplicationContext private val context: Context,
    private val profile: ProfileRepository, private val scope: CoroutineScope) {
    private val guard = Mutex()
    private var disk: AntiDeleteDisk? = null
    private fun storage() = disk ?: AntiDeleteDisk(context).also { disk = it }
    private val mutable = MutableStateFlow(AntiDeleteState())
    internal val state = mutable.asStateFlow()
    private val changes = MutableSharedFlow<ArchiveChange>(extraBufferCapacity = 32)
    internal val updates = changes.asSharedFlow()
    internal fun captureFailed(account:Long) {if(owner==account)mutable.update {it.copy(error="Local capture failed. Reopen Anti-Delete settings to retry. Telegram messages are unaffected.")}}
    @Volatile private var owner = 0L
    private val localRequests = java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val allowedChats = android.util.LruCache<String, Boolean>(1024)
    init { scope.launch {
        profile.state.map { it.profile?.id?.takeIf { _ -> it.authenticated } ?: 0L }.distinctUntilChanged().collectLatest { account ->
            owner = account; mutable.value = AntiDeleteState(authenticated = account != 0L)
            if (account != 0L) refresh()
        }
    } }
    private suspend fun <T> io(block: (AntiDeleteDisk) -> T): T = withContext(Dispatchers.IO) { guard.withLock { block(storage()) } }
    private fun schedule() {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("anti-delete-retention", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AntiDeleteCleanupWorker>(12, TimeUnit.HOURS).build())
    }
    internal fun refresh() { val account = owner; if (account == 0L) return
        scope.launch {
            try {
                val result = io { d ->
                    d.prune(); val a = d.tag("account:$account"); var copies = 0; var bytes = 0L
                    val options=d.options(account)
                    if(!options.enabled && d.db.delete("snapshots","account=?",arrayOf(a))>0)changes.tryEmit(ArchiveChange(account))
                    d.db.rawQuery("SELECT COUNT(*),COALESCE(SUM(bytes),0) FROM snapshots WHERE account=? AND deleted=1", arrayOf(a)).use { if (it.moveToFirst()) { copies = it.getInt(0); bytes = it.getLong(1) } }
                    AntiDeleteState(true, true, options, copies, bytes)
                }
                if (owner == account) { mutable.value = result; if (result.options.enabled || result.copies > 0) schedule() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (owner == account) mutable.value = AntiDeleteState(true, error = "Local archive is unavailable. Existing Telegram data is unaffected.") }
        }
    }
    internal fun configure(change: (AntiDeleteOptions) -> AntiDeleteOptions) { val account = owner; if (account == 0L) return
        scope.launch {
            try { io { d -> val next = change(d.options(account)); d.save(account, next); if (!next.enabled) d.db.delete("snapshots", "account=?", arrayOf(d.tag("account:$account"))); d.prune(); d.quota(d.tag("account:$account"), next.limitMb) }; changes.emit(ArchiveChange(account)); refresh(); schedule() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(error = "Unable to save Anti-Delete settings.") } }
        }
    }
    private fun chatKey(account: Long, chat: Long) = "$account:$chat"
    internal suspend fun rememberChat(account: Long, chat: JSONObject) {
        if (account == 0L) return
        val id = chat.optLong("id")
        allowedChats.put(chatKey(account, id), !chat.optBoolean("has_protected_content") && chat.optJSONObject("type")?.optString("@type") != "chatTypeSecret" && !restricted(chat))
    }
    private fun eligible(raw: JSONObject): Boolean = !raw.optBoolean("is_outgoing") && !restricted(raw) &&
        raw.optJSONObject("self_destruct_type") == null && raw.optJSONObject("ephemeral_content") == null &&
        raw.optInt("ttl") == 0 && raw.optDouble("self_destruct_in", 0.0) <= 0 && raw.optDouble("auto_delete_in", 0.0) <= 0 &&
        raw.optJSONObject("content")?.optBoolean("is_secret") != true &&
        (!raw.has("can_be_saved") || raw.optBoolean("can_be_saved")) &&
        raw.optJSONObject("content")?.optString("@type") in setOf("messageText", "messagePhoto", "messageVideo", "messageDocument", "messageAudio", "messageVoiceNote", "messageVideoNote", "messageAnimation", "messageSticker", "messageAnimatedEmoji", "messageContact", "messageLocation", "messageVenue", "messagePoll")
    private fun selectedPhoto(raw: JSONObject): JSONObject? = raw.optJSONObject("content")?.optJSONObject("photo")?.optJSONArray("sizes")?.let { sizes ->
        val files = sizes.objects().mapNotNull { it.optJSONObject("photo") }
        files.lastOrNull { it.optJSONObject("local")?.optBoolean("is_downloading_completed") == true } ?: files.lastOrNull()
    }
    private fun photo(d: AntiDeleteDisk, raw: JSONObject, a: String, c: String, id: Long): ByteArray? {
        val f = selectedPhoto(raw) ?: return null
        if (f.optJSONObject("local")?.optBoolean("is_downloading_completed") != true) return null
        val path = f.optJSONObject("local")?.optString("path")?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path).canonicalFile
        val root = File(context.noBackupFilesDir, "telegram/files").canonicalFile
        if (!file.toPath().startsWith(root.toPath()) || !file.isFile || file.length() !in 1..2L*1024*1024) return null
        val bytes = file.readBytes()
        return try { d.seal(bytes, d.aad(a,c,id,true)) } finally { bytes.fill(0) }
    }
    private fun save(d: AntiDeleteDisk, account: Long, raw: JSONObject, existing: Boolean = false) {
        val settings = d.options(account); if (!settings.enabled) return
        val chat = raw.optLong("chat_id"); val id = raw.optLong("id")
        if (id <= 0 || !eligible(raw) || allowedChats.get(chatKey(account,chat)) != true) return
        val a = d.tag("account:$account"); val c = d.tag("chat:$account:$chat")
        val encoded = raw.toString().toByteArray(); if (encoded.size > 256*1024) { encoded.fill(0); return }
        val payload = try { d.seal(encoded, d.aad(a,c,id)) } finally { encoded.fill(0) }
        var image = if (settings.photos) photo(d,raw,a,c,id) else null
        if (image == null && existing) d.db.rawQuery("SELECT photo,file_id FROM snapshots WHERE account=? AND chat=? AND mid=?", arrayOf(a,c,id.toString())).use {
            if (it.moveToFirst() && !it.isNull(0) && it.getInt(1) == selectedPhoto(raw)?.optInt("id")) image = it.getBlob(0)
        }
        val values = ContentValues().apply {
            put("account",a); put("chat",c); put("mid",id); put("payload",payload); put("photo",image)
            put("file_id", if (settings.photos) selectedPhoto(raw)?.optInt("id") ?: 0 else 0)
            put("bytes", payload.size+(image?.size ?: 0)); put("created",System.currentTimeMillis())
            put("expires",System.currentTimeMillis()+TimeUnit.DAYS.toMillis(settings.days.toLong()))
        }
        if (existing) { values.remove("created"); values.remove("expires"); values.remove("account"); values.remove("chat"); values.remove("mid")
            d.db.update("snapshots",values,"account=? AND chat=? AND mid=? AND deleted=0",arrayOf(a,c,id.toString()))
        } else d.db.insertWithOnConflict("snapshots",null,values,SQLiteDatabase.CONFLICT_IGNORE)
        if (d.quota(a,settings.limitMb)) changes.tryEmit(ArchiveChange(account))
    }
    internal suspend fun needsChat(account: Long, chat: Long): Boolean {
        if (allowedChats.get(chatKey(account,chat)) != null) return false
        if (!context.getSharedPreferences("anti_delete_v1",Context.MODE_PRIVATE).getBoolean("has_data",false)) return false
        return io { it.options(account).enabled }
    }
    internal suspend fun processingAccount(fallback: Long): Long {
        if (fallback != 0L) return fallback
        if (!withContext(Dispatchers.IO) { context.getSharedPreferences("anti_delete_v1",Context.MODE_PRIVATE).getBoolean("has_data",false) }) return 0L
        return withTimeoutOrNull(5_000) { profile.state.first { it.authenticated && it.profile != null }.profile!!.id } ?: 0L
    }
    internal suspend fun process(account: Long, update: JSONObject): List<Message> {
        if (account == 0L) return emptyList()
        val type = update.optString("@type")
        if (type == "updateNewChat") update.optJSONObject("chat")?.let { rememberChat(account,it) }
        if (type !in setOf("updateNewChat","updateNewMessage","updateMessageContent","updateDeleteMessages","updateFile","updateChatHasProtectedContent")) return emptyList()
        if (type == "updateChatHasProtectedContent") {
            val key = chatKey(account,update.optLong("chat_id"))
            if (update.optBoolean("has_protected_content")) allowedChats.put(key,false)
            // Removing protection is not proof of eligibility (e.g. Secret Chats).
            // Invalidate so the next incoming message fetches fresh chat policy first.
            else allowedChats.remove(key)
        }
        if (!context.getSharedPreferences("anti_delete_v1",Context.MODE_PRIVATE).getBoolean("has_data",false)) return emptyList()
        return io { d ->
            if (type in setOf("updateNewChat","updateNewMessage","updateFile") && !d.options(account).enabled) return@io emptyList()
            val chat = update.optLong("chat_id"); val a = d.tag("account:$account"); val c = d.tag("chat:$account:$chat")
            when (update.optString("@type")) {
                "updateNewChat" -> update.optJSONObject("chat")?.optJSONObject("last_message")?.let {save(d,account,it)}
                "updateChatHasProtectedContent" -> { if (update.optBoolean("has_protected_content")) allowedChats.put(chatKey(account,chat), false); if (update.optBoolean("has_protected_content")) { d.db.delete("snapshots","account=? AND chat=?",arrayOf(a,c)); changes.tryEmit(ArchiveChange(account,chat)) } }
                "updateNewMessage" -> update.optJSONObject("message")?.let { save(d,account,it) }
                "updateMessageContent" -> {
                    val id = update.optLong("message_id")
                    d.db.rawQuery("SELECT payload FROM snapshots WHERE account=? AND chat=? AND mid=? AND deleted=0",arrayOf(a,c,id.toString())).use { cursor -> if (cursor.moveToFirst()) {
                        val bytes = d.open(cursor.getBlob(0),d.aad(a,c,id))
                        val raw = try { JSONObject(bytes.toString(Charsets.UTF_8)) } finally { bytes.fill(0) }
                        raw.put("content",update.getJSONObject("new_content"))
                        if (eligible(raw)) save(d,account,raw,true) else d.db.delete("snapshots","account=? AND chat=? AND mid=?",arrayOf(a,c,id.toString()))
                    } }
                }
                "updateFile" -> if (d.options(account).enabled && d.options(account).photos) {
                    val file = update.optJSONObject("file")
                    if (file?.optJSONObject("local")?.optBoolean("is_downloading_completed") == true) {
                        val rows = mutableListOf<JSONObject>()
                        d.db.rawQuery("SELECT chat,mid,payload FROM snapshots WHERE account=? AND file_id=? AND deleted=0 AND photo IS NULL",arrayOf(a,file.optInt("id").toString())).use { cursor -> while (cursor.moveToNext()) {
                            val id = cursor.getLong(1); val bytes = d.open(cursor.getBlob(2),d.aad(a,cursor.getString(0),id))
                            rows += try { JSONObject(bytes.toString(Charsets.UTF_8)) } finally { bytes.fill(0) }
                        } }
                        rows.forEach { raw -> raw.optJSONObject("content")?.optJSONObject("photo")?.optJSONArray("sizes")?.objects()?.forEach { size -> if (size.optJSONObject("photo")?.optInt("id") == file.optInt("id")) size.put("photo",file) }; save(d,account,raw,true) }
                    }
                }
                "updateDeleteMessages" -> if (update.optBoolean("is_permanent") && !update.optBoolean("from_cache")) {
                    val ids = update.optJSONArray("message_ids")
                    d.db.beginTransaction()
                    try { for (i in 0 until (ids?.length() ?: 0)) {
                        val id = ids!!.optLong(i)
                        val args = arrayOf(a,c,id.toString())
                        val intent = localRequests.remove("$account:$chat:$id")
                        if (intent != null && System.currentTimeMillis()-intent < TimeUnit.DAYS.toMillis(1)) {
                            d.db.delete("snapshots","account=? AND chat=? AND mid=?",args)
                            continue
                        }
                        d.db.execSQL("UPDATE snapshots SET local_delete=0 WHERE account=? AND chat=? AND mid=? AND local_delete>0 AND local_delete<?",args+(System.currentTimeMillis()-TimeUnit.DAYS.toMillis(1)).toString())
                        if (d.options(account).enabled) d.db.execSQL("UPDATE snapshots SET deleted=1 WHERE account=? AND chat=? AND mid=? AND local_delete=0 AND expires>?",args+System.currentTimeMillis().toString())
                        d.db.delete("snapshots","account=? AND chat=? AND mid=? AND (local_delete!=0 OR deleted=0)",args)
                    }; d.db.setTransactionSuccessful() } finally { d.db.endTransaction() }
                    refresh()
                    return@io (0 until (ids?.length() ?: 0)).mapNotNull { i -> val id = ids!!.optLong(i); read(d,account,chat,id,id,1,false).firstOrNull() }
                }
            }
            emptyList()
        }
    }
    private fun read(d: AntiDeleteDisk, account: Long, chat: Long, low: Long, high: Long, limit: Int, ascending: Boolean): List<Message> {
        val a=d.tag("account:$account"); val c=d.tag("chat:$account:$chat"); val result=mutableListOf<Message>()
        d.db.rawQuery("SELECT mid,payload,photo IS NOT NULL FROM snapshots WHERE account=? AND chat=? AND deleted=1 AND expires>? AND mid>=? AND mid<=? ORDER BY mid ${if(ascending) "ASC" else "DESC"} LIMIT ?",arrayOf(a,c,System.currentTimeMillis().toString(),low.toString(),high.toString(),limit.coerceIn(1,400).toString())).use { cursor -> while(cursor.moveToNext()) {
            val id=cursor.getLong(0); val bytes=d.open(cursor.getBlob(1),d.aad(a,c,id))
            val raw=try { JSONObject(bytes.toString(Charsets.UTF_8)) } finally { bytes.fill(0) }
            val mapped=mapTelegramMessage(raw); val kind=raw.optJSONObject("content")?.optString("@type")?.removePrefix("message")
            result += mapped.copy(localCopy=true, localHighlight=d.options(account).highlight, localPhoto=cursor.getInt(2)!=0,
                text=mapped.text.ifBlank { if(kind=="Text") "" else kind ?: "Media" }, media=null, attachment=null, customEmoji=emptyList(),
                reactions=emptyList(), reaction=null, replyTo=null, outgoing=false, delivery=Delivery.Received, canRetry=false, canSave=true,
                localMediaUnavailable=if(kind!="Text" && cursor.getInt(2)==0) "${kind ?: "Media"} file was not preserved" else null)
        } }
        return result
    }
    internal suspend fun history(account: Long,chat: Long,low: Long,high: Long,limit: Int=400,ascending: Boolean=false):List<Message> {
        if(account==0L)return emptyList()
        val hasData=withContext(Dispatchers.IO){context.getSharedPreferences("anti_delete_v1",Context.MODE_PRIVATE).getBoolean("has_data",false)}
        if(!hasData)return emptyList()
        return io {d -> if(!d.options(account).enabled){d.db.delete("snapshots","account=?",arrayOf(d.tag("account:$account")));emptyList()} else read(d,account,chat,low,high,limit,ascending)}
    }
    internal suspend fun localRequest(account: Long,chat: Long,ids: List<Long>, finished: Boolean?, success: Boolean=false) {
        if(account==0L)return
        ids.forEach { id -> val key="$account:$chat:$id"
            if(finished==null) localRequests[key]=System.currentTimeMillis()
            else if(!success) localRequests.remove(key)
        }
        while(localRequests.size>4096) localRequests.keys.firstOrNull()?.let { localRequests.remove(it) } ?: break
        io { d ->
            val a=d.tag("account:$account");val c=d.tag("chat:$account:$chat")
            ids.forEach { id -> val args=arrayOf(a,c,id.toString())
                if(finished==true && success) d.db.delete("snapshots","account=? AND chat=? AND mid=?",args)
                else d.db.execSQL("UPDATE snapshots SET local_delete=? WHERE account=? AND chat=? AND mid=?",arrayOf<Any>(if(finished==null) System.currentTimeMillis() else 0L,a,c,id.toString()))
            }
        }
    }
    internal suspend fun remove(account: Long,chat: Long,id: Long) { io { d -> d.db.delete("snapshots","account=? AND chat=? AND mid=?",arrayOf(d.tag("account:$account"),d.tag("chat:$account:$chat"),id.toString())) }; changes.emit(ArchiveChange(account,chat)); refresh() }
    internal suspend fun expired() { val account=owner; if(account!=0L) { changes.emit(ArchiveChange(account)); refresh() } }
    internal fun clear() { val account=owner; if(account==0L)return; scope.launch {
        try { io { d -> d.db.delete("snapshots","account=?",arrayOf(d.tag("account:$account"))); d.db.execSQL("VACUUM") }; changes.emit(ArchiveChange(account)); refresh() }
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){mutable.update{it.copy(error="Unable to clear local copies.")}}
    } }
    internal suspend fun photo(chat: Long,id: Long): ByteArray? { val account=owner; if(account==0L)return null
        return io { d -> val a=d.tag("account:$account");val c=d.tag("chat:$account:$chat")
            d.db.rawQuery("SELECT photo FROM snapshots WHERE account=? AND chat=? AND mid=? AND deleted=1 AND expires>?",arrayOf(a,c,id.toString(),System.currentTimeMillis().toString())).use { if(it.moveToFirst() && !it.isNull(0)) d.open(it.getBlob(0),d.aad(a,c,id,true)) else null }
        }
    }
}

class AntiDeleteCleanupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context,parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val changed=AntiDeleteDisk(applicationContext).use { it.prune() }
            if(changed) dagger.hilt.android.EntryPointAccessors.fromApplication(applicationContext,AntiDeleteCleanupEntry::class.java).archive().expired()
            Result.success()
        }
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){Result.retry()}
    }
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface AntiDeleteCleanupEntry { fun archive(): AntiDeleteStore }

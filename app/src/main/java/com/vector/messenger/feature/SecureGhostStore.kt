package com.vector.messenger.feature

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.vector.core.ghost.*
import com.vector.core.identity.CoreIdentityCodec
import com.vector.core.identity.AccountId
import com.vector.messenger.telegram.decodePrivacyRules
import com.vector.messenger.telegram.encodePrivacyRules
import com.vector.messenger.telegram.provider.TelegramIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate platform-keystore protection for local preferences. Never accesses TDLib keys/files. */
class SecureGhostStore(private val context: Context, private val alias: String = "DEFAULT.Ghost.Local.v1", private val folder: String = "ghost") : GhostStore {
    private val lock = Mutex()
    private fun file(identity: String, version: Int): AtomicFile {
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(File(context.noBackupFilesDir, folder), "$hash.v$version"))
    }
    private fun GhostPolicyScope.storageKey() = when (this) {
        GhostPolicyScope.Global -> "ghost-policy:global"
        is GhostPolicyScope.Provider -> "ghost-policy:provider:${id.value}"
        is GhostPolicyScope.Account -> "ghost-policy:account:${CoreIdentityCodec.encode(id)}"
    }
    private fun key(existing: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey(alias, null) as? SecretKey
        if (key != null) return key
        check(!existing) { "Private preference key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    private fun selectionKey(accountId: AccountId) = "ghost-selection:${CoreIdentityCodec.encode(accountId)}"

    override suspend fun loadSelection(accountId: AccountId): GhostSaved = migration.withLock {
        val current = read(selectionKey(accountId), 2)
        if (current != null) return@withLock decodeGhostSaved(current)
        val legacyKey = accountId.accountKey.takeIf {
            accountId.providerId == TelegramIds.provider && it.toLongOrNull()?.let { id -> id > 0 && id.toString() == it } == true
        } ?: return@withLock GhostSaved()
        val legacy = read(legacyKey, 1)?.let(::decodeGhostSaved) ?: return@withLock GhostSaved()
        write(selectionKey(accountId), 2, encodeGhostSaved(legacy))
        legacy
    }
    private val migration = Mutex()
    override suspend fun saveSelection(accountId: AccountId, value: GhostSaved) = migration.withLock {
        write(selectionKey(accountId), 2, encodeGhostSaved(value))
    }
    override suspend fun loadSuppressedReports(account:AccountId):Set<String> {
        val json=read("ghost-reports:${CoreIdentityCodec.encode(account)}",2) ?: return emptySet()
        val targets=json.getJSONArray("targets");require(targets.length()<=10000)
        return (0 until targets.length()).map {targets.getString(it).also {value->require(value.length in 1..256)}}.toSet()
    }
    override suspend fun saveSuppressedReports(account:AccountId,targets:Set<String>) {
        require(targets.size<=10000 && targets.all {it.length in 1..256})
        write("ghost-reports:${CoreIdentityCodec.encode(account)}",2,JSONObject().put("targets",JSONArray(targets.sorted())))
    }
    override suspend fun load(scope: GhostPolicyScope): GhostPolicyRecord =
        read(scope.storageKey(), 2)?.let { decodePolicyRecord(it, scope is GhostPolicyScope.Account) } ?: GhostPolicyRecord()

    override suspend fun save(scope: GhostPolicyScope, record: GhostPolicyRecord) {
        require(scope is GhostPolicyScope.Account || record.contacts.isEmpty())
        write(scope.storageKey(), 2, encodePolicyRecord(record))
    }

    private suspend fun read(identity: String, version: Int): JSONObject? = withContext(Dispatchers.IO) { lock.withLock {
        val file = file(identity, version)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return@withLock null
        val bytes = file.readFully(); check(bytes.size in 30..2_000_000 && bytes[0] == version.toByte())
        val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(true), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            updateAAD(identity.toByteArray()); doFinal(bytes.copyOfRange(13, bytes.size))
        }
        try { JSONObject(String(plain, Charsets.UTF_8)) } finally { plain.fill(0) }
    } }
    private suspend fun write(identity: String, version: Int, json: JSONObject): Unit = withContext(Dispatchers.IO) { lock.withLock {
        val file = file(identity, version)
        val existing = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()
        val plain = json.toString().toByteArray(Charsets.UTF_8)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key(existing)); updateAAD(identity.toByteArray())
            }
            val encrypted = byteArrayOf(version.toByte()) + cipher.iv + cipher.doFinal(plain)
            // Never replace a readable record with ciphertext that read() will reject.
            check(encrypted.size <= 2_000_000) { "Private preference record is too large" }
            check(file.baseFile.parentFile!!.exists() || file.baseFile.parentFile!!.mkdirs())
            val stream = file.startWrite()
            try { stream.write(encrypted); file.finishWrite(stream) } catch (failure: Exception) { file.failWrite(stream); throw failure }
        } finally { plain.fill(0) }
    } }
}

internal fun encodeGhostSaved(saved: GhostSaved): JSONObject = JSONObject().put("enabled", saved.enabled)
    .put("contacts", JSONArray().apply { saved.contacts.toSortedMap().forEach { (id, value) -> put(JSONObject().put("id", id)
        .put("typing", value.typing).put("recording", value.recording).put("status", value.status)
        .put("uploading", value.uploading ?: JSONObject.NULL)
        .put("readReporting", value.readReporting ?: JSONObject.NULL)
        .put("storyViews",value.storyViews ?: JSONObject.NULL).put("mediaConsumption",value.mediaConsumption ?: JSONObject.NULL).put("mediaViewing",value.mediaViewing ?: JSONObject.NULL)
        .put("inheritedActivity", JSONArray(value.inheritedActivity.map { it.name }.sorted()))
        .put("legacyRecordingUploads", value.legacyRecordingUploads ?: JSONObject.NULL)) } })
    .put("baseline", saved.journal.baseline?.let(::encodePrivacyRules) ?: JSONObject.NULL)
    .put("applied", saved.journal.applied?.let(::encodePrivacyRules) ?: JSONObject.NULL)
    .put("target", JSONArray(saved.journal.target.sorted()))
    .put("online",saved.journal.online?.encodeOnline() ?: JSONObject.NULL)
    .put("pending", saved.journal.pending?.let { JSONObject().put("before", encodePrivacyRules(it.before)).put("after", encodePrivacyRules(it.after)).put("target", JSONArray(it.target.sorted()))
        .put("online",it.online?.encodeOnline() ?: JSONObject.NULL).put("restoring",it.restoring) } ?: JSONObject.NULL)

private fun OnlinePrivacyRequest.encodeOnline()=JSONObject().put("all",restrictAll).put("restricted",JSONArray(restrictedUsers.sorted())).put("allowed",JSONArray(allowedUsers.sorted()))
private fun JSONObject.decodeOnline():OnlinePrivacyRequest {
    fun ids(key:String):Set<Long> {val a=optJSONArray(key) ?: JSONArray();require(a.length()<=1000);return (0 until a.length()).map {a.getLong(it)}.toSet()}
    return OnlinePrivacyRequest(optBoolean("all"),ids("restricted"),ids("allowed"))
}

internal fun decodeGhostSaved(json: JSONObject): GhostSaved {
    fun ids(array: JSONArray?) = (0 until (array?.length() ?: 0)).map { array!!.getLong(it) }.filter { it > 0 }.toSet()
    val array = json.optJSONArray("contacts") ?: JSONArray()
    check(array.length() <= 1000)
    val contacts = (0 until array.length()).associate { index -> array.getJSONObject(index).let {
        val id = it.getLong("id"); require(id > 0)
        val inherited = it.optJSONArray("inheritedActivity")
        val inheritedActivity = listOf(PrivacyCapability.Typing, PrivacyCapability.Recording, PrivacyCapability.UploadActivity)
            .filterTo(mutableSetOf()) { feature -> (0 until (inherited?.length() ?: 0)).any { index -> inherited?.optString(index) == feature.name } }
        id to ContactPrivacy(it.optBoolean("typing", true), it.optBoolean("recording", true), it.optBoolean("status"),
            it.optionalBoolean("uploading"), it.optionalBoolean("legacyRecordingUploads"), it.optionalBoolean("readReporting"),it.optionalBoolean("storyViews"),it.optionalBoolean("mediaConsumption"),it.optionalBoolean("mediaViewing"), inheritedActivity)
    } }
    val pending = json.optJSONObject("pending")?.let { PrivacyAttempt(decodePrivacyRules(it.getJSONArray("before")), decodePrivacyRules(it.getJSONArray("after")), ids(it.optJSONArray("target")),it.optJSONObject("online")?.decodeOnline(),it.optBoolean("restoring")) }
    return GhostSaved(json.optBoolean("enabled"), contacts, PrivacyJournal(json.optJSONArray("baseline")?.let(::decodePrivacyRules),
        json.optJSONArray("applied")?.let(::decodePrivacyRules), ids(json.optJSONArray("target")), pending,json.optJSONObject("online")?.decodeOnline()))
}

private fun JSONObject.optionalBoolean(key: String): Boolean? =
    if (isNull(key)) null else get(key) as? Boolean ?: error("Invalid privacy policy")

private fun GhostPolicy.encode() = JSONObject()
    .put("typing", typing ?: JSONObject.NULL).put("recording", recording ?: JSONObject.NULL)
    .put("uploading", uploading ?: JSONObject.NULL).put("readReporting", readReporting ?: JSONObject.NULL)
    .put("online",online ?: JSONObject.NULL)
    .put("contactEnabled", contactEnabled ?: JSONObject.NULL)
    .put("contactReadMode", contactReadMode?.name ?: JSONObject.NULL)
    .put("storyViews",storyViews ?: JSONObject.NULL).put("mediaConsumption",mediaConsumption ?: JSONObject.NULL).put("mediaViewing",mediaViewing ?: JSONObject.NULL)

private fun JSONObject.decodePolicy() = GhostPolicy(optionalBoolean("typing"), optionalBoolean("recording"),
    optionalBoolean("uploading"), optionalBoolean("readReporting"),optionalBoolean("online"),optionalBoolean("storyViews"),optionalBoolean("mediaConsumption"),optionalBoolean("mediaViewing"),
    optionalBoolean("contactEnabled"), GhostReadMode.entries.firstOrNull { it.name == optString("contactReadMode") })

private fun encodePolicyRecord(record: GhostPolicyRecord) = JSONObject().put("policy", record.policy.encode())
    .put("master", record.master ?: JSONObject.NULL).put("readMode", record.readMode.name)
    .put("contacts", JSONObject().apply { record.contacts.forEach { (id, policy) -> put(id, policy.encode()) } })

private fun decodePolicyRecord(json: JSONObject, accountScoped: Boolean): GhostPolicyRecord {
    val contacts = json.getJSONObject("contacts")
    check(accountScoped || contacts.length() == 0)
    return GhostPolicyRecord(json.getJSONObject("policy").decodePolicy(), contacts.keys().asSequence().associateWith {
        require(it.isNotEmpty())
        contacts.getJSONObject(it).decodePolicy()
    }, json.optionalBoolean("master"), json.optString("readMode").let { name ->
        GhostReadMode.entries.firstOrNull { it.name == name } ?: GhostReadMode.AfterSending
    })
}

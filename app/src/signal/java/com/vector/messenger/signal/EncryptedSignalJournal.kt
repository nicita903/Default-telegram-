package com.vector.messenger.signal

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** SQLite and its rollback journal see only opaque indexes, timestamps and authenticated ciphertext. */
internal class EncryptedSignalJournal(file: File, private val account: String, wrapping: SecretKey) : SignalJournal {
    override val mediaRoot = File(file.parentFile, "attachments").apply { check(isDirectory || mkdirs()) }
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY) {
        throw IllegalStateException("Signal database needs recovery")
    }
    private val secret: SecretKey
    init {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS records (k TEXT PRIMARY KEY, v BLOB NOT NULL) WITHOUT ROWID")
            val wrapped = raw("wrapper")
            val material = if (wrapped == null) {
                check(keys("", limit = 1).isEmpty())
                ByteArray(32).also {
                    SecureRandom().nextBytes(it)
                    write("wrapper", encrypt(wrapping, "wrapper", it))
                }
            } else decrypt(wrapping, "wrapper", wrapped)
            secret = try { SecretKeySpec(material, "AES") } finally { material.fill(0) }
        } catch (e: Exception) { db.close(); throw e }
    }

    private fun encrypt(key: SecretKey, id: String, value: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key)
            require(iv.size == 12)
            updateAAD("signal/v1/$account/$id".encodeToByteArray())
            iv + doFinal(value)
        }
    private fun decrypt(key: SecretKey, id: String, value: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, value, 0, 12))
            updateAAD("signal/v1/$account/$id".encodeToByteArray())
            doFinal(value, 12, value.size - 12)
        }

    private fun raw(id: String) = db.rawQuery("SELECT v FROM records WHERE k=?", arrayOf(id)).use {
        if (it.moveToFirst()) it.getBlob(0) else null
    }
    private fun write(id: String, value: ByteArray) =
        db.execSQL("INSERT OR REPLACE INTO records(k,v) VALUES(?,?)", arrayOf(id, value))

    override fun get(key: String) = raw(key)?.let { decrypt(secret, key, it) }
    override fun set(key: String, bytes: ByteArray?) {
        if (bytes == null) db.delete("records", "k=?", arrayOf(key))
        else write(key, encrypt(secret, key, bytes))
    }

    override fun keys(prefix: String, before: String?, limit: Int) = db.rawQuery(
        "SELECT k FROM records WHERE k>=? AND k<? ORDER BY k DESC LIMIT ?",
        arrayOf(prefix, before ?: prefix + "\uffff", limit.toString())
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    override fun page(prefix: String, before: String?, limit: Int): List<ByteArray> = db.rawQuery(
        "SELECT k,v FROM records WHERE k>=? AND k<? ORDER BY k DESC LIMIT ?",
        arrayOf(prefix, before ?: prefix + "\uffff", limit.toString())
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(decrypt(secret, cursor.getString(0), cursor.getBlob(1))) }
    }

    override fun <T> atomic(block: () -> T): T {
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } }
        finally { db.endTransaction() }
    }
    override fun close() = db.close()
}

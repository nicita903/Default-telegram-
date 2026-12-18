package com.vector.messenger.signal

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One linked device slot. A fresh non-exportable key protects each new link. */
internal class SignalKeyStore(context: Context) : SignalVault {
    private val alias = "DEFAULT.Signal.link.v1"
    private val file = AtomicFile(File(context.noBackupFilesDir, "signal/link.v1"))
    private val database = File(context.noBackupFilesDir, "signal/messages.v1")
    override fun journal(localId: String): SignalJournal = EncryptedSignalJournal(database, localId, key())
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key() = checkNotNull(store.getKey(alias, null) as? SecretKey)
    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    override fun exists() = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()

    override fun prepare() {
        check(!exists())
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).setKeySize(256).build())
        }.generateKey()
    }

    override fun write(data: ByteArray) {
        check(!exists())
        val aes = cipher()
        aes.init(Cipher.ENCRYPT_MODE, key())
        aes.updateAAD(alias.encodeToByteArray())
        check(aes.iv.size == 12)
        val ciphertext = aes.iv + aes.doFinal(data)
        file.baseFile.parentFile!!.mkdirs()
        val out = file.startWrite()
        try {
            out.write(ciphertext)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        check(file.readFully().contentEquals(ciphertext))
    }

    override fun read(): ByteArray {
        val bytes = file.readFully()
        check(bytes.size in 29..65536)
        return cipher().run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            updateAAD(alias.encodeToByteArray())
            doFinal(bytes, 12, bytes.size - 12)
        }
    }

    override fun erase() {
        store.deleteEntry(alias)
        android.database.sqlite.SQLiteDatabase.deleteDatabase(database)
        File(database.parentFile, "attachments").listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        file.delete()
        check(!exists() && !database.exists() && !store.containsAlias(alias))
    }
}

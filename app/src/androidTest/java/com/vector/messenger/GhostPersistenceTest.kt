package com.vector.messenger

import androidx.test.platform.app.InstrumentationRegistry
import com.vector.core.ghost.*
import com.vector.messenger.feature.SecureGhostStore
import com.vector.messenger.telegram.provider.TelegramIds
import com.vector.core.identity.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

class GhostPersistenceTest {
    @Test fun oversizedReportLedgerCannotReplaceAReadableEncryptedRecord() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "DEFAULT.Ghost.Test.ReportLimit"; val folder = "ghost-report-limit-test"
        val root = File(context.noBackupFilesDir, folder)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        root.deleteRecursively(); keys.deleteEntry(alias)
        try {
            val store = SecureGhostStore(context, alias, folder); val account = TelegramIds.account(111)
            val original = setOf("story:10:1")
            store.saveSuppressedReports(account, original)
            val before = root.listFiles()!!.single().readBytes()
            val oversized = (1..10000).map { it.toString().padStart(256, 'x') }.toSet()
            try { store.saveSuppressedReports(account, oversized); fail("Unreadable record accepted") }
            catch (_: IllegalStateException) { }
            assertArrayEquals(before, root.listFiles()!!.single().readBytes())
            assertEquals(original, SecureGhostStore(context, alias, folder).loadSuppressedReports(account))
        } finally { root.deleteRecursively(); keys.deleteEntry(alias) }
    }
    @Test fun legacyTelegramFileMigratesOnlyForItsMatchingProviderAndAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "DEFAULT.Ghost.Test.Migration"
        val folder = "ghost-migration-test"
        val root = File(context.noBackupFilesDir, folder)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        root.deleteRecursively(); keys.deleteEntry(alias)
        try {
            val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
            val owner = "111".toByteArray()
            val name = MessageDigest.getInstance("SHA-256").digest(owner).joinToString("") { "%02x".format(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key); updateAAD(owner) }
            val json = """{"enabled":true,"contacts":[{"id":10,"typing":false,"recording":true,"status":true}],"baseline":[{"@type":"userPrivacySettingRuleAllowAll"}],"target":[10]}"""
            val original = byteArrayOf(1) + cipher.iv + cipher.doFinal(json.toByteArray())
            check(root.mkdirs())
            val legacy = File(root, "$name.v1").apply { writeBytes(original) }
            val store = SecureGhostStore(context, alias, folder)
            val account = TelegramIds.account(111)
            val other = account.copy(providerId = ProviderId("fixture"))
            assertEquals(GhostSaved(), store.loadSelection(other))
            assertEquals(GhostSaved(), store.loadSelection(TelegramIds.account(222)))
            val migrated = store.loadSelection(account)
            assertTrue(migrated.enabled)
            assertEquals(ContactPrivacy(typing = false, status = true), migrated.contacts.getValue(10))
            assertEquals(PrivacyPredicate.AllowAll, (migrated.journal.baseline?.single() as PrivacyRule.Other).predicate)
            assertEquals(setOf(10L), migrated.journal.target)
            assertArrayEquals(original, legacy.readBytes())
            assertEquals(1, root.listFiles()!!.count { it.extension == "v2" })
            assertEquals(migrated, SecureGhostStore(context, alias, folder).loadSelection(account))
        } finally { root.deleteRecursively(); keys.deleteEntry(alias) }
    }

    @Test fun scopedRecordsPersistWithoutLeakingContactKeysAcrossProviders() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "DEFAULT.Ghost.Test.Scoped"
        val folder = "ghost-scoped-test"
        val root = File(context.noBackupFilesDir, folder)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        root.deleteRecursively(); keys.deleteEntry(alias)
        try {
            val account = TelegramIds.account(111)
            val other = account.copy(providerId = ProviderId("fixture"))
            val contact = "sensitive-contact-key"
            val scope = GhostPolicyScope.Account(account)
            val policy = GhostPolicyRecord(GhostPolicy(uploading = true, readReporting = true, online = true, storyViews = true, mediaConsumption = true, mediaViewing = true),
                mapOf(contact to GhostPolicy(typing = false, readReporting = false, online = false, storyViews = false, mediaConsumption = false, mediaViewing = false,
                    contactEnabled = true, contactReadMode = GhostReadMode.Manually)))
            val store = SecureGhostStore(context, alias, folder)
            store.save(scope, policy)
            assertEquals(policy, SecureGhostStore(context, alias, folder).load(scope))
            assertEquals(GhostPolicyRecord(), store.load(GhostPolicyScope.Account(other)))
            assertEquals(GhostPolicyRecord(), store.load(GhostPolicyScope.Account(TelegramIds.account(222))))
            assertFalse(root.listFiles()!!.single().readBytes().toString(Charsets.ISO_8859_1).contains(contact))
        } finally { root.deleteRecursively(); keys.deleteEntry(alias) }
    }
    @Test fun encryptedPreferencesAndRecoveryJournalSurviveReopeningAndAreAccountBound() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = "ghost-persistence-test"
        val alias = "DEFAULT.Ghost.Test.Persistence"
        val root = File(context.noBackupFilesDir, folder)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        root.deleteRecursively(); keys.deleteEntry(alias)
        try {
            val store = SecureGhostStore(context, alias, folder)
            val original = listOf(PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleAllowAll\"}", predicate = PrivacyPredicate.AllowAll))
            val proposed = statusExceptions(original, setOf(1234567890123))
            val saved = GhostSaved(true, mapOf(1234567890123L to ContactPrivacy(status = true, readReporting = true, storyViews = true, mediaConsumption = false, mediaViewing = true,
                inheritedActivity = setOf(PrivacyCapability.Typing, PrivacyCapability.UploadActivity))),
                PrivacyJournal(original, null, emptySet(), PrivacyAttempt(original, proposed, setOf(1234567890123))))
            store.saveSelection(TelegramIds.account(111), saved)
            assertEquals(saved, SecureGhostStore(context, alias, folder).loadSelection(TelegramIds.account(111)))
            assertEquals(GhostSaved(), store.loadSelection(TelegramIds.account(222)))
            val encrypted = root.listFiles()!!.single().readBytes()
            assertFalse(String(encrypted, Charsets.ISO_8859_1).contains("1234567890123"))
            assertFalse(String(encrypted, Charsets.ISO_8859_1).contains("userPrivacySettingRule"))
            store.saveSelection(TelegramIds.account(222), GhostSaved())
            val files = root.listFiles()!!.toList()
            val first = files.first { it.readBytes().contentEquals(encrypted) }
            val second = files.first { it != first }
            second.writeBytes(encrypted)
            try { store.loadSelection(TelegramIds.account(222)); fail("Another account's ciphertext must not decrypt") } catch (_: javax.crypto.AEADBadTagException) {}
        } finally { root.deleteRecursively(); keys.deleteEntry(alias) }
    }
    @Test fun lostKeystoreKeyDoesNotSilentlyResetExistingPrivatePreferences() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = "ghost-key-loss-test"; val alias = "DEFAULT.Ghost.Test.KeyLoss"
        val root = File(context.noBackupFilesDir, folder)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        root.deleteRecursively(); keys.deleteEntry(alias)
        try {
            val store = SecureGhostStore(context, alias, folder)
            store.saveSelection(TelegramIds.account(111), GhostSaved(true, mapOf(10L to ContactPrivacy())))
            val before = root.listFiles()!!.single().readBytes()
            keys.deleteEntry(alias)
            try { store.loadSelection(TelegramIds.account(111)); fail("A missing key must be reported") } catch (_: IllegalStateException) {}
            try { store.saveSelection(TelegramIds.account(111), GhostSaved()); fail("Existing data must not be overwritten with a new key") } catch (_: IllegalStateException) {}
            assertArrayEquals(before, root.listFiles()!!.single().readBytes())
        } finally { root.deleteRecursively(); keys.deleteEntry(alias) }
    }
}

package com.vector.messenger

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.vector.core.profile.*
import com.vector.messenger.feature.antidelete.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Synthetic updates only. Separate database and preference namespace; never enables a real account. */
class AntiDeleteStoreTest {
    private class Fixture:AutoCloseable {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val prefix="archive-repair-${UUID.randomUUID()}"
        val root=File(base.cacheDir,prefix).apply {mkdirs()}
        val context=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=root
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("$prefix-$name",mode)
        }
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        private val profile=object:ProfileRepository {
            override val state=MutableStateFlow(ProfileState())
            override fun refresh()=Unit
        }
        val store=AntiDeleteStore(context,profile,scope)
        fun reopened()=AntiDeleteStore(context,profile,scope)
        fun enable(account:Long=77L,value:Boolean=true){AntiDeleteDisk(context).use {it.save(account,AntiDeleteOptions(enabled=value))}}
        suspend fun chat(id:Long=-100L,account:Long=77L,secret:Boolean=false,protected:Boolean=false) {
            store.rememberChat(account,JSONObject().put("id",id).put("has_protected_content",protected)
                .put("type",JSONObject().put("@type",if(secret)"chatTypeSecret" else "chatTypePrivate")))
        }
        override fun close(){scope.cancel();base.deleteSharedPreferences("$prefix-anti_delete_v1");check(root.canonicalPath.startsWith(base.cacheDir.canonicalPath+File.separator));root.deleteRecursively()}
    }
    private fun message(id:Long,chat:Long=-100L,text:String="Synthetic text")=JSONObject()
        .put("@type","message").put("id",id).put("chat_id",chat).put("date",1700000000L).put("is_outgoing",false)
        .put("sender_id",JSONObject().put("@type","messageSenderUser").put("user_id",55L))
        .put("content",JSONObject().put("@type","messageText").put("text",JSONObject().put("text",text).put("entities",JSONArray())))
    private fun received(raw:JSONObject)=JSONObject().put("@type","updateNewMessage").put("message",raw)
    private fun deleted(vararg ids:Long,cache:Boolean=false)=JSONObject().put("@type","updateDeleteMessages")
        .put("chat_id",-100L).put("message_ids",JSONArray(ids.toList())).put("is_permanent",true).put("from_cache",cache)

    @Test fun databaseInitializesAndEncryptedCopySurvivesReopening()=runBlocking {
        Fixture().use {f ->
            f.enable();f.chat()
            f.store.process(77,received(message(10)))
            AntiDeleteDisk(f.context).use {disk ->
                disk.db.rawQuery("SELECT payload,deleted FROM snapshots",null).use {
                    assertTrue(it.moveToFirst());assertEquals(0,it.getInt(1))
                    assertFalse(it.getBlob(0).toString(Charsets.UTF_8).contains("Synthetic text"))
                }
            }
            assertTrue(f.store.process(77,deleted(10,cache=true)).isEmpty())
            assertTrue(f.store.history(77,-100,0,Long.MAX_VALUE).isEmpty())
            val preserved=f.store.process(77,deleted(10)).single()
            assertTrue(preserved.localCopy);assertTrue(preserved.localHighlight)
            assertEquals("Synthetic text",preserved.text);assertEquals(55L,preserved.senderId)
            val reopened=f.reopened().history(77,-100,0,Long.MAX_VALUE).single()
            assertEquals(preserved,reopened)
            f.store.remove(77,-100,10)
            assertTrue(f.reopened().history(77,-100,0,Long.MAX_VALUE).isEmpty())
        }
    }
    @Test fun editsAndLocalDeletionStayIndependentOfRemoteBatchDeletion()=runBlocking {
        Fixture().use {f ->
            f.enable();f.chat()
            f.store.process(77,received(message(10)));f.store.process(77,received(message(20)))
            f.store.process(77,JSONObject().put("@type","updateMessageContent").put("chat_id",-100L).put("message_id",10L)
                .put("new_content",message(10,text="Edited fixture").getJSONObject("content")))
            f.store.localRequest(77,-100,listOf(20),null)
            val copies=f.store.process(77,deleted(10,20))
            assertEquals(listOf(10L),copies.map {it.id});assertEquals("Edited fixture",copies.single().text)
            assertEquals(listOf(10L),f.reopened().history(77,-100,0,Long.MAX_VALUE).map {it.id})
        }
    }
    @Test fun removingProtectionRequiresFreshChatPolicyBeforeCaptureResumes()=runBlocking {
        Fixture().use {f ->
            f.enable(); f.chat()
            f.store.process(77,received(message(10)))
            fun protection(value:Boolean)=JSONObject().put("@type","updateChatHasProtectedContent")
                .put("chat_id",-100L).put("has_protected_content",value)
            f.store.process(77,protection(true))
            assertFalse(f.store.needsChat(77,-100))
            assertTrue(f.store.process(77,deleted(10)).isEmpty())
            f.store.process(77,protection(false))
            assertTrue(f.store.needsChat(77,-100))
            // Unknown policy is not permission to archive.
            f.store.process(77,received(message(20)))
            assertTrue(f.store.process(77,deleted(20)).isEmpty())
            f.chat(secret=true)
            f.store.process(77,received(message(30)))
            assertTrue(f.store.process(77,deleted(30)).isEmpty())
            f.store.process(77,protection(false))
            assertTrue(f.store.needsChat(77,-100))
            f.chat()
            f.store.process(77,received(message(40)))
            assertEquals(40L,f.store.process(77,deleted(40)).single().id)
        }
    }
    @Test fun captureIsAccountScopedOptInAndExcludesProtectedExpiringAndSecretContent()=runBlocking {
        Fixture().use {f ->
            f.chat();f.store.process(77,received(message(1)))
            f.enable();f.chat(-200,secret=true);f.chat(-300,protected=true)
            f.store.process(77,received(message(2).put("auto_delete_in",60)))
            f.store.process(77,received(message(3,-200)))
            f.store.process(77,received(message(4,-300)))
            f.store.process(77,received(message(5).put("is_outgoing",true)))
            assertTrue(f.store.process(77,deleted(1,2,5)).isEmpty())
            val chat=JSONObject().put("id",-100L).put("type",JSONObject().put("@type","chatTypePrivate"))
                .put("last_message",message(6))
            f.store.process(77,JSONObject().put("@type","updateNewChat").put("chat",chat))
            assertEquals(6L,f.store.process(77,deleted(6)).single().id)
            assertTrue(f.store.history(88,-100,0,Long.MAX_VALUE).isEmpty())
            f.enable(value=false);f.store.process(77,received(message(7)))
            assertTrue(f.store.process(77,deleted(7)).isEmpty())
            assertTrue(f.store.history(77,-100,0,Long.MAX_VALUE).isEmpty())
            AntiDeleteDisk(f.context).use {disk ->disk.db.rawQuery("SELECT COUNT(*) FROM snapshots",null).use {it.moveToFirst();assertEquals(0,it.getInt(0))}}
        }
    }
}

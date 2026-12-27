package com.venusta.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(tableName = "assistant_conversations", indices = [Index("updatedAtMillis")])
data class AssistantConversationEntity(
    @PrimaryKey val id: String,
    val titleCiphertext: String,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val closedAtMillis: Long? = null
)

@Entity(
    tableName = "assistant_messages",
    indices = [Index(value = ["conversationId", "createdAtMillis"]), Index(value = ["requestId"], unique = true)]
)
data class AssistantMessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String,
    val contentCiphertext: String,
    val deliveryState: String,
    val requestId: String? = null,
    val createdAtMillis: Long,
    /** The ledger record this message saved, as "KIND:id", so the chat can show and edit it later. */
    val savedRecord: String? = null,
    /** What Undo puts back for this message's change, encrypted; kept until the chat is cleared. */
    val undoCiphertext: String? = null,
    /** The chart this message shows, encrypted. */
    val chartCiphertext: String? = null
)

@Dao
interface AssistantDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun saveConversation(value: AssistantConversationEntity)

    @Query("SELECT * FROM assistant_conversations WHERE closedAtMillis IS NULL ORDER BY updatedAtMillis DESC LIMIT 1")
    fun latestOpenConversation(): AssistantConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun saveMessage(value: AssistantMessageEntity)

    @Query("UPDATE assistant_messages SET undoCiphertext = :undoCiphertext WHERE id = :id")
    fun updateUndo(id: String, undoCiphertext: String)

    @Query("SELECT * FROM assistant_messages WHERE conversationId = :conversationId ORDER BY createdAtMillis ASC")
    fun messages(conversationId: String): List<AssistantMessageEntity>

    @Query("UPDATE assistant_conversations SET closedAtMillis = :closedAt, updatedAtMillis = :closedAt WHERE id = :conversationId")
    fun closeConversation(conversationId: String, closedAt: Long)

    @Query("DELETE FROM assistant_messages WHERE conversationId = :conversationId")
    fun deleteMessages(conversationId: String)
}

data class StoredAssistantMessage(val id: String, val role: String, val content: String, val state: String, val createdAtMillis: Long, val savedRecord: String? = null, val undo: String? = null, val chart: String? = null)

class AssistantLocalStore(context: Context) {
    private val database = FinanceDatabase.get(context)
    private val dao = database.assistant()
    private val cipher = LocalCipher()

    fun openConversation(id: String, title: String, now: Long) {
        dao.saveConversation(AssistantConversationEntity(id, cipher.encrypt(title.take(120)), now, now))
    }

    fun latestConversationId(): String? = dao.latestOpenConversation()?.id

    fun saveMessage(id: String, conversationId: String, role: String, content: String, state: String, requestId: String?, now: Long, savedRecord: String? = null, undo: String? = null, chart: String? = null) {
        dao.saveMessage(AssistantMessageEntity(id, conversationId, role, cipher.encrypt(content.take(20_000)), state, requestId, now, savedRecord, undo?.let(cipher::encrypt), chart?.let(cipher::encrypt)))
        dao.latestOpenConversation()?.takeIf { it.id == conversationId }?.let { dao.saveConversation(it.copy(updatedAtMillis = now)) }
    }

    fun messages(conversationId: String): List<StoredAssistantMessage> = dao.messages(conversationId).map {
        StoredAssistantMessage(it.id, it.role, cipher.decrypt(it.contentCiphertext), it.deliveryState, it.createdAtMillis, it.savedRecord,
            it.undoCiphertext?.let(::readable), it.chartCiphertext?.let(::readable))
    }

    private fun readable(ciphertext: String): String? = runCatching { cipher.decrypt(ciphertext) }.getOrNull()

    /** Marks a message's change as undone, so its Undo button turns into "Undone". */
    fun saveUndo(messageId: String, undo: String) = dao.updateUndo(messageId, cipher.encrypt(undo))

    fun closeAndClear(conversationId: String, now: Long) {
        database.runInTransaction {
            dao.deleteMessages(conversationId)
            dao.closeConversation(conversationId, now)
        }
    }
}

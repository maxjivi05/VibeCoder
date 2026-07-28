package com.coding.assistant.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY timestamp_ms ASC")
    fun getMessages(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY timestamp_ms ASC")
    suspend fun getMessagesOnce(sessionId: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<ChatMessageEntity>)

    @Query("DELETE FROM chat_messages WHERE session_id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Query("DELETE FROM chat_messages WHERE timestamp_ms < :beforeMs")
    suspend fun deleteOlderThan(beforeMs: Long)

    @Query("SELECT SUM(token_count) FROM chat_messages WHERE session_id = :sessionId")
    suspend fun totalTokens(sessionId: String): Int?
}

@Dao
interface ToolLogDao {
    @Query("SELECT * FROM tool_logs WHERE session_id = :sessionId ORDER BY timestamp_ms ASC")
    fun getLogs(sessionId: String): Flow<List<ToolLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: ToolLogEntity): Long

    @Query("DELETE FROM tool_logs WHERE session_id = :sessionId")
    suspend fun deleteSession(sessionId: String)
}

@Dao
interface ContextSnapshotDao {
    @Query("SELECT * FROM context_snapshots WHERE session_id = :sessionId ORDER BY timestamp_ms DESC LIMIT 1")
    suspend fun getLatestSnapshot(sessionId: String): ContextSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(snapshot: ContextSnapshotEntity): Long

    @Query("SELECT * FROM context_snapshots WHERE session_id = :sessionId ORDER BY timestamp_ms ASC")
    fun getSnapshots(sessionId: String): Flow<List<ContextSnapshotEntity>>

    @Query("DELETE FROM context_snapshots WHERE session_id = :sessionId")
    suspend fun deleteSession(sessionId: String)
}

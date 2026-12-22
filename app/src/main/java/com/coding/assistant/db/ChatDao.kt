package com.coding.assistant.db

import androidx.room.*

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY timestamp_ms ASC, id ASC")
    suspend fun getMessagesOnce(sessionId: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessageEntity): Long

    @Query("DELETE FROM chat_messages WHERE session_id = :sessionId")
    suspend fun deleteSession(sessionId: String)
}

@Dao
interface ToolLogDao {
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

    @Query("DELETE FROM context_snapshots WHERE session_id = :sessionId")
    suspend fun deleteSession(sessionId: String)
}

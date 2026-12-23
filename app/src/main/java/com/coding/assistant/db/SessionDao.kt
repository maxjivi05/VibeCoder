package com.coding.assistant.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY last_active_ms DESC")
    fun getAllSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE session_id = :sessionId")
    suspend fun getSession(sessionId: String): SessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: SessionEntity)

    @Query("UPDATE sessions SET status = :status WHERE session_id = :sessionId")
    suspend fun setStatus(sessionId: String, status: String)

    @Query("UPDATE sessions SET last_active_ms = :now WHERE session_id = :sessionId")
    suspend fun touch(sessionId: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE sessions SET linked_workspace = :name, workspace_path = :path WHERE session_id = :sessionId")
    suspend fun setWorkspace(sessionId: String, name: String, path: String)

    @Query("UPDATE sessions SET display_name = :name WHERE session_id = :sessionId")
    suspend fun rename(sessionId: String, name: String)

    @Query("UPDATE sessions SET task_memory = :memory WHERE session_id = :sessionId")
    suspend fun setTaskMemory(sessionId: String, memory: String)

    @Query("UPDATE sessions SET message_count = :count, last_active_ms = :now WHERE session_id = :sessionId")
    suspend fun setMessageCount(sessionId: String, count: Int, now: Long = System.currentTimeMillis())

    @Query("SELECT * FROM sessions WHERE status = 'active' ORDER BY last_active_ms DESC LIMIT 1")
    suspend fun getLatestActiveSession(): SessionEntity?

    @Delete
    suspend fun delete(session: SessionEntity)

    @Query("DELETE FROM sessions WHERE session_id = :sessionId")
    suspend fun deleteById(sessionId: String)
}

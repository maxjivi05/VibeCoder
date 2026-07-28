package com.coding.assistant.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY last_active_ms DESC")
    fun getAllSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY last_active_ms DESC")
    suspend fun getAllSessionsOnce(): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE session_id = :sessionId")
    suspend fun getSession(sessionId: String): SessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: SessionEntity)

    @Query("UPDATE sessions SET status = :status WHERE session_id = :sessionId")
    suspend fun setStatus(sessionId: String, status: String)

    @Query("UPDATE sessions SET last_active_ms = :now WHERE session_id = :sessionId")
    suspend fun touch(sessionId: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE sessions SET linked_workspace = :workspace WHERE session_id = :sessionId")
    suspend fun setWorkspace(sessionId: String, workspace: String)

    @Query("SELECT * FROM sessions WHERE status = 'active' ORDER BY last_active_ms DESC LIMIT 1")
    suspend fun getLatestActiveSession(): SessionEntity?

    @Delete
    suspend fun delete(session: SessionEntity)

    @Query("DELETE FROM sessions WHERE session_id = :sessionId")
    suspend fun deleteById(sessionId: String)
}

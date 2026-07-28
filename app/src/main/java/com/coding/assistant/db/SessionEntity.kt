package com.coding.assistant.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey
    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    @ColumnInfo(name = "status")
    val status: String = "active", // active, archived

    @ColumnInfo(name = "message_count")
    val messageCount: Int = 0,

    @ColumnInfo(name = "created_ms")
    val createdMs: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "last_active_ms")
    val lastActiveMs: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "linked_workspace", defaultValue = "")
    val linkedWorkspace: String = "",
)

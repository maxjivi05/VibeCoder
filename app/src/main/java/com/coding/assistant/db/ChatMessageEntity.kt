package com.coding.assistant.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "role")
    val role: String,

    @ColumnInfo(name = "content")
    val content: String,

    @ColumnInfo(name = "tool_calls_json")
    val toolCallsJson: String? = null,

    @ColumnInfo(name = "tool_result")
    val toolResult: String? = null,

    @ColumnInfo(name = "token_count")
    val tokenCount: Int = 0,

    @ColumnInfo(name = "timestamp_ms")
    val timestampMs: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "sources", defaultValue = "")
    val sources: String = "",

    @ColumnInfo(name = "media_paths", defaultValue = "")
    val mediaPaths: String = "",
)

@Entity(tableName = "tool_logs")
data class ToolLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "tool_name")
    val toolName: String,

    @ColumnInfo(name = "arguments_json")
    val argumentsJson: String,

    @ColumnInfo(name = "result_text")
    val resultText: String,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Long,

    @ColumnInfo(name = "success")
    val success: Boolean,

    @ColumnInfo(name = "timestamp_ms")
    val timestampMs: Long = System.currentTimeMillis(),
)

@Entity(tableName = "context_snapshots")
data class ContextSnapshotEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "compressed_summary")
    val compressedSummary: String,

    @ColumnInfo(name = "messages_evicted")
    val messagesEvicted: Int,

    @ColumnInfo(name = "tokens_before")
    val tokensBefore: Int,

    @ColumnInfo(name = "tokens_after")
    val tokensAfter: Int,

    @ColumnInfo(name = "utilization_before")
    val utilizationBefore: Float,

    @ColumnInfo(name = "timestamp_ms")
    val timestampMs: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "covers_until_ms", defaultValue = "0")
    val coversUntilMs: Long = 0,
)

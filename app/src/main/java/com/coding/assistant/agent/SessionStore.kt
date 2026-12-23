package com.coding.assistant.agent

import android.util.Log
import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.FunctionCall
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.db.AppDatabase
import com.coding.assistant.db.ChatMessageEntity
import com.coding.assistant.db.ContextSnapshotEntity
import com.coding.assistant.db.SessionEntity
import com.coding.assistant.db.ToolLogEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

class SessionStore(private val db: AppDatabase, private val mediaDirs: List<File> = emptyList()) {
    private val json = Json { ignoreUnknownKeys = true }
    private val callsSerializer = ListSerializer(FunctionCall.serializer())

    data class Loaded(val messages: List<ChatMessage>, val summary: String?, val coveredUntil: Long)

    val sessions: Flow<List<SessionEntity>> = db.sessionDao().getAllSessions()

    private suspend fun <T> guarded(what: String, fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("SessionStore", "$what failed", e)
        fallback
    }

    suspend fun find(id: String): SessionEntity? = guarded("find", null) { db.sessionDao().getSession(id) }

    suspend fun latest(): SessionEntity? = guarded("latest", null) { db.sessionDao().getLatestActiveSession() }

    suspend fun create(session: SessionEntity) = guarded("create", Unit) {
        if (db.sessionDao().getSession(session.sessionId) == null) db.sessionDao().upsert(session)
    }

    suspend fun rename(id: String, name: String) = guarded("rename", Unit) { db.sessionDao().rename(id, name) }

    suspend fun setActive(id: String, active: Boolean) = guarded("status", Unit) {
        db.sessionDao().setStatus(id, if (active) "active" else "archived")
        if (active) db.sessionDao().touch(id)
    }

    suspend fun delete(id: String) = guarded("delete", Unit) {
        clear(id)
        db.sessionDao().deleteById(id)
    }

    private suspend fun deleteMedia(id: String) = db.chatDao().getMessagesOnce(id)
        .flatMap { it.mediaPaths.lines() }
        .filter { it.isNotBlank() }
        .map(::File)
        .filter { it.isFile && it.canonicalFile.parentFile in mediaDirs.map(File::getCanonicalFile) }
        .forEach { it.delete() }

    suspend fun clear(id: String) = guarded("clear", Unit) {
        deleteMedia(id)
        db.chatDao().deleteSession(id)
        db.toolLogDao().deleteSession(id)
        db.contextSnapshotDao().deleteSession(id)
        db.sessionDao().setTaskMemory(id, "")
        db.sessionDao().setMessageCount(id, 0)
    }

    suspend fun setWorkspace(id: String, name: String, path: String) =
        guarded("workspace", Unit) { db.sessionDao().setWorkspace(id, name, path) }

    suspend fun setMemory(id: String, memory: TaskMemory) =
        guarded("memory", Unit) { db.sessionDao().setTaskMemory(id, if (memory.isEmpty) "" else memory.encode()) }

    suspend fun setMessageCount(id: String, count: Int) =
        guarded("count", Unit) { db.sessionDao().setMessageCount(id, count) }

    suspend fun save(id: String, message: ChatMessage) = guarded("message", Unit) {
        db.chatDao().insertMessage(
            ChatMessageEntity(
                sessionId = id,
                role = if (message.role == MessageRole.USER && !message.uiVisible) NOTE else message.role.name,
                content = message.content,
                toolCallsJson = message.toolCalls.takeIf { it.isNotEmpty() }?.let { json.encodeToString(callsSerializer, it) },
                toolResult = message.toolResult,
                tokenCount = message.tokenCount,
                timestampMs = message.timestamp,
                sources = message.sources.joinToString("\n"),
                mediaPaths = message.mediaPaths.joinToString("\n"),
            ),
        )
        Unit
    }

    suspend fun saveSnapshot(snapshot: ContextSnapshotEntity) =
        guarded("snapshot", Unit) { db.contextSnapshotDao().insert(snapshot); Unit }

    suspend fun saveToolLog(log: ToolLogEntity) = guarded("tool log", Unit) { db.toolLogDao().insert(log); Unit }

    suspend fun load(id: String): Loaded = guarded("load", Loaded(emptyList(), null, 0)) {
        val messages = db.chatDao().getMessagesOnce(id).mapNotNull(::toMessage)
        val snapshot = db.contextSnapshotDao().getLatestSnapshot(id)?.takeIf { it.coversUntilMs > 0 }
        Loaded(messages, snapshot?.compressedSummary, snapshot?.coversUntilMs ?: 0)
    }

    private fun toMessage(row: ChatMessageEntity): ChatMessage? {
        val role = if (row.role == NOTE) MessageRole.USER else MessageRole.entries.firstOrNull { it.name == row.role }
        if (role == null || role == MessageRole.SYSTEM) return null
        val calls = row.toolCallsJson?.let { runCatching { json.decodeFromString(callsSerializer, it) }.getOrNull() }
        return ChatMessage(
            role = role,
            content = row.content,
            toolCalls = calls.orEmpty(),
            toolResult = row.toolResult,
            timestamp = row.timestampMs,
            uiVisible = row.role != NOTE && role != MessageRole.TOOL && row.content.isNotBlank(),
            mediaPaths = row.mediaPaths.lines().filter { it.isNotBlank() },
            sources = row.sources.lines().filter { it.isNotBlank() },
        )
    }

    private companion object {
        const val NOTE = "NOTE"
    }
}

package com.coding.assistant.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong

data class ChatMessage(
    val id: Long = nextId.incrementAndGet(),
    val role: MessageRole,
    val content: String,
    val toolCalls: List<FunctionCall> = emptyList(),
    val toolResult: String? = null,
    val tokenCount: Int = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val uiVisible: Boolean = true,
    val mediaPaths: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
) {
    private companion object {
        val nextId = AtomicLong()
    }
}

enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL }

@Serializable
data class FunctionCall(
    val id: String,
    val name: String,
    val arguments: String,
)

class ChatSession(
    private val engine: PromptEngine,
    contextWindow: Int = 4096,
) {
    var contextWindow: Int = contextWindow
        @Synchronized set

    val maxMessageChars: Int
        get() = (contextWindow / 4 * CHARS_PER_TOKEN).coerceIn(3_000, 12_000)

    private val _messages = mutableListOf<ChatMessage>()
    private val transcript = mutableListOf<ChatMessage>()
    private var lastTimestamp = 0L
    @Volatile var taskState: () -> String = { "" }
    private val _messagesState = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messagesState

    private var toolDescriptions: String = ""
    private var workspaceContext: String = ""
    private var hasGitHubToken: Boolean = false
    private var userInstructions: String = ""

    init {
        upsertSystemMessage()
    }

    private fun rebuild() {
        upsertSystemMessage()
    }

    @Synchronized
    fun setWorkspaceContext(projectMap: String) {
        if (projectMap == workspaceContext) return
        workspaceContext = projectMap
        rebuild()
    }

    @Synchronized
    fun setGitHubContext(hasToken: Boolean) {
        if (hasToken == hasGitHubToken) return
        hasGitHubToken = hasToken
        rebuild()
    }

    @Synchronized
    fun updateToolDescriptions(descriptions: String) {
        toolDescriptions = descriptions
        rebuild()
    }

    @Synchronized
    fun setUserInstructions(text: String) {
        val t = text.trim()
        if (t == userInstructions) return
        userInstructions = t
        rebuild()
    }

    private fun upsertSystemMessage() {
        val systemIdx = _messages.indexOfFirst { it.role == MessageRole.SYSTEM }
        val systemPrompt = SystemPrompt.build(
            toolDescriptions, workspaceContext, userInstructions, hasGitHubToken,
        )
        val sysMsg = ChatMessage(role = MessageRole.SYSTEM, content = systemPrompt, tokenCount = countTokens(systemPrompt))
        if (systemIdx != -1) {
            _messages[systemIdx] = sysMsg
        } else {
            _messages.add(0, sysMsg)
        }
        emitState()
    }

    private fun nextTimestamp(): Long =
        maxOf(System.currentTimeMillis(), lastTimestamp + 1).also { lastTimestamp = it }

    private fun append(message: ChatMessage): ChatMessage {
        val counted = message.copy(tokenCount = tokensOf(message))
        _messages.add(counted)
        if (counted.uiVisible) transcript.add(counted)
        emitState()
        return counted
    }

    private fun tokensOf(message: ChatMessage): Int =
        countTokens(message.content) + message.mediaPaths.size * MEDIA_TOKENS +
            message.toolCalls.sumOf { countTokens(it.arguments) + 20 }

    @Synchronized
    fun recountTokens() {
        for (i in _messages.indices) _messages[i] = _messages[i].copy(tokenCount = tokensOf(_messages[i]))
    }

    @Synchronized
    fun addUserMessage(content: String, mediaPaths: List<String> = emptyList()): ChatMessage = append(
        ChatMessage(role = MessageRole.USER, content = content, mediaPaths = mediaPaths, timestamp = nextTimestamp()),
    )

    @Synchronized
    fun addNote(content: String): ChatMessage = append(
        ChatMessage(role = MessageRole.USER, content = content, uiVisible = false, timestamp = nextTimestamp()),
    )

    @Synchronized
    fun collectMediaPaths(): List<String> =
        _messages.lastOrNull { it.role == MessageRole.USER }?.mediaPaths.orEmpty()

    private fun currentTurnIndex(): Int = _messages.indexOfLast { it.role == MessageRole.USER }

    @Synchronized
    fun addAssistantMessage(
        content: String,
        calls: List<FunctionCall> = emptyList(),
        sources: List<String> = emptyList(),
    ): ChatMessage = append(
        ChatMessage(
            role = MessageRole.ASSISTANT, content = content, toolCalls = calls, sources = sources,
            uiVisible = content.isNotBlank(), timestamp = nextTimestamp(),
        ),
    )

    @Synchronized
    fun addToolResult(callId: String, result: String): ChatMessage {
        val capped = if (result.length > maxMessageChars) {
            result.take(maxMessageChars * 2 / 3) + "\n...(middle of the result removed to fit context)...\n" +
                result.takeLast(maxMessageChars / 3)
        } else result
        return append(
            ChatMessage(
                role = MessageRole.TOOL, content = capped, toolResult = capped, uiVisible = false,
                timestamp = nextTimestamp(),
            ),
        )
    }

    @Synchronized
    fun replaceHistory(messages: List<ChatMessage>) {
        _messages.clear()
        _messages.addAll(messages)
        upsertSystemMessage()
    }

    @Synchronized
    fun restore(messages: List<ChatMessage>, summary: ChatMessage? = null, coveredUntil: Long = 0L) {
        _messages.clear()
        transcript.clear()
        summary?.let { _messages.add(it.copy(tokenCount = tokensOf(it))) }
        messages.filter { it.timestamp > coveredUntil }.mapTo(_messages) { it.copy(tokenCount = tokensOf(it)) }
        messages.filterTo(transcript) { it.uiVisible }
        lastTimestamp = messages.maxOfOrNull { it.timestamp } ?: 0L
        upsertSystemMessage()
    }

    @Synchronized
    fun getHistory(): List<ChatMessage> = _messages.toList()

    @Synchronized
    fun systemTokenCount(): Int =
        _messages.firstOrNull { it.role == MessageRole.SYSTEM }?.let { countTokens(it.content) } ?: 0

    @Synchronized
    fun promptTokens(): Int = _messages.sumOf { it.tokenCount + TURN_OVERHEAD } + countTokens(taskState())

    @Synchronized
    fun ensureFitsContext(maxPromptTokens: Int) {
        var changed = false
        while (promptTokens() > maxPromptTokens) {
            val idx = _messages.indexOfFirst { it.role != MessageRole.SYSTEM }
            if (idx == -1 || idx >= currentTurnIndex()) break
            _messages.removeAt(idx)
            changed = true
        }
        while (true) {
            val idx = _messages.indexOfFirst { it.role != MessageRole.SYSTEM }
            if (idx == -1 || idx >= currentTurnIndex() || _messages[idx].role == MessageRole.USER) break
            _messages.removeAt(idx)
            changed = true
        }
        if (shrinkCurrentTurn(maxPromptTokens)) changed = true
        if (changed) emitState()
    }

    private fun shrinkCurrentTurn(maxPromptTokens: Int): Boolean {
        var changed = false
        for (idx in _messages.indices.drop(currentTurnIndex() + 1).dropLast(2)) {
            if (promptTokens() <= maxPromptTokens) break
            val msg = _messages[idx]
            val shrunk = when {
                msg.role == MessageRole.TOOL && msg.content != TRIMMED_RESULT ->
                    msg.copy(content = TRIMMED_RESULT, toolResult = TRIMMED_RESULT)
                msg.toolCalls.any { it.arguments.length > TRIMMED_ARGS_AT } ->
                    msg.copy(toolCalls = msg.toolCalls.map { call ->
                        if (call.arguments.length > TRIMMED_ARGS_AT) call.copy(arguments = TRIMMED_ARGS) else call
                    })
                else -> continue
            }
            _messages[idx] = shrunk.copy(tokenCount = tokensOf(shrunk))
            changed = true
        }
        return changed
    }

    @Synchronized
    fun getContextUtilization(): Float = promptTokens().toFloat() / contextWindow

    @Synchronized
    fun buildPrompt(): String {
        val currentTurn = currentTurnIndex()
        val roles = mutableListOf<String>()
        val contents = mutableListOf<String>()

        fun push(role: String, content: String) {
            if (content.isBlank()) return
            if (roles.lastOrNull() == role) {
                contents[contents.lastIndex] = contents.last() + "\n\n" + content
            } else {
                roles.add(role)
                contents.add(content)
            }
        }

        for ((i, msg) in _messages.withIndex()) {
            when (msg.role) {
                MessageRole.SYSTEM -> push("system", msg.content)
                MessageRole.USER -> push("user", userContent(msg, i == currentTurn))
                MessageRole.ASSISTANT -> push("assistant", assistantContent(msg))
                MessageRole.TOOL -> push("user", "TOOL RESULT:\n${msg.toolResult ?: msg.content}")
            }
        }
        push("user", taskState())
        return render(roles, contents)
    }

    fun render(roles: List<String>, contents: List<String>): String =
        ChatTemplates.render(engine.architecture, roles, contents, engine::applyChatTemplate)

    private fun userContent(msg: ChatMessage, isCurrentTurn: Boolean): String {
        if (msg.mediaPaths.isEmpty()) return msg.content
        if (!isCurrentTurn) {
            return "[${msg.mediaPaths.size} attachment(s) from an earlier turn]\n${msg.content}"
        }
        val markers = msg.mediaPaths.joinToString("") { "${ChatTemplates.MEDIA_MARKER}\n" }
        return markers + msg.content
    }

    private fun assistantContent(msg: ChatMessage): String {
        if (msg.toolCalls.isEmpty()) return msg.content
        val calls = msg.toolCalls.joinToString("\n") { call ->
            """{"function": "${call.name}", "args": ${call.arguments.ifBlank { "{}" }}}"""
        }
        return if (msg.content.isBlank()) calls else "${msg.content}\n$calls"
    }

    @Synchronized
    fun reset() {
        _messages.clear()
        transcript.clear()
        upsertSystemMessage()
    }

    fun countTokens(text: String): Int = engine.countTokens(text)

    private fun emitState() {
        _messagesState.value = transcript.toList()
    }

    private companion object {
        const val CHARS_PER_TOKEN = 3
        const val TURN_OVERHEAD = 6
        const val MEDIA_TOKENS = 300
        const val TRIMMED_RESULT = "(older tool output removed to free context; call the tool again if needed)"
        const val TRIMMED_ARGS = "{\"note\": \"arguments removed to free context\"}"
        const val TRIMMED_ARGS_AT = 400
    }
}

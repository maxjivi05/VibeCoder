package com.coding.assistant.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
    @Volatile var notices: List<String> = emptyList()
    @Volatile var stoppedMark: String = ""
    private val _messagesState = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messagesState

    private var toolDescriptions: String = ""
    private var toolSchemas: String = ""
    private var toolSchemaTokens = 0
    private var unsupportedModel: String? = null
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
    fun updateTools(descriptions: String, schemas: String) {
        toolDescriptions = descriptions
        toolSchemas = schemas
        toolSchemaTokens = if (usesModelTools()) countTokens(schemas) else 0
        rebuild()
    }

    private fun usesModelTools(): Boolean =
        toolSchemas.isNotEmpty() && engine.supportsTools && unsupportedModel != engine.architecture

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
            toolDescriptions.takeUnless { usesModelTools() }, workspaceContext, userInstructions, hasGitHubToken, contextWindow,
            createsMedia = "create_media" in toolDescriptions,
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
        _messages.getOrNull(currentTurnIndex())?.mediaPaths.orEmpty()

    private fun currentTurnIndex(): Int = _messages.indexOfLast { it.role == MessageRole.USER && it.uiVisible }
        .takeIf { it >= 0 } ?: _messages.indexOfLast { it.role == MessageRole.USER }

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
    fun shortenResult(message: ChatMessage, text: String) {
        val at = _messages.indexOfLast { it.id == message.id }
        if (at == -1) return
        val shorter = message.copy(content = text, toolResult = text)
        _messages[at] = shorter.copy(tokenCount = tokensOf(shorter))
    }

    @Synchronized
    fun replaceHistory(messages: List<ChatMessage>) {
        _messages.clear()
        _messages.addAll(messages)
        upsertSystemMessage()
    }

    @Synchronized
    fun restore(messages: List<ChatMessage>, summary: ChatMessage? = null, coveredUntil: Long = 0L) {
        unsupportedModel = null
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
        _messages.firstOrNull { it.role == MessageRole.SYSTEM }?.let { countTokens(it.content) + toolSchemaTokens } ?: 0

    @Synchronized
    fun promptTokens(): Int = _messages.sumOf { it.tokenCount + TURN_OVERHEAD } + countTokens(taskState()) + toolSchemaTokens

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
        if (promptTokens() <= maxPromptTokens) return false
        val target = maxPromptTokens * TRIM_TO_PERCENT / 100
        var changed = false
        for (idx in _messages.indices.drop(currentTurnIndex() + 1).dropLast(2)) {
            if (promptTokens() <= target) break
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
    fun buildPrompt(note: String = "", think: Boolean = true, replyStart: String = ""): String {
        val prompt = promptFor(note, think)
        return if (replyStart.isEmpty()) prompt else prompt + ChatTemplates.answerStart(engine.architecture) + replyStart
    }

    private fun promptFor(note: String, think: Boolean): String {
        val ending = listOf(taskState(), note).filter { it.isNotBlank() }.joinToString("\n\n")
        if (usesModelTools()) {
            engine.prepareChat(modelMessages(ending).toString(), toolSchemas, think)?.let { return it }
            unsupportedModel = engine.architecture
            toolSchemaTokens = 0
            upsertSystemMessage()
        }
        return buildTextPrompt(ending, think)
    }

    private fun modelMessages(ending: String): JsonArray {
        val currentTurn = currentTurnIndex()
        val out = mutableListOf<Turn>()
        val waiting = ArrayDeque<FunctionCall>()

        fun push(role: String, content: String) {
            if (content.isBlank()) return
            val last = out.lastOrNull()
            if (last?.role == role && last.calls.isEmpty()) out[out.lastIndex] = last.copy(content = "${last.content}\n\n$content")
            else out += Turn(role, content)
        }

        for ((i, msg) in _messages.withIndex()) {
            if (msg.role != MessageRole.TOOL) {
                waiting.forEach { out += Turn("tool", NOT_RUN, answers = it) }
                waiting.clear()
            }
            when (msg.role) {
                MessageRole.SYSTEM -> push("system", msg.content)
                MessageRole.USER -> push("user", userContent(msg, i == currentTurn))
                MessageRole.ASSISTANT -> when {
                    isNotice(msg) -> Unit
                    msg.toolCalls.isEmpty() -> push("assistant", withoutMark(msg.content))
                    else -> {
                        val calls = msg.toolCalls.mapIndexed { n, call -> call.copy(id = callId(i, n)) }
                        waiting += calls
                        out += Turn("assistant", msg.content, calls)
                    }
                }
                MessageRole.TOOL -> {
                    val result = msg.toolResult ?: msg.content
                    val call = waiting.removeFirstOrNull()
                    if (call == null) push("user", "$TOOL_RESULT$result") else out += Turn("tool", result, answers = call)
                }
            }
        }
        if (ending.isNotEmpty()) {
            val last = out.lastOrNull()
            if (last == null || last.role !in listOf("user", "tool")) push("user", ending)
            else out[out.lastIndex] = last.copy(content = "${last.content}\n\n$ending")
        }
        return JsonArray(out.map { it.toJson() })
    }

    private fun callId(message: Int, call: Int): String = "call%05d".format(message * 10 + call)

    private fun isNotice(msg: ChatMessage): Boolean =
        msg.role == MessageRole.ASSISTANT && notices.any { msg.content.startsWith(it) }

    private fun withoutMark(text: String): String =
        if (stoppedMark.isEmpty()) text else text.removeSuffix(stoppedMark).trimEnd()

    private data class Turn(
        val role: String,
        val content: String,
        val calls: List<FunctionCall> = emptyList(),
        val answers: FunctionCall? = null,
    ) {
        fun toJson(): JsonObject = buildJsonObject {
            put("role", role)
            put("content", content)
            if (calls.isNotEmpty()) {
                putJsonArray("tool_calls") {
                    calls.forEach { call ->
                        addJsonObject {
                            put("id", call.id)
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", call.name)
                                put("arguments", validArguments(call.arguments))
                            }
                        }
                    }
                }
            }
            answers?.let {
                put("tool_call_id", it.id)
                put("name", it.name)
            }
        }

        private fun validArguments(text: String): String =
            text.takeIf { runCatching { Json.parseToJsonElement(it) is JsonObject }.getOrDefault(false) } ?: "{}"
    }

    private fun buildTextPrompt(ending: String, think: Boolean): String {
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
                MessageRole.ASSISTANT -> if (!isNotice(msg)) push("assistant", withoutMark(assistantContent(msg)))
                MessageRole.TOOL -> push("user", "$TOOL_RESULT${msg.toolResult ?: msg.content}")
            }
        }
        push("user", ending)
        return render(roles, contents, think)
    }

    fun render(roles: List<String>, contents: List<String>, think: Boolean): String =
        engine.prepareChat(JsonArray(roles.zip(contents) { role, content -> Turn(role, content).toJson() }).toString(), "", think)
            ?: ChatTemplates.render(engine.architecture, roles, contents, engine::applyChatTemplate)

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
        unsupportedModel = null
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
        const val TOOL_RESULT = "TOOL RESULT:\n"
        const val MEDIA_TOKENS = 300
        const val TRIM_TO_PERCENT = 75
        const val NOT_RUN = "(stopped before this ran)"
        const val TRIMMED_RESULT = "(older tool output removed to free context; call the tool again if needed)"
        const val TRIMMED_ARGS = "{\"note\": \"arguments removed to free context\"}"
        const val TRIMMED_ARGS_AT = 400
    }
}

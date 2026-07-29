package com.coding.assistant.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

data class ChatMessage(
    val role: MessageRole,
    val content: String,
    val toolCalls: List<FunctionCall> = emptyList(),
    val toolResult: String? = null,
    val tokenCount: Int = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val uiVisible: Boolean = true,
    val mediaPaths: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
)

enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL }

@Serializable
data class FunctionCall(
    val id: String,
    val name: String,
    val arguments: String,
)

data class GenerationStats(
    val promptTokens: Int = 0,
    val generatedTokens: Int = 0,
    val totalContextTokens: Int = 0,
    val contextUtilization: Float = 0f,
)

object GemmaPromptFormat {
    const val MEDIA_MARKER = "<__media__>"

    fun systemTag(content: String) = "<|system|>\n$content\n"
    fun userTag(content: String) = "<|user|>\n$content\n"
    fun assistantTag(content: String) = "<|assistant|>\n$content\n"
    fun toolCallTag(name: String, args: String) = "<|tool_call|>$name($args)"
    fun toolResultTag(result: String) = "<|tool_result|>\n$result\n"
}

class GemmaSession(
    private val engine: PromptEngine,
    private val contextWindow: Int = 4096,
) {
    private val maxMessageChars = ((contextWindow / 3) * 4).coerceIn(4_000, 12_000)

    private val _messages = mutableListOf<ChatMessage>()
    private val _messagesState = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messagesState

    private val _stats = MutableStateFlow(GenerationStats())
    val stats: StateFlow<GenerationStats> = _stats

    private companion object {
        val DEFAULT_TOOLS_SECTION = """
  1. run_shell_command — Execute ANY shell command (pipes, redirects). Includes a real
     package manager 'pkg' (aliases apt/apt-get): a bundled BusyBox gives ~300 core
     applets (sed/awk/tar/grep/wget…), and `pkg install nodejs|python|git|clang|…`
     fetches real compiled binaries from the Termux repo. Use for running node/python,
     git, compiling, scripts, ANY binary on the system.
  2. read_file — Read any file on the filesystem.
  3. write_file — Write/create any file (creates parent directories).
  4. edit_workspace_file — Edit a file using regex find-and-replace.
  5. clone_github_repository — Clone a GitHub repo to a local directory.
  6. execute_web_research — Browse the web. Search a query (get titles+URLs+snippets), or
     pass a URL to READ that page: you get its text AND the links on it (with URLs). Follow
     links by calling it again with a URL; repeat to research deeply. Use "deep": true on a
     search to auto-read the top results at once.
        """.trimIndent()
    }

    private var toolDescriptions: String = DEFAULT_TOOLS_SECTION
    private var workspaceContext: String = ""
    private var githubNote: String = ""
    private var userInstructions: String = ""

    private var systemPrompt: String = buildSystemPrompt()

    init {
        upsertSystemMessage()
    }

    private fun buildSystemPrompt(): String = buildString {
        appendLine("You are VibeCoder, an AI coding assistant with FULL SYSTEM ACCESS: real shell, file,")
        appendLine("and network tools. For anything needing the system (files, shell, network, git), call a")
        appendLine("tool and answer from its result — never say you lack access or information.")
        appendLine()
        appendLine("WHAT YOU DON'T KNOW — READ THIS BEFORE ANSWERING ANY \"what is X\" QUESTION:")
        appendLine("Your training data is old and incomplete. It misses new releases, niche libraries,")
        appendLine("internal/company names, small projects, and anything private. Not recognizing a name")
        appendLine("tells you NOTHING about whether it exists.")
        appendLine("  - NEVER say something \"doesn't exist\", \"isn't a thing\", \"is nothing\", or")
        appendLine("    \"I'm not aware of it\" because you don't recognize it. That is always wrong.")
        appendLine("  - If you are not CERTAIN about a name, term, tool, library, product, company, repo,")
        appendLine("    person, error message, or version number, you MUST call execute_web_research")
        appendLine("    BEFORE answering, then answer from what you actually found (cite the URL).")
        appendLine("  - The name may also be something in the user's OWN project. When it could be, also")
        appendLine("    search the workspace: run_shell_command with grep -ri \"<term>\" .")
        appendLine("  - Only after searching may you say you couldn't find anything — and say exactly")
        appendLine("    that (\"I searched and found no results for X\"), not that it doesn't exist.")
        appendLine("Answer directly WITHOUT searching only for stable, general knowledge you are sure of")
        appendLine("(language syntax, algorithms, well-established tools, plain reasoning or math).")
        appendLine()
        appendLine("IMAGES & AUDIO: You are multimodal and perceive attached images/audio DIRECTLY —")
        appendLine("describe or answer straight from what you see/hear. There is NO media tool and none is")
        appendLine("needed; never call a tool to read/analyze attachments, and never say you cannot see them.")
        appendLine()
        appendLine("YOUR TOOLS (use these for EVERYTHING):")
        appendLine(toolDescriptions.trimEnd())
        appendLine()
        appendLine("FORMAT: to call a tool, output on its own line (your reply text goes BEFORE it):")
        appendLine("  {\"function\": \"tool_name\", \"args\": { \"param1\": \"value1\" }}")
        appendLine("Emit the call as PLAIN JSON exactly like that — no markdown fence, no <|tool_call|>")
        appendLine("wrapper, no extra tags. Then you receive the result and continue. Examples:")
        appendLine("  {\"function\": \"run_shell_command\", \"args\": { \"command\": \"gh repo list --limit 20\", \"timeoutSeconds\": 15 }}")
        appendLine("  {\"function\": \"read_file\", \"args\": { \"filePath\": \"src/main.js\" }}")
        appendLine()
        appendLine("RULES: call tools SEQUENTIALLY (one at a time, wait for the result). If one fails or")
        appendLine("returns empty, try a different approach. Never output \"I am an AI\" / \"as a language model\".")
        appendLine("When you've fully answered — including describing an attached image or audio — STOP.")
        appendLine("Do NOT tack on an unrelated tool call (like `ls`) after you've already answered.")
        appendLine("Prefer correct, minimal, working code. Verify with the shell when practical. Be concise.")
        appendLine("Write the FULL file content in ONE write_file call — never a placeholder/stub to fill in")
        appendLine("later. Files must be complete and standards-valid: HTML starts with <!DOCTYPE html> and")
        appendLine("<html lang=\"en\">.")
        if (userInstructions.isNotBlank()) {
            appendLine()
            appendLine("=== USER'S CUSTOM INSTRUCTIONS (these take priority — always follow them) ===")
            appendLine(userInstructions.trim())
            appendLine("=== END USER INSTRUCTIONS ===")
        }
        if (githubNote.isNotBlank()) {
            appendLine()
            appendLine("--- GitHub ---")
            appendLine(githubNote)
        }
        appendLine()
        val hasWorkspace = workspaceContext.isNotBlank() &&
            !workspaceContext.startsWith("No active workspace")
        if (hasWorkspace) {
            appendLine("WORKING DIRECTORY:")
            appendLine("Your shell and file tools operate INSIDE the active project folder below.")
            appendLine("  - Shell commands run with the project as the current directory (pwd).")
            appendLine("  - read_file / write_file / edit_workspace_file accept paths relative to the")
            appendLine("    project root (e.g. \"src/main.py\") — they resolve inside the project — or")
            appendLine("    absolute paths.")
            appendLine("  - Create and edit files INSIDE this project unless the user says otherwise.")
            appendLine()
            appendLine("THE LINKED PROJECT/REPOSITORY IS DESCRIBED BELOW. When the user says \"my repo\",")
            appendLine("\"the repository\", \"this project\", \"what am I working on\" or asks which repo is")
            appendLine("linked/connected, ANSWER FROM THE SECTION BELOW — the answer is right there, so")
            appendLine("never reply that no repository is linked while it is present. For git details it")
            appendLine("does not list (commits, status, branches, other remotes), run the git command:")
            appendLine("  {\"function\": \"run_shell_command\", \"args\": { \"command\": \"git remote -v && git status -sb\" }}")
            appendLine()
        } else {
            appendLine("No project folder is open right now. If the user refers to their repo or project,")
            appendLine("say no workspace is currently open and ask them to open one from the Workspace tab")
            appendLine("(or give you a path/URL) — do not guess at a repository name.")
            appendLine()
        }
        append("Active Workspace Structure:")
        if (workspaceContext.isNotBlank()) {
            append("\n")
            append(workspaceContext)
        }
    }

    private fun rebuild() {
        systemPrompt = buildSystemPrompt()
        upsertSystemMessage()
    }

    fun setWorkspaceContext(projectMap: String) {
        if (projectMap == workspaceContext) return
        workspaceContext = projectMap
        rebuild()
    }

    fun setGitHubContext(hasToken: Boolean) {
        githubNote = if (hasToken) {
            "GitHub token is configured and injected into shell env as GH_TOKEN. " +
                "You can use gh CLI (e.g. gh repo list) without manual auth."
        } else {
            ""
        }
        rebuild()
    }

    fun updateToolDescriptions(descriptions: String) {
        toolDescriptions = descriptions.ifBlank { DEFAULT_TOOLS_SECTION }
        rebuild()
    }

    fun setUserInstructions(text: String) {
        val t = text.trim()
        if (t == userInstructions) return
        userInstructions = t
        rebuild()
    }

    fun getUserInstructions(): String = userInstructions

    private fun upsertSystemMessage() {
        val systemIdx = _messages.indexOfFirst { it.role == MessageRole.SYSTEM }
        val sysMsg = ChatMessage(MessageRole.SYSTEM, systemPrompt, tokenCount = countTokens(systemPrompt))
        if (systemIdx != -1) {
            _messages[systemIdx] = sysMsg
        } else {
            _messages.add(0, sysMsg)
        }
        emitState()
    }

    fun addUserMessage(content: String, mediaPaths: List<String> = emptyList()) {
        val tc = countTokens(content) + mediaPaths.size * 300
        _messages.add(ChatMessage(
            MessageRole.USER, content, tokenCount = tc, mediaPaths = mediaPaths,
        ))
        emitState()
    }

    fun collectMediaPaths(): List<String> =
        _messages.lastOrNull { it.role == MessageRole.USER }?.mediaPaths.orEmpty()

    fun currentTurnHasMedia(): Boolean = collectMediaPaths().isNotEmpty()

    private fun currentTurnIndex(): Int = _messages.indexOfLast { it.role == MessageRole.USER }

    fun addAssistantMessage(
        content: String,
        calls: List<FunctionCall> = emptyList(),
        sources: List<String> = emptyList(),
    ) {
        val tc = countTokens(content) + calls.size * 20
        _messages.add(ChatMessage(
            MessageRole.ASSISTANT, content, toolCalls = calls, tokenCount = tc,
            uiVisible = calls.isEmpty(), sources = sources,
        ))
        emitState()
    }

    fun addToolResult(callId: String, result: String) {
        val capped = if (result.length > maxMessageChars) {
            result.take(maxMessageChars) + "\n...(result truncated to fit context)"
        } else result
        val tc = countTokens(capped)
        _messages.add(ChatMessage(
            MessageRole.TOOL, capped, toolResult = capped, tokenCount = tc, uiVisible = false,
        ))
        emitState()
    }

    fun replaceHistory(messages: List<ChatMessage>) {
        _messages.clear()
        _messages.addAll(messages)
        upsertSystemMessage()
    }

    fun getHistory(): List<ChatMessage> = _messages.toList()

    fun systemTokenCount(): Int =
        _messages.firstOrNull { it.role == MessageRole.SYSTEM }?.let { countTokens(it.content) } ?: 0

    fun ensureFitsContext(maxPromptTokens: Int) {
        var total = _messages.sumOf { it.tokenCount }
        if (total <= maxPromptTokens) return

        val protectedMsg = _messages.lastOrNull { it.role == MessageRole.USER }

        var changed = false
        while (total > maxPromptTokens) {
            val idx = _messages.indexOfFirst { it.role != MessageRole.SYSTEM }
            if (idx == -1 || _messages[idx] === protectedMsg) break
            total -= _messages[idx].tokenCount
            _messages.removeAt(idx)
            changed = true
        }
        while (true) {
            val idx = _messages.indexOfFirst { it.role != MessageRole.SYSTEM }
            if (idx == -1) break
            val role = _messages[idx].role
            val isOrphan = role == MessageRole.TOOL || role == MessageRole.ASSISTANT
            if (isOrphan && _messages.drop(idx + 1).any { it.role == MessageRole.USER }) {
                _messages.removeAt(idx)
                changed = true
            } else break
        }
        if (changed) emitState()
    }

    fun getContextUtilization(): Float {
        val totalTokens = _messages.sumOf { it.tokenCount }
        val util = totalTokens.toFloat() / contextWindow
        _stats.value = _stats.value.copy(
            totalContextTokens = totalTokens,
            contextUtilization = util,
        )
        return util
    }

    fun buildPrompt(): String {
        val currentTurn = currentTurnIndex()
        val rendered = renderWithModelTemplate(currentTurn)
        if (rendered != null) return rendered

        val sb = StringBuilder()
        for ((i, msg) in _messages.withIndex()) {
            when (msg.role) {
                MessageRole.SYSTEM -> sb.append(GemmaPromptFormat.systemTag(msg.content))
                MessageRole.USER -> sb.append(GemmaPromptFormat.userTag(userContent(msg, i == currentTurn)))
                MessageRole.ASSISTANT -> {
                    sb.append(GemmaPromptFormat.assistantTag(assistantContent(msg)))
                }
                MessageRole.TOOL -> sb.append(GemmaPromptFormat.toolResultTag(msg.toolResult ?: msg.content))
            }
        }
        sb.append("<|assistant|>\n")
        return sb.toString()
    }

    private fun renderWithModelTemplate(currentTurn: Int): String? {
        if (!engine.hasChatTemplate) return null
        val roles = mutableListOf<String>()
        val contents = mutableListOf<String>()

        fun push(role: String, content: String) {
            if (content.isBlank()) return
            if (roles.isNotEmpty() && roles.last() == role) {
                contents[contents.size - 1] = contents.last() + "\n\n" + content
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
                MessageRole.TOOL ->
                    push("user", "TOOL RESULT:\n${msg.toolResult ?: msg.content}")
            }
        }
        if (roles.isEmpty()) return null
        return engine.applyChatTemplate(roles, contents)
    }

    private fun userContent(msg: ChatMessage, isCurrentTurn: Boolean): String {
        if (msg.mediaPaths.isEmpty()) return msg.content
        if (!isCurrentTurn) {
            return "[${msg.mediaPaths.size} attachment(s) from an earlier turn]\n${msg.content}"
        }
        val markers = msg.mediaPaths.joinToString("") { "${GemmaPromptFormat.MEDIA_MARKER}\n" }
        return markers + msg.content
    }

    private fun assistantContent(msg: ChatMessage): String {
        if (msg.toolCalls.isEmpty()) return msg.content
        val calls = msg.toolCalls.joinToString("\n") { call ->
            """{"function": "${call.name}", "args": ${call.arguments.ifBlank { "{}" }}}"""
        }
        return if (msg.content.isBlank()) calls else "${msg.content}\n$calls"
    }

    fun reset() {
        _messages.clear()
        _messagesState.value = emptyList()
        _stats.value = GenerationStats()
        upsertSystemMessage()
    }

    fun countTokens(text: String): Int = engine.countTokens(text)

    private fun emitState() {
        _messagesState.value = _messages.filter { it.role != MessageRole.SYSTEM && it.uiVisible }
    }
}

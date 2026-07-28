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
    // Shown in the chat transcript? Intermediate reasoning + tool I/O are hidden from
    // chat (they live in the collapsible "thinking" view) but stay in the model context.
    val uiVisible: Boolean = true,
    // Absolute file paths of attached media (image/audio) for this turn. Each one
    // becomes a "<__media__>" marker in the prompt and is encoded by the mmproj.
    val mediaPaths: List<String> = emptyList(),
    // Web resources referenced while producing this message — shown as clickable
    // source buttons in the chat bubble.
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
    // Media placeholder recognized by llama.cpp's mtmd (mtmd_default_marker()).
    // Each marker is replaced by the encoded image/audio tokens at tokenize time.
    const val MEDIA_MARKER = "<__media__>"

    // Fallback format, used only when the GGUF ships no chat template llama.cpp can
    // render. Real models are prompted with their own template — see [GemmaSession.buildPrompt].
    fun systemTag(content: String) = "<|system|>\n$content\n"
    fun userTag(content: String) = "<|user|>\n$content\n"
    fun assistantTag(content: String) = "<|assistant|>\n$content\n"
    fun toolCallTag(name: String, args: String) = "<|tool_call|>$name($args)"
    fun toolResultTag(result: String) = "<|tool_result|>\n$result\n"
}

class GemmaSession(
    private val engine: PromptEngine,
    /** The engine's real token capacity — prompts must never exceed this. */
    private val contextWindow: Int = 4096,
) {
    // No single message may dominate the context: cap one message to ~1/3 of the
    // window (token≈char/4), so system prompt + one big result always fits.
    private val maxMessageChars = ((contextWindow / 3) * 4).coerceIn(4_000, 12_000)

    private val _messages = mutableListOf<ChatMessage>()
    private val _messagesState = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messagesState

    private val _stats = MutableStateFlow(GenerationStats())
    val stats: StateFlow<GenerationStats> = _stats

    private companion object {
        /** Fallback tool descriptions used until the ToolRegistry supplies real ones. */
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

    // Mutable pieces of the system prompt. The prompt is always (re)assembled from
    // these via [buildSystemPrompt] so there is a single source of truth.
    private var toolDescriptions: String = DEFAULT_TOOLS_SECTION
    private var workspaceContext: String = ""
    private var githubNote: String = ""
    // User's own persistent instructions (Settings → Custom Instructions), folded into
    // the hidden system prompt so every turn honors them.
    private var userInstructions: String = ""

    private var systemPrompt: String = buildSystemPrompt()

    init {
        // Guarantee the model always has its instructions from the very first turn,
        // regardless of whether a workspace or GitHub token is configured.
        upsertSystemMessage()
    }

    private fun buildSystemPrompt(): String = buildString {
        // Kept intentionally compact: everything above the workspace section is byte-for-byte
        // identical every turn, so the native engine reuses its KV cache for it (prefix
        // caching) and only re-prefills the changing tail. Say each rule once.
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
        // Skip identical updates: this is refreshed every turn, and rebuilding the system
        // message needlessly would re-tokenize it for no gain.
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

    /** Set the user's persistent custom instructions, folded into the system prompt. */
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
        // Each attached image/audio contributes ~256-300 encoded tokens to the context.
        val tc = countTokens(content) + mediaPaths.size * 300
        _messages.add(ChatMessage(
            MessageRole.USER, content, tokenCount = tc, mediaPaths = mediaPaths,
        ))
        emitState()
    }

    /**
     * Media attached to the CURRENT turn only — i.e. the most recent user message.
     *
     * Sending the whole conversation's media every turn meant one early screenshot forced
     * a full CPU clip encode plus a complete KV re-prefill on every later turn, and any
     * since-deleted temp file failed the whole generation. Older attachments stay in the
     * transcript as text; the model keeps what it already said about them.
     *
     * Must align 1:1 with the [GemmaPromptFormat.MEDIA_MARKER]s emitted by [buildPrompt].
     */
    fun collectMediaPaths(): List<String> =
        _messages.lastOrNull { it.role == MessageRole.USER }?.mediaPaths.orEmpty()

    /** True when the newest user message carries an attachment (a "look and answer" turn). */
    fun currentTurnHasMedia(): Boolean = collectMediaPaths().isNotEmpty()

    /** Index of the newest user message — the only turn whose media is actually sent. */
    private fun currentTurnIndex(): Int = _messages.indexOfLast { it.role == MessageRole.USER }

    fun addAssistantMessage(
        content: String,
        calls: List<FunctionCall> = emptyList(),
        sources: List<String> = emptyList(),
    ) {
        val tc = countTokens(content) + calls.size * 20
        // A turn with tool calls is intermediate "thinking"; a plain reply is the final,
        // user-facing message.
        _messages.add(ChatMessage(
            MessageRole.ASSISTANT, content, toolCalls = calls, tokenCount = tc,
            uiVisible = calls.isEmpty(), sources = sources,
        ))
        emitState()
    }

    fun addToolResult(callId: String, result: String) {
        // Cap any single tool result so one huge output can't blow the context.
        val capped = if (result.length > maxMessageChars) {
            result.take(maxMessageChars) + "\n...(result truncated to fit context)"
        } else result
        val tc = countTokens(capped)
        _messages.add(ChatMessage(
            MessageRole.TOOL, capped, toolResult = capped, tokenCount = tc, uiVisible = false,
        ))
        emitState()
    }

    /** Replace the whole history (used by context compression), preserving every field. */
    fun replaceHistory(messages: List<ChatMessage>) {
        _messages.clear()
        _messages.addAll(messages)
        upsertSystemMessage()   // also emits
    }

    fun getHistory(): List<ChatMessage> = _messages.toList()

    /**
     * Token count of the system prompt — the head the engine must never trim away.
     * Recomputed live rather than read off the message: the stored count is whatever the
     * estimator produced when the message was built, which is before the model (and its
     * real tokenizer) has finished loading.
     */
    fun systemTokenCount(): Int =
        _messages.firstOrNull { it.role == MessageRole.SYSTEM }?.let { countTokens(it.content) } ?: 0

    /**
     * Hard guarantee that the prompt fits the engine: drop the oldest non-system
     * messages until the total is within [maxPromptTokens]. Without this the native
     * engine has to trim mid-prompt, which costs the whole prefix cache.
     *
     * Drops are aligned to turn boundaries — after trimming, the oldest remaining
     * non-system message is always a USER message, so the model never opens on an
     * orphaned tool result or a half-finished assistant turn.
     */
    fun ensureFitsContext(maxPromptTokens: Int) {
        var total = _messages.sumOf { it.tokenCount }
        if (total <= maxPromptTokens) return

        // The newest user turn and everything after it is what the model is being asked to
        // respond to — evicting it would leave a prompt with no question in it. If even that
        // doesn't fit, hand it over anyway and let the engine's middle-trim be the last net.
        // Held by identity, not index: indices shift as earlier messages are removed.
        val protectedMsg = _messages.lastOrNull { it.role == MessageRole.USER }

        var changed = false
        while (total > maxPromptTokens) {
            val idx = _messages.indexOfFirst { it.role != MessageRole.SYSTEM }
            if (idx == -1 || _messages[idx] === protectedMsg) break
            total -= _messages[idx].tokenCount
            _messages.removeAt(idx)
            changed = true
        }
        // Re-align to a turn boundary: shed any leading TOOL/ASSISTANT leftovers so the
        // conversation never opens on an orphaned tool result.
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

    /**
     * Render the conversation for the engine.
     *
     * Prefers the GGUF's OWN chat template: the catalog spans Gemma (`<start_of_turn>`),
     * Qwen (ChatML), Llama 3 (`<|start_header_id|>`), Phi and others, and prompting any of
     * them in a format they were never trained on is the single biggest cause of ignored
     * instructions and malformed tool calls. Falls back to the hand-rolled tags only when
     * the model ships no template llama.cpp can render.
     */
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

    /**
     * Map the history onto the three roles every built-in template understands and hand it
     * to llama.cpp. Tool results ride as user turns (no built-in renderer accepts a `tool`
     * role), and consecutive same-role messages are merged so templates that assume strict
     * user/assistant alternation still render correctly.
     */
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

    /** User text, prefixed with one media marker per attachment on the current turn. */
    private fun userContent(msg: ChatMessage, isCurrentTurn: Boolean): String {
        // Only the current turn's media is actually sent to the encoder, so only it may
        // emit markers — a stale marker with no matching bitmap fails tokenization.
        if (msg.mediaPaths.isEmpty()) return msg.content
        if (!isCurrentTurn) {
            return "[${msg.mediaPaths.size} attachment(s) from an earlier turn]\n${msg.content}"
        }
        val markers = msg.mediaPaths.joinToString("") { "${GemmaPromptFormat.MEDIA_MARKER}\n" }
        return markers + msg.content
    }

    /**
     * Assistant turn text. The tool call is rendered ONCE, in the exact JSON form the
     * system prompt asks for. Previously the raw reply (which still contained the call)
     * was stored *and* a `<|tool_call|>` tag was appended, so the model saw its own call
     * twice in two different syntaxes every turn — which is what taught it to emit the
     * malformed hybrids the parser then had to salvage.
     */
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

    /** Exact count from the model's vocab when a model is loaded; chars/4 otherwise. */
    fun countTokens(text: String): Int = engine.countTokens(text)

    private fun emitState() {
        // The system prompt / tool instructions are always part of the model's
        // context (see buildPrompt), but they must never be shown to the user in
        // chat. Expose only conversational messages to the UI.
        _messagesState.value = _messages.filter { it.role != MessageRole.SYSTEM && it.uiVisible }
    }
}

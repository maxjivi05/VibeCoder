package com.coding.assistant.agent

object RiskPolicy {
    private const val WRAPPERS =
        "xargs|exec|env|nohup|time|timeout|sudo|then|do|else|busybox|toybox|command|builtin|nice|ionice|setsid|stdbuf|if|while|until"
    private const val START =
        """(?:^|[;&|(`{\n]|\$\(|\b(?:eval|(?:ba|da|z|a)?sh\s(?:[^;&|\n'"]*\s)?-\w*c)\s*["']|""" +
            """\b(?:$WRAPPERS)(?:\s+(?:-\S+|\d\S*|[A-Z]+|\w+=\S*))*\s)\s*(?:\w+=\S*\s+)*"""

    private val risky = listOf(
        Regex("""$START(?:/\S*/)?(?:rm|rmdir|shred|unlink|truncate|dd|mkfs\S*|su|sudo|reboot|halt|kill|killall|pkill|pm|am|settings|setprop|svc)\b"""),
        Regex("""\bfind\b[^|;]*\s-(?:delete|exec|execdir)\b"""),
        Regex("""\bgit\b[^|;&]*\b(?:push|reset|clean|rebase|filter-branch|restore)\b"""),
        Regex("""\bgit\b[^|;&]*\b(?:checkout|switch)\b[^|;&]*\s(?:--(?:\s|$)|-f\b|--force\b|--discard-changes\b|\.(?:\s|$))"""),
        Regex("""\bgit\b[^|;&]*\bstash\s+(?:drop|clear)\b"""),
        Regex("""\bgit\b[^|;&]*\btag\s+-d\b"""),
        Regex("""\bgit\b[^|;&]*\bbranch\s+-[dD]\b"""),
        Regex("""\b(?:curl|wget)\b[^;]*\|\s*\S*(?:sh|bash|python3?|node|perl)\b"""),
        Regex("""\bgh\b\s+(?:pr|issue|repo|release|api|gist|secret|workflow)\b.*\b(?:create|merge|close|delete|edit|comment|review|run|-X|--method|-f|-F)\b"""),
        Regex("""\bcurl\b[^|;\n]*\s(?:-[a-zA-Z]*[XdFT]|--(?:request|data|form|upload-file|json))"""),
        Regex("""\bwget\b[^|;\n]*\s--(?:post|method|body)"""),
        Regex("""\b(?:rmtree|os\.remove|unlinkSync|rmSync|rmdirSync)\b"""),
        Regex("""(?:^|\s)(?:chmod|chown)\s+-R\b"""),
        Regex("""\b(?:npm|cargo|gem|twine|gradlew?)\s+(?:publish|upload)\b"""),
        Regex("""\b(?:GH_TOKEN|GITHUB_TOKEN)\b"""),
    )

    private val online = Regex("""https?://|\b(?:curl|wget|nc|ncat|telnet|ssh|scp|ftp|ping|nslookup|dig)\b|\b(?:requests|urllib|http\.client|socket|fetch)\b""")

    fun sendsOut(tool: String, args: ToolArgs, isPrivate: (connector: String) -> Boolean = { true }): Boolean = when (tool) {
        "execute_web_research" -> true
        "use_connector" -> args.word("tool") != null && !isPrivate(args.word("connector").orEmpty())
        "run_shell_command" -> online.containsMatchIn(args.word("command").orEmpty())
        else -> false
    }

    fun needsApproval(command: String): Boolean = risky.any { it.containsMatchIn(command) }
}

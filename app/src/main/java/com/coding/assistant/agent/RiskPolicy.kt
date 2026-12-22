package com.coding.assistant.agent

object RiskPolicy {
    private const val START = """(?:^|[;&|(`\n]|\$\(|\b(?:xargs|exec|env|nohup|time|sudo|then|do|else)\s)\s*"""

    private val risky = listOf(
        Regex("""$START(?:/\S*/)?(?:rm|rmdir|shred|unlink|truncate|dd|mkfs\S*|su|sudo|reboot|halt|kill|killall|pkill|pm|am|settings|setprop|svc)\b"""),
        Regex("""\bfind\b[^|;]*\s-(?:delete|exec|execdir)\b"""),
        Regex("""\bgit\b[^|;&]*\b(?:push|reset|clean|rebase|filter-branch|restore|checkout\s+(?:--|\.))"""),
        Regex("""\bgit\b[^|;&]*\bbranch\s+-[dD]\b"""),
        Regex("""\b(?:curl|wget)\b[^;]*\|\s*\S*(?:sh|bash|python3?|node|perl)\b"""),
        Regex("""\bgh\b\s+(?:pr|issue|repo|release|api|gist|secret|workflow)\b.*\b(?:create|merge|close|delete|edit|comment|review|run|-X|--method|-f|-F)\b"""),
        Regex("""\bcurl\b.*\s(?:-X|--request|-d|--data\S*|-F|--form|-T|--upload-file)\b"""),
        Regex("""(?:^|\s)(?:chmod|chown)\s+-R\b"""),
        Regex("""\b(?:npm|cargo|gem|twine|gradlew?)\s+(?:publish|upload)\b"""),
        Regex("""\b(?:GH_TOKEN|GITHUB_TOKEN)\b"""),
    )

    fun needsApproval(command: String): Boolean = risky.any { it.containsMatchIn(command) }
}

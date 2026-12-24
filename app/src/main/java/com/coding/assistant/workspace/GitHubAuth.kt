package com.coding.assistant.workspace

import java.net.URI

object GitHubAuth {
    private val hosts = setOf("github.com", "www.github.com", "api.github.com", "raw.githubusercontent.com")

    private val ssh = Regex("""^(?:ssh://)?[\w.-]+@github\.com(?::22/|[:/])/?([\w.-]+/[\w.-]+?)(?:\.git)?$""", RegexOption.IGNORE_CASE)

    fun isGitHub(url: String): Boolean = runCatching {
        val uri = URI(url.trim())
        uri.scheme.equals("https", ignoreCase = true) && uri.host?.lowercase() in hosts && uri.userInfo == null
    }.getOrDefault(false)

    fun normalizeRepoUrl(input: String): String? {
        val text = input.trim().trimEnd('/')
        ssh.find(text)?.let {
            return "https://github.com/${it.groupValues[1]}.git"
        }
        if (Regex("""^[\w.-]+/[\w.-]+$""").matches(text)) return "https://github.com/$text.git"
        if (text.startsWith("github.com/")) return normalizeRepoUrl("https://$text")
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) return null
        val parts = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val withoutUser = uri.rawUserInfo?.takeIf { ':' !in it }?.let { text.replaceFirst("$it@", "") } ?: text
        if (!isGitHub(withoutUser)) return text
        return "https://github.com/${parts[0]}/${parts[1].removeSuffix(".git")}.git"
    }

    fun transportUrl(remote: String): String =
        if ("://" !in remote && '@' !in remote) remote else normalizeRepoUrl(remote)?.takeIf(::isGitHub) ?: remote

    fun repoName(url: String): String =
        url.trimEnd('/').substringAfterLast('/').removeSuffix(".git")
            .takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "repo"
}

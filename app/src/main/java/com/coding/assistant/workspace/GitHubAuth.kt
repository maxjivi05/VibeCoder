package com.coding.assistant.workspace

import java.net.URI

object GitHubAuth {
    private val hosts = setOf("github.com", "www.github.com", "api.github.com", "raw.githubusercontent.com")

    fun isGitHub(url: String): Boolean = runCatching {
        val uri = URI(url.trim())
        uri.scheme.equals("https", ignoreCase = true) && uri.host?.lowercase() in hosts && uri.userInfo == null
    }.getOrDefault(false)

    fun normalizeRepoUrl(input: String): String? {
        val text = input.trim().trimEnd('/')
        Regex("""^git@github\.com:([\w.-]+/[\w.-]+?)(?:\.git)?$""").find(text)?.let {
            return "https://github.com/${it.groupValues[1]}.git"
        }
        if (Regex("""^[\w.-]+/[\w.-]+$""").matches(text)) return "https://github.com/$text.git"
        if (text.startsWith("github.com/")) return normalizeRepoUrl("https://$text")
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) return null
        val parts = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        if (!isGitHub(text)) return text
        return "https://github.com/${parts[0]}/${parts[1].removeSuffix(".git")}.git"
    }

    fun repoName(url: String): String =
        url.trimEnd('/').substringAfterLast('/').removeSuffix(".git")
            .takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "repo"
}

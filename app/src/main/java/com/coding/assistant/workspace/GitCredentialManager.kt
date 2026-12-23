package com.coding.assistant.workspace

import android.content.Context
import com.coding.assistant.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class GitCredentialManager(context: Context) {
    private val appContext = context.applicationContext

    private val secrets = SecretStore(context, "git_credentials")

    private val _hasToken = MutableStateFlow(getGitHubToken() != null)
    val hasToken: StateFlow<Boolean> = _hasToken.asStateFlow()

    fun setGitHubToken(token: String) {
        secrets[TOKEN] = token
        _hasToken.value = getGitHubToken() != null
    }

    fun getGitHubToken(): String? = secrets[TOKEN]

    fun hasGitHubToken(): Boolean = _hasToken.value

    fun getAuthEnv(): Map<String, String> {
        val base = mapOf("GIT_TERMINAL_PROMPT" to "0")
        val token = getGitHubToken() ?: return base
        return base + mapOf(
            "GIT_ASKPASS" to askPassScript().absolutePath,
            "GH_TOKEN" to token,
            "GITHUB_TOKEN" to token,
        )
    }

    private fun askPassScript(): File {
        val script = File(appContext.filesDir, "git-askpass.sh")
        if (!script.exists() || script.readText() != ASKPASS) script.writeText(ASKPASS)
        script.setExecutable(true, true)
        return script
    }

    private companion object {
        const val TOKEN = "github_token"
        val ASKPASS = """
            #!/system/bin/sh
            case "${'$'}1" in
              *"'https://github.com'"*|*"@github.com'"*) ;;
              *) exit 1 ;;
            esac
            case "${'$'}1" in
              Username*) echo x-access-token ;;
              *) echo "${'$'}GH_TOKEN" ;;
            esac
        """.trimIndent() + "\n"
    }
}

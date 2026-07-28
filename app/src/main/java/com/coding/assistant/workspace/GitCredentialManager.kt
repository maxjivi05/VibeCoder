package com.coding.assistant.workspace

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class GitCredentialManager(context: Context) {

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "git_credentials",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private val _hasToken = MutableStateFlow(getGitHubToken()?.isNotBlank() == true)
    val hasToken: StateFlow<Boolean> = _hasToken.asStateFlow()

    fun setGitHubToken(token: String) {
        prefs.edit().putString("github_token", token).apply()
        _hasToken.value = token.isNotBlank()
    }

    fun getGitHubToken(): String? = prefs.getString("github_token", null)

    fun hasGitHubToken(): Boolean = _hasToken.value

    fun clearGitHubToken() {
        prefs.edit().remove("github_token").apply()
        _hasToken.value = false
    }

    fun configureGitForRepo(
        repoDir: File,
        shell: com.coding.assistant.agent.tools.SimpleShell,
    ): Boolean {
        val token = getGitHubToken() ?: return false
        return try {
            val userConfig = listOf(
                listOf("git", "-C", repoDir.absolutePath, "config", "user.name", "VibeCoder"),
                listOf("git", "-C", repoDir.absolutePath, "config", "user.email", "agent@vibecoder.local"),
                listOf("git", "-C", repoDir.absolutePath, "config", "credential.helper", ""),
                listOf("git", "-C", repoDir.absolutePath, "config", "--add", "credential.helper", "store --file ${repoDir.absolutePath}/.git/vibecoder_creds"),
            )
            for (cmd in userConfig) {
                shell.exec(argv = cmd, workingDir = repoDir, timeoutSeconds = 30L)
            }

            val credsFile = File(repoDir, ".git/vibecoder_creds")
            val credsContent = buildString {
                appendLine("https://oauth2:$token@github.com")
            }
            credsFile.writeText(credsContent)
            credsFile.setReadable(true, false)

            true
        } catch (_: Exception) { false }
    }

    fun getAuthEnv(): Map<String, String> {
        // Always keep git non-interactive so it never blocks on a credential prompt.
        val base = mapOf(
            "GIT_ASKPASS" to "/system/bin/echo",
            "GIT_TERMINAL_PROMPT" to "0",
        )
        val token = getGitHubToken() ?: return base
        return base + mapOf(
            "GH_TOKEN" to token,
            "GITHUB_TOKEN" to token,
        )
    }
}

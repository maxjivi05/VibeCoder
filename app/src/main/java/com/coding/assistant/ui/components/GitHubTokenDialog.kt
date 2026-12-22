package com.coding.assistant.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.coding.assistant.MainApplication
import com.coding.assistant.R

@Composable
fun GitHubTokenDialog(app: MainApplication, onDismiss: () -> Unit) {
    TextPrompt(
        title = stringResource(R.string.github_token),
        initial = "",
        confirm = stringResource(R.string.save),
        onConfirm = app::setGitHubToken,
        onDismiss = onDismiss,
        help = stringResource(R.string.github_token_help),
        secret = true,
        allowEmpty = app.gitCredentialManager.hasGitHubToken(),
    )
}
